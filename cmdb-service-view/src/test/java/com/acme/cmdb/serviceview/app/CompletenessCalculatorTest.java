package com.acme.cmdb.serviceview.app;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CompletenessCalculatorTest {

    @Test
    void a_fully_described_service_scores_one_hundred() {
        CompletenessCalculator.Score score = CompletenessCalculator.evaluate(
                facts("order-service", "李四", "99.95", true, true, true, 2, 3, false));

        assertThat(score.value()).isEqualTo(100);
        assertThat(score.gaps()).isEmpty();
        assertThat(score.complete()).isTrue();
    }

    @Test
    void missing_owner_and_system_are_the_heaviest_gaps() {
        CompletenessCalculator.Score score = CompletenessCalculator.evaluate(
                facts("order-service", null, "99.95", false, false, true, 2, 1, false));

        assertThat(score.value()).isEqualTo(100 - 20 - 20);
        assertThat(score.gaps()).extracting(CompletenessGap::code)
                .containsExactly("owner", "system");
    }

    @Test
    void a_system_without_a_business_line_is_flagged_separately() {
        CompletenessCalculator.Score score = CompletenessCalculator.evaluate(
                facts("order-service", "李四", "99.95", true, false, true, 1, 1, false));

        assertThat(score.gaps()).extracting(CompletenessGap::code)
                .containsExactly("business_line");
        assertThat(score.value()).isEqualTo(90);
    }

    @Test
    void no_runtime_or_dependencies_reduces_the_score() {
        CompletenessCalculator.Score score = CompletenessCalculator.evaluate(
                facts("order-service", "李四", "99.95", true, true, true, 0, 0, false));

        assertThat(score.gaps()).extracting(CompletenessGap::code)
                .containsExactly("runtime", "dependency");
        assertThat(score.value()).isEqualTo(80);
    }

    @Test
    void offline_resources_are_a_gap_even_when_everything_else_is_present() {
        CompletenessCalculator.Score score = CompletenessCalculator.evaluate(
                facts("order-service", "李四", "99.95", true, true, true, 1, 1, true));

        assertThat(score.gaps()).extracting(CompletenessGap::code)
                .containsExactly("offline_resource");
        assertThat(score.value()).isEqualTo(95);
    }

    @Test
    void an_empty_service_scores_only_the_residual_value() {
        CompletenessCalculator.Score score = CompletenessCalculator.evaluate(
                facts(null, null, null, false, false, false, 0, 0, true));

        // 100 - code 10 - owner 20 - sla 10 - system 20 - app 5 - runtime 15
        //     - dependency 5 - offline 5 = 10
        assertThat(score.value()).isEqualTo(10);
        assertThat(score.gaps()).hasSize(8);
    }

    private static CompletenessCalculator.Facts facts(String code, String owner, String sla,
                                                      boolean system, boolean line, boolean app,
                                                      int runtime, int dependencies,
                                                      boolean offline) {
        return new CompletenessCalculator.Facts(code, owner, sla, system, line, app, runtime,
                dependencies, offline);
    }
}
