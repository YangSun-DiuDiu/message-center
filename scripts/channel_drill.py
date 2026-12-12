#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
企业消息中心 - 真实渠道联调工具

用途：用真实接入凭证（accessKey/accessSecret）向线上或预发环境发一条消息，
      并跟踪它从受理到终态的完整过程，用于渠道联调与上线验收。
      与 smoke_test.py 的区别：smoke_test.py 是可重复的全量回归（跑在 MOCK 上），
      本工具是"打一发真实短信/微信，然后盯住它"的联调探针。

纯标准库实现，Ubuntu 22.04 自带 python3 即可运行。

用法示例：

  # 1) 先预渲染，不落库不发送，确认变量映射对得上第三方模板
  python3 scripts/channel_drill.py --app-key ak_xxx --app-secret sk_xxx \\
      --scene AUTH_SMS_CODE --receiver 13800001234 --var code=123456 --preview

  # 2) 真实发送并跟踪到最后状态（默认跟踪 120s）
  python3 scripts/channel_drill.py --app-key ak_xxx --app-secret sk_xxx \\
      --scene AUTH_SMS_CODE --receiver 13800001234 --var code=123456 --watch

  # 3) 只发不等（异步受理）
  python3 scripts/channel_drill.py ... --no-watch

  # 4) 查看某条消息的发送明细与操作流水
  python3 scripts/channel_drill.py --message-id MSG390000000000000000 --inspect

