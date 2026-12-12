package com.enterprise.messagecenter.core.accept;

import com.enterprise.messagecenter.core.model.AcceptContext;

/**
 * 受理责任链的一环。
 * <p>顺序由 {@code @Order} 决定，任一环节抛异常即短路返回。
 */
public interface AcceptHandler {

    void handle(AcceptContext context);
}
