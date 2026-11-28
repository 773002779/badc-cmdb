package com.acme.cmdb.serviceview.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic service completeness score (0-100).
 *
 * <p>The score is the sum of nine checks: metadata (code/owner/SLA), business
 * placement (system/business line/application) and runtime evidence (running
 * resources, declared dependencies, no offline resource). Each failed check
 * contributes a gap with the weight it removed, so the UI can explain the
 * number instead of only showing it.</p>
 */
public final class CompletenessCalculator {

    public static final int WEIGHT_SERVICE_CODE = 10;
    public static final int WEIGHT_OWNER = 20;
    public static final int WEIGHT_SLA = 10;
    public static final int WEIGHT_SYSTEM = 20;
    public static final int WEIGHT_BUSINESS_LINE = 10;
    public static final int WEIGHT_RUNTIME = 15;
    public static final int WEIGHT_DEPENDENCY = 5;
    public static final int WEIGHT_APPLICATION = 5;
    public static final int WEIGHT_OFFLINE = 5;

    private CompletenessCalculator() {
    }

    /** Inputs gathered from the service CI, its ancestors and its relations. */
    public record Facts(
            String serviceCode,
            String owner,
            String slaLevel,
            boolean hasSystem,
            boolean hasBusinessLine,
            boolean hasApplication,
            int runtimeCount,
            int dependencyCount,
            boolean hasOfflineResource) {
    }

    public record Score(int value, List<CompletenessGap> gaps) {
        public Score {
            gaps = gaps == null ? List.of() : List.copyOf(gaps);
        }

        public boolean complete() {
            return gaps.isEmpty();
        }
    }

    public static Score evaluate(Facts facts) {
        List<CompletenessGap> gaps = new ArrayList<>();
        if (blank(facts.serviceCode())) {
            gaps.add(gap("service_code", "缺少服务编码", WEIGHT_SERVICE_CODE));
        }
        if (blank(facts.owner())) {
            gaps.add(gap("owner", "缺少负责人", WEIGHT_OWNER));
        }
        if (blank(facts.slaLevel())) {
            gaps.add(gap("sla_level", "缺少 SLA 等级", WEIGHT_SLA));
        }
        if (!facts.hasSystem()) {
            gaps.add(gap("system", "未归属系统", WEIGHT_SYSTEM));
        } else if (!facts.hasBusinessLine()) {
            gaps.add(gap("business_line", "所在系统未归属业务线", WEIGHT_BUSINESS_LINE));
        }
        if (!facts.hasApplication()) {
            gaps.add(gap("application", "未关联应用", WEIGHT_APPLICATION));
        }
        if (facts.runtimeCount() <= 0) {
            gaps.add(gap("runtime", "没有运行资源", WEIGHT_RUNTIME));
        }
        if (facts.dependencyCount() <= 0) {
            gaps.add(gap("dependency", "未声明依赖", WEIGHT_DEPENDENCY));
        }
        if (facts.hasOfflineResource()) {
            gaps.add(gap("offline_resource", "存在离线/异常资源", WEIGHT_OFFLINE));
        }
        int penalty = gaps.stream().mapToInt(CompletenessGap::weight).sum();
        return new Score(Math.max(0, 100 - penalty), gaps);
    }

    private static CompletenessGap gap(String code, String label, int weight) {
        return new CompletenessGap(code, label, weight);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
