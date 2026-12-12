#!/usr/bin/env python3
"""部署后真实端到端验收：建 mock 渠道 → 绑场景 → 发一条 → 跟踪到终态 → 清理。

只在目标机本地跑（用 127.0.0.1:8091），不依赖外部网络。

平台已移除 AccessKey/AccessSecret 签名鉴权（单租户），/api/** 直接调用即可，
不再需要构造 X-MC-Access-Key / Timestamp / Nonce / Signature。
"""
import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = (os.environ.get("MC_BASE_URL")
        or "http://127.0.0.1:%s" % os.environ.get("MC_SERVER_PORT", "8081")).rstrip("/")
INSTANCE = "mc-e2e-mock-sms"
# 用独立场景而不是复用 AUTH_SMS_CODE：模板没有物理删除接口（版本化保留），
# 挂在正式场景上会留下一条指向假第三方模板号的脏数据。
SCENE = "E2E_DEPLOY_CHECK"

PASS, FAIL = [], []


def check(name, ok, detail=""):
    (PASS if ok else FAIL).append(name)
    print("  [%s] %s%s" % ("OK  " if ok else "FAIL", name, ("：" + detail) if detail else ""))


def http(method, path, body=None, token=None, headers=None):
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"raw": raw}


def ok(resp):
    return isinstance(resp, dict) and str(resp.get("code")) == "0"


def api_call(method, path, body=None):
    """调用对外 API。单租户、无凭证：只需要 Content-Type。"""
    raw = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=raw, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read().decode("utf-8", "replace"))


