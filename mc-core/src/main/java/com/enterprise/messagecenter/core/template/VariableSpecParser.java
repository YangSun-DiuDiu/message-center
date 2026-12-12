package com.enterprise.messagecenter.core.template;

import com.enterprise.messagecenter.common.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;

import java.util.ArrayList;
import java.util.List;

/**
 * 模板变量契约解析与一致性校验。
 */
public final class VariableSpecParser {

    private VariableSpecParser() {
    }

    public static List<VariableSpec> parse(String variablesJson) {
        if (variablesJson == null || variablesJson.isBlank()) {
            return new ArrayList<>();
        }
        List<VariableSpec> specs = JsonUtils.parse(variablesJson, new TypeReference<List<VariableSpec>>() {
        });
        if (specs == null) {
            return new ArrayList<>();
        }
        specs.sort((a, b) -> Integer.compare(a.orderOrZero(), b.orderOrZero()));
        return specs;
    }

    /**
     * 保存模板前的静态校验：
     * <ol>
     *   <li>变量名唯一</li>
     *   <li>order 连续且唯一（位置参数依赖此）</li>
     *   <li>必填项不得配置默认值</li>
     *   <li>ENUM 必须给出可选值</li>
     * </ol>
     *
     * @return 错误信息列表，空表示通过
     */
    public static List<String> validateSpecs(List<VariableSpec> specs) {
        List<String> errors = new ArrayList<>();
        if (specs == null || specs.isEmpty()) {
            return errors;
        }
        List<String> names = new ArrayList<>();
        List<Integer> orders = new ArrayList<>();
        for (VariableSpec spec : specs) {
            if (spec.getName() == null || spec.getName().isBlank()) {
                errors.add("变量名不能为空");
                continue;
            }
            if (!spec.getName().matches("^[A-Za-z_][A-Za-z0-9_]*$")) {
                errors.add("变量名 [" + spec.getName() + "] 非法，只允许字母数字下划线且不以数字开头");
            }
            if (names.contains(spec.getName())) {
                errors.add("变量名重复: " + spec.getName());
            }
            names.add(spec.getName());

            if (spec.getOrder() == null) {
                errors.add("变量 [" + spec.getName() + "] 缺少 order");
            } else if (orders.contains(spec.getOrder())) {
                errors.add("order 重复: " + spec.getOrder());
            } else {
                orders.add(spec.getOrder());
            }

            if (spec.isRequired() && spec.getDefaultValue() != null) {
                errors.add("必填变量 [" + spec.getName() + "] 不允许配置默认值（否则必填形同虚设）");
            }
            if ("ENUM".equalsIgnoreCase(spec.getType())
                    && (spec.getEnumValues() == null || spec.getEnumValues().isEmpty())) {
                errors.add("ENUM 变量 [" + spec.getName() + "] 必须配置可选值");
            }
        }
        if (!orders.isEmpty()) {
            List<Integer> sorted = orders.stream().sorted().toList();
            for (int i = 0; i < sorted.size(); i++) {
                if (sorted.get(i) != i + 1) {
                    errors.add("order 必须从 1 开始连续递增，当前为 " + sorted);
                    break;
                }
            }
        }
        return errors;
    }
}