退出码：0 = 成功；1 = 失败；2 = 参数错误
"""

import argparse
import base64
import hashlib
import hmac
import json
import random
import string
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

TERMINAL_STATUS = {"SUCCESS", "FAILED", "FAILED_RETRYABLE", "DEAD_LETTER", "CANCELLED"}


def parse_args():
    p = argparse.ArgumentParser(
        description="消息中心真实渠道联调工具",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    p.add_argument("--base-url", default="http://127.0.0.1:8080", help="服务地址")
    p.add_argument("--app-key", help="接入方 appKey")
    p.add_argument("--app-secret", help="接入方 appSecret")
    p.add_argument("--scene", default="AUTH_SMS_CODE", help="sceneCode，默认 AUTH_SMS_CODE")
    p.add_argument("--receiver", help="接收人：手机号 / openid / 邮箱 / 用户ID")
    p.add_argument("--receive-type", default=None,
                   help="MOBILE / OPENID / EMAIL / USER_ID；不填则由 --receiver 推断")
    p.add_argument("--var", action="append", default=[], metavar="K=V",
                   help="模板变量，可重复，如 --var code=123456 --var minutes=5")
    p.add_argument("--biz-id", default=None, help="业务幂等键，默认自动生成")
    p.add_argument("--tenant-id", default=None, help="租户标识（仅溯源，不参与路由）")
    p.add_argument("--callback-url", default=None, help="结果回调地址")
    p.add_argument("--force", action="store_true", help="forceSend=true，绕过幂等与限流")
    p.add_argument("--preview", action="store_true", help="只预渲染，不落库不发送")
    p.add_argument("--watch", dest="watch", action="store_true", default=True, help="跟踪到终态（默认）")
    p.add_argument("--no-watch", dest="watch", action="store_false", help="只发不等")
    p.add_argument("--timeout", type=int, default=120, help="跟踪超时秒数，默认 120")
    p.add_argument("--interval", type=float, default=2.0, help="轮询间隔秒数，默认 2")
    p.add_argument("--message-id", help="只查询指定消息（配合 --inspect）")
    p.add_argument("--inspect", action="store_true", help="打印指定消息的明细与操作流水")
    return p.parse_args()


def sign(secret, method, path, query, body_bytes, timestamp, nonce):
    """签名串：METHOD\nPATH\nCANONICAL_QUERY\nSHA256(body)\ntimestamp\nnonce"""
    body_hash = hashlib.sha256(body_bytes or b"").hexdigest()
    string_to_sign = "\n".join([method.upper(), path, query or "", body_hash, timestamp, nonce])
    digest = hmac.new(secret.encode("utf-8"), string_to_sign.encode("utf-8"), hashlib.sha256).digest()
    return base64.b64encode(digest).decode()


def call(base_url, secret, method, path, body=None, params=None, app_key=None, timeout=30):
    query = ""
    if params:
        pairs = sorted((urllib.parse.quote(str(k), safe=""), urllib.parse.quote(str(v), safe=""))
                       for k, v in params)
        query = "&".join("%s=%s" % (k, v) for k, v in pairs)

    url = base_url.rstrip("/") + path + (("?" + query) if query else "")
    body_bytes = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else b""
    timestamp = str(int(time.time() * 1000))          # 毫秒，容差 300s
    nonce = "drill" + "".join(random.choices(string.ascii_lowercase + string.digits, k=20))
    signature = sign(secret, method, path, query, body_bytes, timestamp, nonce)

    req = urllib.request.Request(url, data=body_bytes if body is not None else None, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    req.add_header("X-MC-Access-Key", app_key)
    req.add_header("X-MC-Timestamp", timestamp)
    req.add_header("X-MC-Nonce", nonce)
    req.add_header("X-MC-Signature", signature)

    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, _loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return e.code, _loads(e.read().decode("utf-8"))
    except Exception as e:
        return 0, {"code": "CONNECTION_ERROR", "message": str(e)}


def _loads(raw):
    try:
        return json.loads(raw) if raw else {}
    except json.JSONDecodeError:
        return {"code": "NON_JSON", "message": raw[:400]}


def guess_receive_type(value):
    if "@" in value:
        return "EMAIL"
    digits = value.replace("+", "").replace("-", "").replace(" ", "")
    if digits.isdigit() and 7 <= len(digits) <= 15:
        return "MOBILE"
    if value.startswith("o") and len(value) >= 25:
        return "OPENID"
    return "USER_ID"


def collect_vars(pairs):
    out = {}
    for item in pairs:
        if "=" not in item:
            raise ValueError("变量格式应为 K=V，实际: %s" % item)
        k, v = item.split("=", 1)
        out[k.strip()] = v.strip()
    return out


def is_ok(resp):
    """统一成功判定：服务端 code 是字符串 "0"，不要和整数 0 直接比较"""
    return isinstance(resp, dict) and str(resp.get("code")) == "0"


def data_of(resp):
    return resp.get("data") if isinstance(resp, dict) and isinstance(resp.get("data"), dict) else resp


def preview(args, secret):
    """预渲染同样走 SendMessageRequest 契约，因此必填字段一个都不能少"""
    receive_type = args.receive_type or guess_receive_type(args.receiver)
    body = {
        "appKey": args.app_key,
        "sceneCode": args.scene,
        "bizId": "preview-%s" % int(time.time() * 1000),
        "receiveType": receive_type,
        "receiveValue": args.receiver,
        "variables": collect_vars(args.var),
    }
    status, resp = call(args.base_url, secret, "POST", "/api/v1/messages/preview", body=body,
                        app_key=args.app_key)
    print("\n[preview] HTTP %s（不落库、不发送、不消耗配额）" % status)
    print(json.dumps(resp, ensure_ascii=False, indent=2))
    return 0 if status == 200 and is_ok(resp) else 1


def inspect(args, secret):
    path = "/api/v1/messages/%s" % args.message_id
    status, resp = call(args.base_url, secret, "GET", path, app_key=args.app_key)
    print("\n[inspect] HTTP %s" % status)
    print(json.dumps(resp, ensure_ascii=False, indent=2))
    return 0 if status == 200 and is_ok(resp) else 1


def send_once(args, secret):
    receive_type = args.receive_type or guess_receive_type(args.receiver)
    biz_id = args.biz_id or ("drill-%s-%s" % (
        time.strftime("%Y%m%d%H%M%S"), "".join(random.choices(string.digits, k=6))))

    body = {
        "appKey": args.app_key,
        "sceneCode": args.scene,
        "bizId": biz_id,
        "receiveType": receive_type,
        "receiveValue": args.receiver,
        "variables": collect_vars(args.var),
    }
    if args.tenant_id:
        body["tenantId"] = args.tenant_id
    if args.callback_url:
        body["callbackUrl"] = args.callback_url
    if args.force:
        body["forceSend"] = True

    print("\n=== 发送请求 ===")
    print("POST %s/api/v1/messages" % args.base_url.rstrip("/"))
    print("  sceneCode   : %s" % args.scene)
    print("  bizId       : %s" % biz_id)
    print("  receive     : %s (%s)" % (args.receiver, receive_type))
    print("  variables   : %s" % json.dumps(body["variables"], ensure_ascii=False))
    if args.callback_url:
        print("  callbackUrl : %s" % args.callback_url)

    status, resp = call(args.base_url, secret, "POST", "/api/v1/messages", body=body,
                        app_key=args.app_key)
    print("\n[response] HTTP %s" % status)
    print(json.dumps(resp, ensure_ascii=False, indent=2))

    data = data_of(resp)
    message_id = data.get("messageId") if isinstance(data, dict) else None
    if not is_ok(resp) or not message_id:
        print("\n受理失败，联调中止。请对照 docs/08 错误码表排查。")
        return 1, None

    print("\n受理成功，messageId = %s" % message_id)
    return 0, message_id


def watch(args, secret, message_id):
    print("\n=== 跟踪发送结果（最多 %ss）===" % args.timeout)
    deadline = time.time() + args.timeout
    last = None
    while time.time() < deadline:
        status, resp = call(args.base_url, secret, "GET", "/api/v1/messages/%s" % message_id,
                            app_key=args.app_key)
        data = data_of(resp)
        if not isinstance(data, dict):
            print("  查询异常: HTTP %s %s" % (status, resp))
            return 1

        state = data.get("status")
        if state != last:
            print("  [%s] status=%-16s channel=%-12s retry=%s/%s" % (
                time.strftime("%H:%M:%S"), state,
                data.get("channelType") or data.get("channelInstanceCode") or "-",
                data.get("retryCount"), data.get("maxRetry")))
            if data.get("errorCode"):
                print("        errorCode=%s" % data.get("errorCode"))
                print("        errorMsg =%s" % data.get("errorMsg"))
            last = state

        if state in TERMINAL_STATUS:
            print("\n=== 终态 ===")
            print(json.dumps(data, ensure_ascii=False, indent=2))
            if state == "SUCCESS":
                print("\n判定：渠道回执成功。请到阿里云/微信后台核对是否真实送达（见 docs/09 §5）。")
                return 0
            print("\n判定：%s。按 docs/09 的映射表确认该 errorCode 是否属于预期的分类。" % state)
            return 1
        time.sleep(args.interval)

    print("\n跟踪超时（%ss），消息仍在处理中。messageId=%s，可稍后加 --message-id 复查。"
          % (args.timeout, message_id))
    return 1


def main():
    args = parse_args()

    if args.inspect:
        if not args.message_id:
            print("--inspect 需要同时提供 --message-id", file=sys.stderr)
            return 2
        if not (args.app_key and args.app_secret):
            print("需要 --app-key / --app-secret", file=sys.stderr)
            return 2
        return inspect(args, args.app_secret)

    if not (args.app_key and args.app_secret):
        print("需要 --app-key / --app-secret（接入方凭证）", file=sys.stderr)
        return 2
    if not args.receiver:
        print("需要 --receiver（preview 也必须提供，因为契约校验要求 receiveType/receiveValue）",
              file=sys.stderr)
        return 2

    if args.preview:
        return preview(args, args.app_secret)

    code, message_id = send_once(args, args.app_secret)
    if code != 0 or not args.watch:
        return code
    return watch(args, args.app_secret, message_id)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print("\n已中断")
        sys.exit(130)
    except ValueError as e:
        print("参数错误: %s" % e, file=sys.stderr)
        sys.exit(2)
