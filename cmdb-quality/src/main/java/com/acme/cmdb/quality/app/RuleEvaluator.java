package com.acme.cmdb.quality.app;

import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.domain.Relation;
import com.acme.cmdb.quality.domain.QualityRule;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Evaluates one typed rule against one CI.
 *
 * <p>Rule types are fixed and parameterised by JSON ({@code params}); no
 * free-form SQL/SpEL is executed, so a rule row cannot run arbitrary code.
 * Every violation inherits the rule's dimension and level; the engine turns one
 * violation list into at most one issue per (rule, CI).</p>
 */
@Component
public class RuleEvaluator {

    public record Violation(String message, Map<String, Object> detail) {
        public Violation {
            detail = detail == null ? Map.of() : Map.copyOf(detail);
        }
    }

    public List<Violation> evaluate(QualityRule rule, CiSummary ci, RuleContext ctx) {
        if (rule == null || !rule.enabled() || !rule.appliesTo(ci.typeCode())) {
            return List.of();
        }
        return switch (rule.ruleType() == null ? "" : rule.ruleType()) {
            case "required" -> required(rule, ci);
            case "enum" -> enumRule(rule, ci);
            case "regex" -> regex(rule, ci);
            case "duplicate" -> duplicate(rule, ci, ctx);
            case "staleness" -> staleness(rule, ci);
            case "relation" -> relation(rule, ci, ctx);
            case "forbidden_relation" -> forbiddenRelation(rule, ci, ctx);
            case "conflict" -> conflict(ci, ctx);
            default -> List.of();
        };
    }

    // ------------------------------------------------------------------

    private List<Violation> required(QualityRule rule, CiSummary ci) {
        String attr = string(rule.params(), "attr");
        if (attr == null) {
            return List.of();
        }
        Object value = ci.attrs().get(attr);
        if (value != null && !value.toString().isBlank()) {
            return List.of();
        }
        return List.of(new Violation("缺少必填属性 " + attr, detail(attr, null)));
    }

    private List<Violation> enumRule(QualityRule rule, CiSummary ci) {
        String attr = string(rule.params(), "attr");
        List<String> allowed = strings(rule.params(), "allowed");
        if (attr == null || allowed.isEmpty()) {
            return List.of();
        }
        Object value = ci.attrs().get(attr);
        if (value == null || value.toString().isBlank() || allowed.contains(value.toString())) {
            return List.of();
        }
        return List.of(new Violation("属性 " + attr + " 的值不在允许范围",
                detail(attr, value)));
    }

    private List<Violation> regex(QualityRule rule, CiSummary ci) {
        String attr = string(rule.params(), "attr");
        String pattern = string(rule.params(), "pattern");
        if (attr == null || pattern == null) {
            return List.of();
        }
        Object value = ci.attrs().get(attr);
        if (value == null || value.toString().isBlank()) {
            return List.of();
        }
        try {
            if (Pattern.compile(pattern).matcher(value.toString()).matches()) {
                return List.of();
            }
        } catch (RuntimeException e) {
            // A broken pattern must not fail the whole run; treat it as no match.
        }
        return List.of(new Violation("属性 " + attr + " 不符合格式", detail(attr, value)));
    }

    private List<Violation> duplicate(QualityRule rule, CiSummary ci, RuleContext ctx) {
        if (!ctx.duplicate(rule, ci)) {
            return List.of();
        }
        String attr = string(rule.params(), "attr");
        return List.of(new Violation("属性 " + attr + " 与其他 CI 重复",
                detail(attr, ci.attrs().get(attr))));
    }

    private List<Violation> staleness(QualityRule rule, CiSummary ci) {
        int days = integer(rule.params(), "days", 7);
        Instant updatedAt = ci.updatedAt();
        if (updatedAt == null || updatedAt.isAfter(Instant.now().minus(days, ChronoUnit.DAYS))) {
            return List.of();
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("updated_at", updatedAt.toString());
        detail.put("days", days);
        return List.of(new Violation("超过 " + days + " 天未更新", detail));
    }

    private List<Violation> relation(QualityRule rule, CiSummary ci, RuleContext ctx) {
        String relation = string(rule.params(), "relation");
        String dstType = string(rule.params(), "dst_type");
        int min = integer(rule.params(), "min", 1);
        if (relation == null) {
            return List.of();
        }
        long count = ctx.outgoing(ci.id()).stream()
                .filter(item -> relation.equals(ctx.relationType(item)))
                .filter(item -> dstType == null || dstType.equals(ctx.ciType(item.dstId())))
                .count();
        if (count >= min) {
            return List.of();
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("relation", relation);
        detail.put("expected_min", min);
        detail.put("actual", count);
        return List.of(new Violation("缺少关系 " + relation + "（期望至少 " + min + " 条）", detail));
    }

    private List<Violation> forbiddenRelation(QualityRule rule, CiSummary ci, RuleContext ctx) {
        String relation = string(rule.params(), "relation");
        String dstType = string(rule.params(), "dst_type");
        if (relation == null || dstType == null) {
            return List.of();
        }
        List<Relation> forbidden = ctx.outgoing(ci.id()).stream()
                .filter(item -> relation.equals(ctx.relationType(item)))
                .filter(item -> dstType.equals(ctx.ciType(item.dstId())))
                .toList();
        if (forbidden.isEmpty()) {
            return List.of();
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("relation", relation);
        detail.put("dst_type", dstType);
        detail.put("count", forbidden.size());
        return List.of(new Violation("存在非法关系 " + relation + " -> " + dstType, detail));
    }

    private List<Violation> conflict(CiSummary ci, RuleContext ctx) {
        int open = ctx.openConflicts(ci.id());
        if (open <= 0) {
            return List.of();
        }
        return List.of(new Violation("存在 " + open + " 条未处理的来源冲突",
                Map.of("open_conflicts", open)));
    }

    // ------------------------------------------------------------------

    private static Map<String, Object> detail(String attr, Object value) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("attr", attr);
        if (value != null) {
            detail.put("value", value);
        }
        return detail;
    }

    private static String string(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    private static int integer(Map<String, Object> params, String key, int fallback) {
        Object value = params.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(value.toString());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static List<String> strings(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (Object item : list) {
            if (Objects.nonNull(item)) {
                values.add(item.toString());
            }
        }
        return values;
    }
}
