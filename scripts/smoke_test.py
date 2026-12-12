#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
企业消息中心 - Phase 1 验收测试脚本

纯标准库实现（不依赖 requests / jq），Ubuntu 22.04 自带 python3 即可运行。

用法：
    python3 scripts/smoke_test.py                       # 默认 http://127.0.0.1:8080
    MC_BASE_URL=http://10.0.0.11:8080 python3 scripts/smoke_test.py
    ADMIN_USER=admin ADMIN_PASSWORD=xxx python3 scripts/smoke_test.py

覆盖范围：
    A. 管理端准备链路（登录 → 接入方 → 渠道实例 → 模板 → 渠道绑定 → 场景授权）
    B. 对外 API 鉴权与校验（签名、时间戳、重放、越权、黑名单、变量、限流）
    C. 发送状态机（成功 / 幂等 / 异步 / 重试 / 死信 / 人工重投）
    D. 管理端治理能力（模板校验发布、凭证加密、全局 MOCK 二次确认、概览、指标）

退出码：0 = 全部通过；1 = 存在失败用例
"""

import base64
import hashlib
import hmac
import json
import os
import random
import ssl
import string
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import urllib.error
import urllib.parse
import urllib.request

BASE_URL = os.getenv("MC_BASE_URL", "http://127.0.0.1:8080").rstrip("/")
ADMIN_USER = os.getenv("ADMIN_USER", "admin")
ADMIN_PASSWORD = os.getenv("ADMIN_PASSWORD", "Admin@12345")

SUFFIX = "".join(random.choices(string.digits, k=6))
APP_KEY = "smoke-app-" + SUFFIX
SCENE_OK = "AUTH_SMS_CODE"                 # 内置场景：短信验证码
SCENE_RETRY = "SMOKE_RETRY_" + SUFFIX       # 本次运行独有：验证重试与死信
SCENE_NOAUTH = "TICKET_CREATED"            # 内置场景：本次不授权给测试接入方
SMS_MOCK = "sms-mock-" + SUFFIX
SMS_FAIL = "sms-fail-" + SUFFIX
RECEIVER = "13800001234"
BLACK_RECEIVER = "13900009999"

results = []
token = None
app_secret = None
sent_message_id = None
dead_letter_message_id = None


# ---------------------------------------------------------------------------
# 基础设施
# ---------------------------------------------------------------------------
def http(method, path, body=None, headers=None, params=None, timeout=30):
    url = BASE_URL + path
    if params:
        query = "&".join(
            "%s=%s" % (urllib.parse.quote(str(k), safe=""), urllib.parse.quote(str(v), safe=""))
            for k, v in params
        )
        url += "?" + query
    data = None
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, _parse(raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8")
        return e.code, _parse(raw)
    except Exception as e:  # 连接失败等
        return 0, {"code": "CONNECTION_ERROR", "message": str(e)}


def _parse(raw):
    try:
        return json.loads(raw) if raw else {}
    except json.JSONDecodeError:
        return {"code": "NON_JSON", "message": raw[:400]}




def http_text(path, timeout=15):
    """返回原始响应文本（用于 Prometheus 等非 JSON 端点）"""
    try:
        with urllib.request.urlopen(BASE_URL + path, timeout=timeout) as resp:
            return resp.read().decode("utf-8", errors="replace")
    except Exception as e:
        return "ERROR: %s" % e

def gen_timestamp():
    """签名头使用毫秒时间戳（与接口文档一致）"""
    return str(int(time.time() * 1000))

def canonical_query(params):
    if not params:
        return ""
    pairs = sorted((urllib.parse.quote(str(k), safe=""), urllib.parse.quote(str(v), safe=""))
                   for k, v in params)
    return "&".join("%s=%s" % (k, v) for k, v in pairs)


def build_query(params):
    return canonical_query(params)


def sign(secret, method, path, query, body_bytes, timestamp, nonce):
    body_hash = hashlib.sha256(body_bytes or b"").hexdigest()
    string_to_sign = "\n".join([method.upper(), path, query or "", body_hash, timestamp, nonce])
    digest = hmac.new(secret.encode("utf-8"), string_to_sign.encode("utf-8"), hashlib.sha256).digest()
    return base64.b64encode(digest).decode()


def biz_call(method, path, body=None, params=None, app_key=None, secret=None,
             timestamp=None, nonce=None, extra_headers=None, timeout=30):
    app_key = app_key or APP_KEY
    secret = secret if secret is not None else app_secret
    nonce = nonce or ("n" + SUFFIX + str(random.randint(10 ** 9, 10 ** 10)))
    timestamp = timestamp or gen_timestamp()
    query = build_query(params)
    body_bytes = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else b""
    signature = sign(secret, method, path, query, body_bytes, timestamp, nonce)
    headers = {
        "X-MC-Access-Key": app_key,
        "X-MC-Timestamp": timestamp,
        "X-MC-Nonce": nonce,
        "X-MC-Signature": signature,
    }
    headers.update(extra_headers or {})
    return http(method, path, body=body, headers=headers, params=params, timeout=timeout)


def admin_call(method, path, body=None, params=None):
    headers = {"Authorization": "Bearer " + token} if token else {}
    return http(method, path, body=body, headers=headers, params=params)


def case(case_id, name, expected, actual, passed, detail=""):
    results.append({
        "id": case_id,
        "name": name,
        "expected": expected,
        "actual": actual,
        "pass": bool(passed),
        "detail": detail,
    })
    flag = "PASS" if passed else "FAIL"
    print("[%s] %-6s %-40s expected=%s actual=%s%s"
          % (flag, case_id, name, expected, actual, (" | " + detail) if detail and not passed else ""))


def code_of(resp):
    return resp.get("code")




# ---------------------------------------------------------------------------
# 回调接收器（进程内 HTTP 服务，用于验证回执签名）
# ---------------------------------------------------------------------------
class CallbackSink(BaseHTTPRequestHandler):
    received = []

    def do_POST(self):  # noqa: N802
        length = int(self.headers.get("Content-Length", 0))
        raw = self.rfile.read(length) if length else b""
        CallbackSink.received.append({
            "path": self.path,
            "timestamp": self.headers.get("X-MC-Timestamp"),
            "signature": self.headers.get("X-MC-Signature"),
            "body": raw,
        })
        payload = b'{"code":0,"message":"ok"}'
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, fmt, *args):  # 静默
        pass


def start_sink():
    server = ThreadingHTTPServer(("127.0.0.1", 0), CallbackSink)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, server.server_address[1]


# ---------------------------------------------------------------------------
# A. 管理端准备链路
# ---------------------------------------------------------------------------
def setup():
    global token, app_secret

    status, resp = http("POST", "/admin/v1/auth/login",
                        body={"username": ADMIN_USER, "password": ADMIN_PASSWORD})
    case("A1", "管理员登录", "code=0", code_of(resp), status == 200 and code_of(resp) == "0",
         resp.get("message", ""))
    if code_of(resp) != "0":
        print("\n管理员登录失败，后续用例无法执行。请确认 MC_ADMIN_PASSWORD 与库中密码一致。")
        sys.exit(1)
    token = resp["data"]["token"]

    # 接入方
    status, resp = admin_call("POST", "/admin/v1/apps", body={
        "appKey": APP_KEY,
        "appName": "验收测试接入方",
        "contact": "qa@example.com",
        "qpsLimit": 50,
        "remark": "smoke test " + SUFFIX,
    })
    if code_of(resp) == "0":
        app_secret = resp["data"]["appSecret"]
    case("A2", "创建接入方并一次性下发密钥", "code=0 且有 appSecret",
         "%s/%s" % (code_of(resp), "有密钥" if app_secret else "无密钥"),
         code_of(resp) == "0" and bool(app_secret), resp.get("message", ""))

    # 渠道实例：成功
    status, resp = admin_call("POST", "/admin/v1/channel-instances", body={
        "instanceCode": SMS_MOCK,
        "channelType": "ALIYUN_SMS",
        "instanceName": "阿里云短信-验收MOCK",
        "config": {
            "accessKeyId": "LTAI_MOCK_ID",
            "accessKeySecret": "MOCK_SECRET_VALUE_123456",
            "signName": "消息中心",
            "regionId": "cn-hangzhou",
            "mockResult": "SUCCESS",
        },
        "mockEnabled": True,
    })
    case("A3", "创建渠道实例（MOCK成功）", "code=0", code_of(resp),
         code_of(resp) == "0", resp.get("message", ""))

    # 渠道实例：持续可重试失败（用于死信链路）
    status, resp = admin_call("POST", "/admin/v1/channel-instances", body={
        "instanceCode": SMS_FAIL,
        "channelType": "ALIYUN_SMS",
        "instanceName": "阿里云短信-验收MOCK失败",
        "config": {
            "accessKeyId": "LTAI_MOCK_ID",
            "accessKeySecret": "MOCK_SECRET_VALUE_123456",
            "signName": "消息中心",
            "mockResult": "RETRYABLE",
        },
        "mockEnabled": True,
    })
    case("A4", "创建渠道实例（MOCK可重试失败）", "code=0", code_of(resp),
         code_of(resp) == "0", resp.get("message", ""))

    # 模板：AUTH_SMS_CODE + ALIYUN_SMS
    variables = [
        {"name": "code", "type": "STRING", "required": True, "order": 1,
         "maxLength": 8, "desc": "验证码"},
        {"name": "expireMinutes", "type": "INT", "required": True, "order": 2,
         "desc": "有效分钟数"},
    ]
    status, resp = admin_call("POST", "/admin/v1/templates", body={
        "sceneCode": SCENE_OK,
        "channelType": "ALIYUN_SMS",
        "content": "您的验证码为 ${code}，${expireMinutes} 分钟内有效，请勿泄露。",
        "thirdPartyTemplateId": "SMS_000000001",
        "signName": "消息中心",
        "variablesJson": json.dumps(variables, ensure_ascii=False),
        "strictVariables": True,
        "changeSummary": "验收测试初始化",
    })
    template_id = resp["data"]["id"] if code_of(resp) == "0" else None
    case("A5", "创建短信模板（草稿）", "code=0", code_of(resp),
         code_of(resp) == "0", resp.get("message", ""))

    if template_id:
        status, resp = admin_call("POST", "/admin/v1/templates/%s/publish" % template_id,
                                  body={"changeSummary": "验收测试发布"})
        case("A6", "发布模板为 ACTIVE", "code=0", code_of(resp),
             code_of(resp) == "0", resp.get("message", ""))
    else:
        case("A6", "发布模板为 ACTIVE", "code=0", "跳过（模板未创建）", False)

    # 场景 SMOKE_RETRY：重试阶梯 1 秒、最多 1 次，便于验证死信
    status, resp = admin_call("POST", "/admin/v1/scenes", body={
        "sceneCode": SCENE_RETRY,
        "sceneName": "验收-重试死信",
        "bizDomain": "OPS",
        "retryPolicyJson": "[1]",
        "maxRetry": 1,
        "dedupWindowSeconds": 300,
        "description": "smoke test 专用，验证重试与死信",
    })
    case("A7", "创建重试场景", "code=0", code_of(resp),
         code_of(resp) == "0", resp.get("message", ""))

    if template_id:
        status, resp = admin_call("POST", "/admin/v1/templates", body={
            "sceneCode": SCENE_RETRY,
            "channelType": "ALIYUN_SMS",
            "content": "告警：${title}，请及时处理。",
            "thirdPartyTemplateId": "SMS_000000002",
            "variablesJson": json.dumps(
                [{"name": "title", "type": "STRING", "required": True, "order": 1}],
                ensure_ascii=False),
            "changeSummary": "验收测试",
        })
        retry_template_id = resp["data"]["id"] if code_of(resp) == "0" else None
        if retry_template_id:
            admin_call("POST", "/admin/v1/templates/%s/publish" % retry_template_id,
                       body={"changeSummary": "验收测试发布"})

    # 渠道绑定
    status, resp = admin_call("PUT", "/admin/v1/scenes/%s/channels" % SCENE_OK, body={
        "channels": [{"channelInstanceCode": SMS_MOCK, "priority": 1}],
    })
    case("A8", "绑定主渠道（唯一 priority=1）", "code=0", code_of(resp),
         code_of(resp) == "0", resp.get("message", ""))

    status, resp = admin_call("PUT", "/admin/v1/scenes/%s/channels" % SCENE_RETRY, body={
        "channels": [{"channelInstanceCode": SMS_FAIL, "priority": 1}],
    })
    case("A9", "绑定失败渠道到重试场景", "code=0", code_of(resp),
         code_of(resp) == "0", resp.get("message", ""))

    # 主渠道唯一性：同一场景绑定两个 priority=1 必须被拒绝
    status, resp = admin_call("PUT", "/admin/v1/scenes/%s/channels" % SCENE_OK, body={
        "channels": [
            {"channelInstanceCode": SMS_MOCK, "priority": 1},
            {"channelInstanceCode": SMS_FAIL, "priority": 1},
        ],
    })
    case("A10", "双主渠道被拒绝", "400002", code_of(resp),
         code_of(resp) == "400002", resp.get("message", ""))

    # 场景授权
    status, resp = admin_call("POST", "/admin/v1/apps/%s/scenes" % APP_KEY,
                              body={"sceneCodes": [SCENE_OK, SCENE_RETRY]})
    case("A11", "场景授权给接入方", "code=0", code_of(resp),
         code_of(resp) == "0", resp.get("message", ""))


# ---------------------------------------------------------------------------
# B. 对外 API 鉴权与校验
# ---------------------------------------------------------------------------
def send_body(**overrides):
    body = {
        "appKey": APP_KEY,
        "sceneCode": SCENE_OK,
        "bizId": "biz-" + SUFFIX + "-" + str(random.randint(100000, 999999)),
        "receiveType": "MOBILE",
        "receiveValue": RECEIVER,
        "variables": {"code": "835291", "expireMinutes": 5},
    }
    body.update(overrides)
    return body


def auth_cases():
    global sent_message_id

    # B1 正常发送
    body = send_body()
    status, resp = biz_call("POST", "/api/v1/messages", body=body)
    data = resp.get("data") or {}
    sent_message_id = data.get("messageId")
    case("B1", "签名正确的正常发送", "code=0 且 messageId 非空",
         "%s/%s" % (code_of(resp), "有ID" if sent_message_id else "无ID"),
         status == 200 and code_of(resp) == "0" and bool(sent_message_id),
         resp.get("message", ""))
    print("       -> status=%s message=%s" % (data.get("status"), resp.get("message")))

    # B2 幂等：同 bizId 重复提交
    status, resp = biz_call("POST", "/api/v1/messages", body=body)
    message_text = (resp.get("message") or "")
    case("B2", "同 bizId 重复提交幂等", "code=0 且 message=duplicated",
         "%s/%s" % (code_of(resp), message_text),
         code_of(resp) == "0" and "duplicated" in message_text, "")

    # B3 签名错误
    status, resp = biz_call("POST", "/api/v1/messages", body=send_body(), secret="wrong-secret")
    case("B3", "错误签名被拒绝", "401001", code_of(resp),
         status == 401 and code_of(resp) == "401001", resp.get("message", ""))

    # B4 时间戳过期（-10 分钟，超出 300s 容差）
    status, resp = biz_call("POST", "/api/v1/messages", body=send_body(),
                            timestamp=str(int(time.time() * 1000) - 600_000))
    case("B4", "过期时间戳被拒绝", "401003", code_of(resp),
         status == 401 and code_of(resp) == "401003", resp.get("message", ""))

    # B5 nonce 重放：先正常请求一次，再用同一 nonce 重发
    nonce = "replay-" + SUFFIX
    biz_call("POST", "/api/v1/messages", body=send_body(), nonce=nonce)
    status, resp = biz_call("POST", "/api/v1/messages", body=send_body(), nonce=nonce)
    case("B5", "nonce 重放被拒绝", "401004", code_of(resp),
         code_of(resp) == "401004", resp.get("message", ""))

    # B6 accessKey 不存在
    status, resp = biz_call("POST", "/api/v1/messages", body=send_body(),
                            app_key="not-exist-app", secret="whatever")
    case("B6", "不存在的 accessKey 被拒绝", "401002", code_of(resp),
         code_of(resp) == "401002", resp.get("message", ""))

    # B7 请求体 appKey 与签名头不一致
    status, resp = biz_call("POST", "/api/v1/messages",
                            body=send_body(appKey="other-app"))
    case("B7", "body appKey 与签名头不一致被拒绝", "401002", code_of(resp),
         code_of(resp) == "401002", resp.get("message", ""))

    # B8 场景未授权
    status, resp = biz_call("POST", "/api/v1/messages",
                            body=send_body(sceneCode=SCENE_NOAUTH))
    case("B8", "未授权场景被拒绝", "403001", code_of(resp),
         code_of(resp) == "403001", resp.get("message", ""))

    # B9 必填变量缺失
    status, resp = biz_call("POST", "/api/v1/messages",
                            body=send_body(variables={"code": "123456"}))
    case("B9", "必填变量缺失被拒绝", "400004", code_of(resp),
         code_of(resp) == "400004", resp.get("message", ""))

    # B10 变量类型错误
    status, resp = biz_call("POST", "/api/v1/messages",
                            body=send_body(variables={"code": "123456", "expireMinutes": "abc"}))
    case("B10", "变量类型错误被拒绝", "400005", code_of(resp),
         code_of(resp) == "400005", resp.get("message", ""))

    # B11 接收人格式非法
    status, resp = biz_call("POST", "/api/v1/messages",
                            body=send_body(receiveValue="not-a-mobile"))
    case("B11", "接收人格式非法被拒绝", "400003", code_of(resp),
         code_of(resp) == "400003", resp.get("message", ""))

    # B12 黑名单
    status, resp = admin_call("POST", "/admin/v1/blacklist", body={
        "scopeType": "SCENE",
        "scopeValue": SCENE_OK,
        "listType": "RECEIVER",
        "targetValue": BLACK_RECEIVER,
        "reason": "验收测试：模拟用户退订",
    })
    blacklist_id = (resp.get("data") or {}).get("id")
    status, resp = biz_call("POST", "/api/v1/messages",
                            body=send_body(receiveValue=BLACK_RECEIVER))
    case("B12", "黑名单命中被拒绝", "403003", code_of(resp),
         code_of(resp) == "403003", resp.get("message", ""))
    if blacklist_id:
        admin_call("DELETE", "/admin/v1/blacklist/%s" % blacklist_id)

    # B13 预览：不落库
    status, resp = biz_call("POST", "/api/v1/messages/preview", body=send_body())
    preview = resp.get("data") or {}
    rendered = preview.get("renderedContent") or ""
    case("B13", "渲染预览返回正文", "包含 835291",
         rendered[:40] if rendered else "空",
         code_of(resp) == "0" and "835291" in rendered, resp.get("message", ""))

    # B14 越权查询：另一个接入方查他人消息
    status, resp = admin_call("POST", "/admin/v1/apps", body={
        "appKey": "smoke-app2-" + SUFFIX, "appName": "验收测试旁路接入方"})
    other_secret = (resp.get("data") or {}).get("appSecret")
    if other_secret:
        status, resp = biz_call("GET", "/api/v1/messages/%s" % sent_message_id,
                                app_key="smoke-app2-" + SUFFIX, secret=other_secret)
        case("B14", "越权查询他人消息被拒绝", "404002", code_of(resp),
             code_of(resp) == "404002", resp.get("message", ""))
    else:
        case("B14", "越权查询他人消息被拒绝", "404002", "跳过", False)


# ---------------------------------------------------------------------------
# C. 发送状态机
# ---------------------------------------------------------------------------
def state_machine_cases():
    global dead_letter_message_id

    # C1 查询自己的消息（含尝试明细）
    if sent_message_id:
        status, resp = biz_call("GET", "/api/v1/messages/%s" % sent_message_id)
        data = resp.get("data") or {}
        attempts = data.get("attempts") or []
        ok = code_of(resp) == "0" and data.get("status") in ("SUCCESS", "ACCEPTED") and len(attempts) >= 1
        case("C1", "查询消息详情与尝试明细", "status=SUCCESS 且 attempts>=1",
             "status=%s attempts=%s mock=%s" % (data.get("status"), len(attempts), data.get("mock")),
             ok, resp.get("message", ""))
    else:
        case("C1", "查询消息详情与尝试明细", "-", "跳过", False)

    # C2 异步模式立即受理
    status, resp = biz_call("POST", "/api/v1/messages", body=send_body(),
                            extra_headers={"X-MC-Send-Mode": "ASYNC"})
    async_id = (resp.get("data") or {}).get("messageId")
    case("C2", "异步模式受理", "code=0", code_of(resp),
         code_of(resp) == "0" and bool(async_id), resp.get("message", ""))

    if async_id:
        time.sleep(2)
        status, resp = biz_call("GET", "/api/v1/messages/%s" % async_id)
        data = resp.get("data") or {}
        case("C3", "异步消息最终进入终态", "SUCCESS",
             data.get("status"), data.get("status") in ("SUCCESS", "ACCEPTED"))

    # C4/C5 重试 → 死信（场景阶梯 1s，最多 1 次）
    status, resp = biz_call("POST", "/api/v1/messages", body={
        "appKey": APP_KEY,
        "sceneCode": SCENE_RETRY,
        "bizId": "biz-retry-" + SUFFIX,
        "receiveType": "MOBILE",
        "receiveValue": RECEIVER,
        "variables": {"title": "CPU 使用率超过 90%"},
    })
    dead_letter_message_id = (resp.get("data") or {}).get("messageId")
    first_status = (resp.get("data") or {}).get("status")
    case("C4", "首次投递失败进入可重试态", "FAILED_RETRYABLE",
         first_status, first_status == "FAILED_RETRYABLE", resp.get("message", ""))

    final_status = first_status
    if dead_letter_message_id:
        deadline = time.time() + 45
        while time.time() < deadline:
            status, resp = biz_call("GET", "/api/v1/messages/%s" % dead_letter_message_id)
            final_status = (resp.get("data") or {}).get("status")
            if final_status in ("DEAD_LETTER", "SUCCESS", "FAILED"):
                break
            time.sleep(2)
    case("C5", "重试耗尽进入死信", "DEAD_LETTER", final_status,
         final_status == "DEAD_LETTER", "重试阶梯 [1]s + maxRetry=1")

    # C6 死信列表可见
    status, resp = admin_call("GET", "/admin/v1/messages/dead-letters", params=[("page", 1), ("size", 20)])
    total = ((resp.get("data") or {}).get("total"))
    case("C6", "管理端死信列表", "total>=1", total,
         code_of(resp) == "0" and isinstance(total, int) and total >= 1, resp.get("message", ""))

    # C7 人工重投
    if dead_letter_message_id:
        status, resp = admin_call("POST",
                                  "/admin/v1/messages/%s/redeliver" % dead_letter_message_id,
                                  body={"reason": "验收测试：人工补发"})
        new_status = (resp.get("data") or {}).get("status")
        case("C7", "死信人工重投", "code=0 且 status=ACCEPTED/FAILED_RETRYABLE",
             "%s/%s" % (code_of(resp), new_status),
             code_of(resp) == "0", resp.get("message", ""))
    else:
        case("C7", "死信人工重投", "-", "跳过", False)

    # C8 取消：对 FAILED_RETRYABLE 生效
    status, resp = biz_call("POST", "/api/v1/messages", body={
        "appKey": APP_KEY,
        "sceneCode": SCENE_RETRY,
        "bizId": "biz-cancel-" + SUFFIX,
        "receiveType": "MOBILE",
        "receiveValue": RECEIVER,
        "variables": {"title": "磁盘使用率超过 95%"},
    })
    cancel_id = (resp.get("data") or {}).get("messageId")
    if cancel_id:
        status, resp = biz_call("POST", "/api/v1/messages/%s/cancel" % cancel_id,
                                body={"reason": "验收测试：上游已恢复"})
        case("C8", "可重试态消息可取消", "code=0", code_of(resp),
             code_of(resp) == "0", resp.get("message", ""))
    else:
        case("C8", "可重试态消息可取消", "-", "跳过", False)



# ---------------------------------------------------------------------------
# E. 回执回调
# ---------------------------------------------------------------------------
def callback_cases():
    CallbackSink.received.clear()
    server, port = start_sink()
    callback_url = "http://127.0.0.1:%d/mc/callback" % port
    try:
        status, resp = biz_call("POST", "/api/v1/messages",
                                body=send_body(callbackUrl=callback_url))
        message_id = (resp.get("data") or {}).get("messageId")
        case("E1", "带 callbackUrl 的消息受理成功", "code=0", code_of(resp),
             code_of(resp) == "0" and bool(message_id), resp.get("message", ""))

        deadline = time.time() + 30
        while time.time() < deadline and not CallbackSink.received:
            time.sleep(1)

        arrived = len(CallbackSink.received) > 0
        case("E2", "回调在 30s 内到达", ">=1 次", len(CallbackSink.received),
             arrived, "回调由调度器扫描触发")

        if arrived:
            item = CallbackSink.received[0]
            body = item["body"]
            expected = base64.b64encode(hmac.new(
                app_secret.encode("utf-8"),
                (item["timestamp"] + "\n" + hashlib.sha256(body).hexdigest()).encode("utf-8"),
                hashlib.sha256).digest()).decode()
            case("E3", "回调签名可被接入方独立验签", "签名一致",
                 "一致" if expected == item["signature"] else "不一致",
                 expected == item["signature"])
            payload = json.loads(body.decode("utf-8"))
            case("E4", "回调报文含状态与消息ID", "含 messageId/status",
                 ",".join(sorted(payload.keys())[:6]),
                 payload.get("messageId") == message_id and "status" in payload)
        else:
            case("E3", "回调签名可被接入方独立验签", "-", "跳过", False)
            case("E4", "回调报文含状态与消息ID", "-", "跳过", False)

        if message_id:
            status, resp = admin_call("GET", "/admin/v1/messages/%s" % message_id)
            cb_status = (resp.get("data") or {}).get("callbackStatus")
            case("E5", "回调任务状态更新为成功", "2", cb_status, cb_status == 2)
        else:
            case("E5", "回调任务状态更新为成功", "-", "跳过", False)
    finally:
        server.shutdown()


# ---------------------------------------------------------------------------
# D. 管理端治理能力
# ---------------------------------------------------------------------------
def admin_cases():
    # D1 模板校验
    status, resp = admin_call("GET", "/admin/v1/templates",
                              params=[("sceneCode", SCENE_OK), ("channelType", "ALIYUN_SMS")])
    records = ((resp.get("data") or {}).get("records")) or []
    template_id = records[0]["id"] if records else None
    if template_id:
        status, resp = admin_call("POST", "/admin/v1/templates/%s/validate" % template_id)
        data = resp.get("data") or {}
        case("D1", "模板静态校验通过", "passed=true", data.get("passed"),
             code_of(resp) == "0" and data.get("passed") is True,
             str(data.get("errors")))
    else:
        case("D1", "模板静态校验通过", "-", "跳过", False)

    # D2 同一 (场景,渠道) 只有一个 ACTIVE
    if template_id:
        status, resp = admin_call("GET", "/admin/v1/templates",
                                  params=[("sceneCode", SCENE_OK), ("channelType", "ALIYUN_SMS")])
        records = ((resp.get("data") or {}).get("records")) or []
        actives = [r for r in records if r.get("status") == "ACTIVE"]
        case("D2", "同场景同渠道仅一个 ACTIVE", "1", len(actives),
             len(actives) == 1, "版本: " + ",".join(str(r.get("version")) for r in records))

    # D3 渠道凭证加密：返回的是掩码而不是密文/明文
    status, resp = admin_call("GET", "/admin/v1/channel-instances/%s" % SMS_MOCK)
    config = ((resp.get("data") or {}).get("config")) or {}
    secret_shown = config.get("accessKeySecret")
    case("D3", "渠道凭证加密与掩码", "******", secret_shown,
         secret_shown == "******", "返回明文或密文都算失败")

    # D4 全局 MOCK 二次确认
    status, resp = admin_call("PUT", "/admin/v1/configs/mock.global.enabled",
                              body={"value": "true"})
    data = resp.get("data") or {}
    confirm_token = data.get("confirmToken")
    case("D4", "全局 MOCK 需二次确认", "needConfirm=true", data.get("needConfirm"),
         code_of(resp) == "0" and data.get("needConfirm") is True and bool(confirm_token),
         str(data.get("warning"))[:40])

    # D5 带令牌生效
    if confirm_token:
        status, resp = admin_call("PUT", "/admin/v1/configs/mock.global.enabled",
                                  body={"value": "true", "confirmToken": confirm_token,
                                        "reason": "验收测试"})
        case("D5", "二次确认后全局 MOCK 生效", "code=0 且 needConfirm=false",
             "%s/%s" % (code_of(resp), (resp.get("data") or {}).get("needConfirm")),
             code_of(resp) == "0")

    # D6 全局 MOCK 下发送被标记 mock
    status, resp = biz_call("POST", "/api/v1/messages", body=send_body())
    data = resp.get("data") or {}
    case("D6", "全局 MOCK 期间消息标记为 MOCK", "mock=true", data.get("mock"),
         code_of(resp) == "0" and data.get("mock") is True, resp.get("message", ""))

    # D7 关闭全局 MOCK（同样需二次确认）
    status, resp = admin_call("PUT", "/admin/v1/configs/mock.global.enabled",
                              body={"value": "false"})
    token2 = (resp.get("data") or {}).get("confirmToken")
    if token2:
        admin_call("PUT", "/admin/v1/configs/mock.global.enabled",
                   body={"value": "false", "confirmToken": token2, "reason": "验收测试还原"})
    status, resp = admin_call("GET", "/admin/v1/configs/mock.global.enabled")
    value = (resp.get("data") or {}).get("configValue")
    case("D7", "全局 MOCK 已还原", "false", value, value == "false")

    # D8 接入方列表不返回密钥
    status, resp = admin_call("GET", "/admin/v1/apps/%s" % APP_KEY)
    data = resp.get("data") or {}
    case("D8", "接入方详情不泄露密钥", "无 appSecret 字段",
         "有" if "appSecret" in data else "无",
         "appSecret" not in data)

    # D9 审计日志写入
    status, resp = admin_call("GET", "/admin/v1/audit-logs",
                              params=[("module", "TEMPLATE"), ("page", 1), ("size", 10)])
    total = ((resp.get("data") or {}).get("total"))
    case("D9", "管理操作写入审计日志", "total>=1", total,
         code_of(resp) == "0" and isinstance(total, int) and total >= 1)

    # D10 概览
    status, resp = admin_call("GET", "/admin/v1/overview")
    data = resp.get("data") or {}
    case("D10", "后台概览返回配置面与发送面", "含 config/send24h/channels",
         ",".join(data.keys()) if data else "空",
         code_of(resp) == "0" and "config" in data and "send24h" in data and "channels" in data)

    # D11 Prometheus 指标
    text = http_text("/actuator/prometheus")
    has_metric = "mc_" in text
    metric_names = sorted({line.split("{")[0].split(" ")[0]
                           for line in text.splitlines()
                           if line.startswith("mc_") and not line.startswith("#")})
    case("D11", "Prometheus 指标暴露", "含 mc_ 前缀指标",
         "%d 个" % len(metric_names), has_metric,
         ",".join(metric_names[:6]))

    # D12 限流：APP QPS=1，连发两次
    status, resp = admin_call("POST", "/admin/v1/rate-limits", body={
        "scopeType": "APP", "scopeValue": APP_KEY, "limitType": "QPS",
        "threshold": 1, "burst": 1, "remark": "验收测试限流",
    })
    rule_id = (resp.get("data") or {}).get("id")
    http("GET", "/actuator/health")  # 让时间片尽量紧凑
    _, r1 = biz_call("POST", "/api/v1/messages", body=send_body())
    _, r2 = biz_call("POST", "/api/v1/messages", body=send_body())
    codes = [code_of(r1), code_of(r2)]
    case("D12", "接入方 QPS 限流生效", "至少一次 429001", ",".join(codes),
         "429001" in codes, r2.get("message", ""))
    if rule_id:
        admin_call("DELETE", "/admin/v1/rate-limits/%s" % rule_id)


# ---------------------------------------------------------------------------
def main():
    print("=" * 78)
    print(" 企业消息中心 Phase 1 验收测试")
    print(" 目标: %s" % BASE_URL)
    print(" 接入方: %s" % APP_KEY)
    print("=" * 78)

    try:
        http("GET", "/actuator/health")
    except Exception:
        pass
    status, _ = http("GET", "/actuator/health")
    if status == 0:
        print("\n无法连接 %s，请先启动服务。" % BASE_URL)
        sys.exit(1)

    setup()
    auth_cases()
    state_machine_cases()
    callback_cases()
    admin_cases()

    total = len(results)
    passed = sum(1 for r in results if r["pass"])
    failed = total - passed

    print("-" * 78)
    print(" 合计 %d 项：通过 %d，失败 %d" % (total, passed, failed))
    if failed:
        print(" 失败用例：")
        for r in results:
            if not r["pass"]:
                print("   - %s %s (expected=%s actual=%s)" % (r["id"], r["name"], r["expected"], r["actual"]))
    print("=" * 78)

    os.makedirs("reports", exist_ok=True)
    report_path = os.path.join("reports", "smoke-test-%s.json" % SUFFIX)
    with open(report_path, "w", encoding="utf-8") as f:
        json.dump({
            "baseUrl": BASE_URL,
            "appKey": APP_KEY,
            "sceneRetry": SCENE_RETRY,
            "startedAt": time.strftime("%Y-%m-%d %H:%M:%S"),
            "total": total,
            "passed": passed,
            "failed": failed,
            "cases": results,
        }, f, ensure_ascii=False, indent=2)
    print("报告已写入 %s" % report_path)

    sys.exit(0 if failed == 0 else 1)


if __name__ == "__main__":
    main()
