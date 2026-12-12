package com.enterprise.messagecenter.core.accept.handler;

import com.enterprise.messagecenter.core.accept.AcceptHandler;
import com.enterprise.messagecenter.core.model.AcceptContext;
import com.enterprise.messagecenter.core.template.VariableSpec;
import com.enterprise.messagecenter.core.template.VariableSpecParser;
import com.enterprise.messagecenter.core.template.VariableValidator;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 环节 9：变量契约校验与类型转换。
 * <p>用模板的 variablesJson 做校验，因此必须在模板加载之后。
 * <p>缺失必填、类型错误、超长都会拒绝；多余变量默认忽略（模板 strictVariables=1 时拒绝）。
 */
@Component
@Order(80)
public class VariableValidateHandler implements AcceptHandler {

    private final VariableValidator validator = new VariableValidator();

    @Override
    public void handle(AcceptContext context) {
        List<VariableSpec> specs = VariableSpecParser.parse(context.getTemplate().getVariablesJson());
        VariableValidator.ValidationResult result = validator.validate(
                specs,
                context.getCommand().getVariables(),
                context.getTemplate().isStrict());
        context.setConvertedVariables(result.converted());
    }
}
