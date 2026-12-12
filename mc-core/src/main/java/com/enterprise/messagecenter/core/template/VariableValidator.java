package com.enterprise.messagecenter.core.template;

import com.enterprise.messagecenter.common.BizException;
import com.enterprise.messagecenter.common.ErrorCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 变量契约校验与类型转换。
 *
 * <p>处理策略（与接口文档一致）：
 * <ul>
 *   <li>缺失必填 → 拒绝（400004）</li>
 *   <li>类型错误 / 超长 → 拒绝（400005）</li>
 *   <li>多余变量 → 默认忽略并记 warning；模板 strictVariables=1 时拒绝（400006）</li>
 * </ul>
 */
public class VariableValidator {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public ValidationResult validate(List<VariableSpec> specs, Map<String, Object> input, boolean strict) {
        Map<String, Object> source = input == null ? Map.of() : input;
        Map<String, Object> converted = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        List<String> extra = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (VariableSpec spec : specs) {
            Object raw = source.get(spec.getName());
            boolean blank = raw == null || (raw instanceof String s && s.isEmpty());

            if (blank) {
                if (spec.isRequired()) {
                    missing.add(spec.getName());
                    continue;
                }
                Object defaultValue = spec.getDefaultValue();
                converted.put(spec.getName(), defaultValue == null ? "" : convertValue(spec, defaultValue));
                continue;
            }
            Object value = convertValue(spec, raw);
            checkLength(spec, value);
            converted.put(spec.getName(), value);
        }

        for (String key : source.keySet()) {
            boolean defined = specs.stream().anyMatch(s -> s.getName().equals(key));
            if (!defined) {
                extra.add(key);
            }
        }

        if (!missing.isEmpty()) {
            throw new BizException(ErrorCode.VARIABLE_MISSING,
                    "模板必填变量缺失: " + String.join(", ", missing));
        }
        if (!extra.isEmpty()) {
            if (strict) {
                throw new BizException(ErrorCode.VARIABLE_EXTRA,
                        "存在未定义的模板变量: " + String.join(", ", extra));
            }
            warnings.add("忽略未定义的变量: " + String.join(", ", extra));
        }

        return new ValidationResult(converted, missing, extra, warnings);
    }

    private Object convertValue(VariableSpec spec, Object raw) {
        String type = spec.getType() == null ? "STRING" : spec.getType().toUpperCase();
        try {
            return switch (type) {
                case "STRING" -> String.valueOf(raw);
                case "INT" -> Integer.parseInt(String.valueOf(raw).trim());
                case "DECIMAL" -> new BigDecimal(String.valueOf(raw).trim());
                case "DATE" -> parseDate(String.valueOf(raw).trim());
                case "DATETIME" -> parseDateTime(String.valueOf(raw).trim());
                case "BOOL" -> parseBool(String.valueOf(raw).trim(), spec.getName());
                case "ENUM" -> parseEnum(String.valueOf(raw).trim(), spec);
                default -> String.valueOf(raw);
            };
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.VARIABLE_TYPE_ERROR,
                    "变量 [" + spec.getName() + "] 期望类型 " + type + "，实际值 [" + raw + "] 无法转换");
        }
    }

    private LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value, DATE_FMT);
        } catch (DateTimeParseException e) {
            return LocalDate.parse(value.replace('/', '-'));
        }
    }

    private LocalDateTime parseDateTime(String value) {
        String normalized = value.replace('/', '-');
        try {
            return LocalDateTime.parse(normalized, DATETIME_FMT);
        } catch (DateTimeParseException e) {
            try {
                return LocalDateTime.parse(normalized.replace(' ', 'T'));
            } catch (DateTimeParseException ex) {
                throw new BizException(ErrorCode.VARIABLE_TYPE_ERROR,
                        "时间格式非法: " + value + "，支持 yyyy-MM-dd HH:mm:ss 或 ISO-8601");
            }
        }
    }

    private Boolean parseBool(String value, String name) {
        if ("true".equalsIgnoreCase(value) || "1".equals(value)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(value) || "0".equals(value)) {
            return Boolean.FALSE;
        }
        throw new BizException(ErrorCode.VARIABLE_TYPE_ERROR,
                "变量 [" + name + "] 期望 BOOL，实际值 [" + value + "]");
    }

    private String parseEnum(String value, VariableSpec spec) {
        if (spec.getEnumValues() == null || !spec.getEnumValues().contains(value)) {
            throw new BizException(ErrorCode.VARIABLE_TYPE_ERROR,
                    "变量 [" + spec.getName() + "] 取值 [" + value + "] 不在允许范围 " + spec.getEnumValues());
        }
        return value;
    }

    private void checkLength(VariableSpec spec, Object value) {
        if (spec.getMaxLength() == null) {
            return;
        }
        int length = String.valueOf(value).length();
        if (length > spec.getMaxLength()) {
            throw new BizException(ErrorCode.VARIABLE_TYPE_ERROR,
                    "变量 [" + spec.getName() + "] 长度 " + length + " 超过上限 " + spec.getMaxLength());
        }
    }

    public record ValidationResult(Map<String, Object> converted,
                                   List<String> missing,
                                   List<String> extra,
                                   List<String> warnings) {
        public boolean hasWarning() {
            return warnings != null && !warnings.isEmpty();
        }
    }
}
