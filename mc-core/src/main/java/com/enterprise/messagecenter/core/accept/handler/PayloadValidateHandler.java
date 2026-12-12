package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;
import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.model.MessageCommand;
import com.enterprise.messagecenter.domain.enums.ReceiveType;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 环节 1：报文与接收人格式校验。
 * <p>最便宜的校验放在最前面，先挡掉无效流量，不让它消耗后续的黑名单查询、幂等占位、限流配额。
 */
@Component
@Order(10)
public class PayloadValidateHandler implements AcceptHandler {

    private static final int MAX_RECEIVE_VALUE = 256;
    private static final int MAX_BIZ_ID = 128;
    private static final int MAX_TENANT_ID = 64;
    private static final int MAX_CALLBACK_URL = 512;

    @Override
    public void handle(AcceptContext context) {
        MessageCommand cmd = context.getCommand();

        if (isBlank(cmd.getAppKey())) {
            throw new BizException(ErrorCode.PARAM_MISSING, "appKey 不能为空");
        }
        if (isBlank(cmd.getSceneCode())) {
            throw new BizException(ErrorCode.PARAM_MISSING, "sceneCode 不能为空");
        }
        if (!cmd.getSceneCode().matches("^[A-Z][A-Z0-9_]{2,63}$")) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "sceneCode 格式非法，需匹配 ^[A-Z][A-Z0-9_]{2,63}$");
        }
        if (isBlank(cmd.getBizId())) {
            throw new BizException(ErrorCode.PARAM_MISSING,
                    "bizId 不能为空（用于业务幂等，缺失将导致重复发送）");
        }
        if (cmd.getBizId().length() > MAX_BIZ_ID) {
            throw new BizException(ErrorCode.PARAM_INVALID, "bizId 长度不能超过 " + MAX_BIZ_ID);
        }
        if (cmd.getTenantId() != null && cmd.getTenantId().length() > MAX_TENANT_ID) {
            throw new BizException(ErrorCode.PARAM_INVALID, "tenantId 长度不能超过 " + MAX_TENANT_ID);
        }

        ReceiveType receiveType = cmd.getReceiveType();
        if (receiveType == null) {
            throw new BizException(ErrorCode.PARAM_MISSING,
                    "receiveType 不能为空，取值 MOBILE/OPENID/EMAIL/USER_ID");
        }
        String receiveValue = cmd.getReceiveValue();
        if (isBlank(receiveValue)) {
            throw new BizException(ErrorCode.PARAM_MISSING, "receiveValue 不能为空");
        }
        if (receiveValue.length() > MAX_RECEIVE_VALUE) {
            throw new BizException(ErrorCode.PARAM_INVALID, "receiveValue 长度不能超过 " + MAX_RECEIVE_VALUE);
        }
        if (!receiveType.isValidValue(receiveValue)) {
            throw new BizException(ErrorCode.RECEIVER_INVALID,
                    "receiveValue 与 receiveType=" + receiveType + " 不匹配，请检查格式");
        }

        String callbackUrl = cmd.getCallbackUrl();
        if (callbackUrl != null && !callbackUrl.isBlank()) {
            if (callbackUrl.length() > MAX_CALLBACK_URL) {
                throw new BizException(ErrorCode.PARAM_INVALID, "callbackUrl 长度不能超过 " + MAX_CALLBACK_URL);
            }
            if (!callbackUrl.startsWith("http://") && !callbackUrl.startsWith("https://")) {
                throw new BizException(ErrorCode.PARAM_INVALID, "callbackUrl 必须是 http(s) 地址");
            }
        }

        Map<String, Object> variables = cmd.getVariables();
        if (variables != null) {
            for (Map.Entry<String, Object> entry : variables.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Map || value instanceof Iterable) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "变量 [" + entry.getKey() + "] 不支持嵌套结构，只允许字符串/数字/布尔");
                }
            }
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