def main():
    admin_pass = os.environ["MC_ADMIN_PASSWORD"]
    print("目标：%s\n" % BASE)

    print("── 准备")
    st, r = http("POST", "/admin/v1/auth/login", {"username": "admin", "password": admin_pass})
    if not ok(r):
        print("  管理员登录失败：%s" % r)
        return 1
    token = r["data"]["token"]
    check("管理员登录", True, "JWT 已获取")

    # 清理历史残留（上一次半途失败可能留下渠道实例）
    # 列表接口的 data 可能是数组、字符串数组或分页对象，统一归一化
    st, r = http("GET", "/admin/v1/channel-instances", None, token)
    # instances 接口的 data 可能是数组、字符串数组或分页对象，统一归一化
    data = r.get("data") or []
    if isinstance(data, dict):
        data = data.get("records") or data.get("list") or []
    for item in data:
        code = item if isinstance(item, str) else item.get("instanceCode")
        if code == INSTANCE:
            http("DELETE", "/admin/v1/channel-instances/%s" % INSTANCE, None, token)

    st, r = http("POST", "/admin/v1/scenes", {
        "sceneCode": SCENE, "sceneName": "部署端到端自检（可删）", "bizDomain": "OPS",
        "allowFallback": False, "dedupWindowSeconds": 86400, "maxRetry": 3,
        "mockEnabled": True, "status": 1, "description": "deploy_e2e.py 自动创建，验收后删除",
    }, token)
    check("创建临时场景", ok(r) or str(r.get("code")) == "400002", str(r.get("message")))

    st, r = http("POST", "/admin/v1/channel-instances", {
        "instanceCode": INSTANCE,
        "channelType": "ALIYUN_SMS",
        "instanceName": "部署验收用 Mock 短信",
        "mockEnabled": True,
        "config": {"accessKeyId": "mock-ak", "accessKeySecret": "mock-sk",
                   "signName": "验收签名", "regionId": "cn-hangzhou"},
        "remark": "deploy-e2e 临时实例，验收后删除",
    }, token)
    check("创建渠道实例", ok(r), str(r.get("message")))

    # 场景绑渠道的前置条件：该场景在该渠道下必须已有「已发布」模板。
    # 这是平台的有意约束——没有可用模板的绑定只会在发送时才失败，属延迟暴露。
    st, r = http("POST", "/admin/v1/templates", {
        "sceneCode": SCENE,
        "channelType": "ALIYUN_SMS",
        "content": "您的验证码为 ${code}，${expireMinutes} 分钟内有效，请勿泄露。",
        "thirdPartyTemplateId": "SMS_000000001",
        "signName": "部署验收",
        "variablesJson": json.dumps([
            {"name": "code", "type": "STRING", "required": True, "order": 1, "maxLength": 8},
            {"name": "expireMinutes", "type": "INT", "required": True, "order": 2},
        ], ensure_ascii=False),
        "strictVariables": True,
        "changeSummary": "部署端到端验收",
    }, token)
    tpl_id = (r.get("data") or {}).get("id") if ok(r) else None
    check("创建短信模板（草稿）", tpl_id is not None, str(r.get("message")))

    if tpl_id:
        st, r = http("POST", "/admin/v1/templates/%s/publish" % tpl_id,
                     {"changeSummary": "部署端到端验收发布"}, token)
        check("模板发布", ok(r), str(r.get("message")))

    st, r = http("PUT", "/admin/v1/scenes/%s/channels" % SCENE, {
        "channels": [{"channelInstanceCode": INSTANCE, "priority": 1, "fallbackEnabled": False}]
    }, token)
    check("绑定场景主渠道", ok(r), str(r.get("message")))

    print("\n── 发送（无凭证调用）")
    body = {
        "sceneCode": SCENE, "bizId": "e2e-" + uuid.uuid4().hex[:8],
        "receiveType": "MOBILE", "receiveValue": "13800001234",
        "variables": {"code": "123456", "expireMinutes": "5"},
    }
    st, r = api_call("POST", "/api/v1/messages", body)
    mid = (r.get("data") or {}).get("messageId") if isinstance(r.get("data"), dict) else None
    check("受理（HTTP 200/code 0）", st == 200 and ok(r), "messageId=%s" % mid)
    if not mid:
        print(json.dumps(r, ensure_ascii=False, indent=2))
        return 1

    print("\n── 跟踪到终态")
    final = None
    for _ in range(20):
        st, r = api_call("GET", "/api/v1/messages/%s" % mid, None)
        d = r.get("data") or {}
        if d.get("status") in ("SUCCESS", "FAILED_PERMANENT", "DEAD_LETTER", "CANCELLED"):
            final = d
            break
        time.sleep(1)
    check("消息到达终态", final is not None and final.get("status") == "SUCCESS",
          "status=%s channel=%s" % (final and final.get("status"), final and final.get("channelType")))
    check("接收人脱敏存储", final is not None and final.get("receiveMasked") not in (None, "", "13800001234"),
          str(final and final.get("receiveMasked")))

    print("\n── 幂等与拦截")
    # 去重命中不是报错：平台按「幂等成功」返回首次的 messageId 并置 duplicated=true，
    # 这样接入方重试网络超时不会拿到一个「业务失败」，也不会产生第二条消息。
    st, r = api_call("POST", "/api/v1/messages", body)
    d = r.get("data") or {}
    check("同 bizId 重复提交幂等命中", ok(r) and d.get("duplicated") is True
          and d.get("messageId") == mid,
          "duplicated=%s messageId=%s" % (d.get("duplicated"), d.get("messageId")))

    st, r = api_call("POST", "/api/v1/messages",
                     dict(body, bizId="e2e-bad-" + uuid.uuid4().hex[:6], receiveValue="12345"))
    check("非法手机号被拒", str(r.get("code")) == "400003", "code=%s" % r.get("code"))

    print("\n── 审计与清理")
    st, r = http("GET", "/admin/v1/audit-logs?page=1&size=5", None, token)
    check("审计日志可查询", ok(r) and (r.get("data") or {}).get("total", 0) > 0,
          "total=%s" % ((r.get("data") or {}).get("total")))

    # 清理顺序不能反：解绑 → 删实例 → 下线模板 → 删场景
    st, r = http("PUT", "/admin/v1/scenes/%s/channels" % SCENE,
                 {"channels": [], "confirm": True}, token)
    check("解绑场景全部渠道", ok(r), str(r.get("message")))
    st, r = http("DELETE", "/admin/v1/channel-instances/%s" % INSTANCE, None, token)
    check("删除渠道实例", ok(r), str(r.get("message")))
    # 模板下线后场景才允许删除（平台不允许删掉仍被启用的模板所属场景）
    # confirm 是 @RequestBody 的字段，不是 query 参数——放 query 上会被忽略并抛「需二次确认」
    st, r = http("GET", "/admin/v1/templates?sceneCode=%s&page=1&size=50" % SCENE, None, token)
    tpl_data = r.get("data") or {}
    rows = tpl_data.get("records") if isinstance(tpl_data, dict) else tpl_data
    for item in (rows or []):
        if str(item.get("status")) in ("ACTIVE", "GRAY"):
            http("POST", "/admin/v1/templates/%s/offline" % item["id"],
                 {"confirm": True, "changeSummary": "部署端到端验收后下线"}, token)
    st, r = http("DELETE", "/admin/v1/scenes/%s" % SCENE, None, token)
    check("清理临时场景", ok(r), str(r.get("message")))
    print("  已清理：渠道实例 %s、场景 %s" % (INSTANCE, SCENE))
    print("  注：模板无物理删除接口（版本化保留），该场景下的模板已置为 OFFLINE")

    print("\n合计 %d 项：通过 %d，失败 %d" % (len(PASS) + len(FAIL), len(PASS), len(FAIL)))
    return 0 if not FAIL else 1


if __name__ == "__main__":
    sys.exit(main())
