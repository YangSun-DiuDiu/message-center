package com.enterprise.messagecenter.core.template;

import com.enterprise.messagecenter.common.SensitiveMasker;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模板渲染引擎。
 *
 * <p><b>刻意不使用 FreeMarker / SpEL / Thymeleaf</b>：模板内容由管理台配置，
 * 引入表达式引擎等于给配置管理员开放了一个可执行入口（RCE、任意 Bean 调用、信息泄露）。
 * 这里只做白名单占位符替换 + 有限的格式化函数，能力足够且攻击面为零。
 *
 * <p>语法：
 * <pre>
 * ${name}            直接输出
 * ${name:date}       yyyy-MM-dd
 * ${name:datetime}   yyyy-MM-dd HH:mm:ss
 * ${name:number}     千分位，最多两位小数
 * ${name:percent}    值 + "%"
 * ${name:mask}       脱敏（手机号/邮箱）
 * ${name:upper}      转大写
 * ${name:lower}      转小写
 * </pre>
 */
@Component
public class RenderEngine {

    private static final Pattern PLACEHOLDER =
            Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)(?::([a-zA-Z]+))?}");

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> ALLOWED_FORMATS =
            Set.of("date", "datetime", "number", "percent", "mask", "upper", "lower");

    public String render(String template, Map<String, Object> variables) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            String format = matcher.group(2);
            String replacement = format(variables == null ? null : variables.get(name), format);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /** 提取模板中出现的占位符名，用于保存前的一致性校验 */
    public Set<String> extractPlaceholders(String template) {
        Set<String> names = new LinkedHashSet<>();
        if (template == null) {
            return names;
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /** 提取模板中使用的格式化函数名，用于校验是否在白名单内 */
    public Set<String> extractFormats(String template) {
        Set<String> formats = new LinkedHashSet<>();
        if (template == null) {
            return formats;
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            if (matcher.group(2) != null) {
                formats.add(matcher.group(2));
            }
        }
        return formats;
    }

    public boolean isFormatAllowed(String format) {
        return ALLOWED_FORMATS.contains(format);
    }

    private String format(Object value, String format) {
        if (format != null && !ALLOWED_FORMATS.contains(format)) {
            // 未知格式按原样输出，不抛异常——保存阶段已校验，运行期以"能发出去"优先
            return toDisplay(value);
        }
        if (value == null) {
            return "";
        }
        if (format == null) {
            return toDisplay(value);
        }
        return switch (format) {
            case "date" -> value instanceof LocalDate d
                    ? d.format(DATE_FMT)
                    : value instanceof LocalDateTime dt ? dt.toLocalDate().format(DATE_FMT) : String.valueOf(value);
            case "datetime" -> value instanceof LocalDateTime dt
                    ? dt.format(DATETIME_FMT)
                    : String.valueOf(value);
            case "number" -> new DecimalFormat("#,##0.##").format(toDecimal(value));
            case "percent" -> toDecimal(value).setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
            case "mask" -> SensitiveMasker.maskAll(String.valueOf(value));
            case "upper" -> String.valueOf(value).toUpperCase();
            case "lower" -> String.valueOf(value).toLowerCase();
            default -> toDisplay(value);
        };
    }

    private String toDisplay(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof LocalDate d) {
            return d.format(DATE_FMT);
        }
        if (value instanceof LocalDateTime dt) {
            return dt.format(DATETIME_FMT);
        }
        if (value instanceof BigDecimal bd) {
            return bd.toPlainString();
        }
        return String.valueOf(value);
    }

    private BigDecimal toDecimal(Object value) {
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }
}
