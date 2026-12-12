package com.enterprise.messagecenter.core.template;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

/**
 * 模板变量契约的一项，对应 variablesJson 数组元素。
 *
 * <pre>
 * { "name":"ticketNo", "type":"STRING", "required":true, "order":1,
 *   "maxLength":32, "desc":"工单号", "sensitive":false, "defaultValue":null }
 * </pre>
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class VariableSpec {

    private String name;

    /** STRING / INT / DECIMAL / DATE / DATETIME / BOOL / ENUM */
    private String type = "STRING";

    private Boolean required = Boolean.FALSE;

    /** 位置参数顺序，同一模板内必须连续且唯一 */
    private Integer order;

    private Integer maxLength;

    private String desc;

    /** 命中则日志与预览中脱敏 */
    private Boolean sensitive = Boolean.FALSE;

    /** 非必填项的兜底值；必填项配置默认值无意义（校验时会拒绝） */
    private Object defaultValue;

    /** ENUM 类型的可选值 */
    private List<String> enumValues;

    public boolean isRequired() {
        return Boolean.TRUE.equals(required);
    }

    public boolean isSensitive() {
        return Boolean.TRUE.equals(sensitive);
    }

    public int orderOrZero() {
        return order == null ? 0 : order;
    }
}
