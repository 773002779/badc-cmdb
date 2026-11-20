package com.acme.cmdb.core;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.core.app.UniqueKeyBuilder;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Unit tests of the identity format (API design 4.1). */
class UniqueKeyBuilderTest {

    private final UniqueKeyBuilder builder = new UniqueKeyBuilder();

    @Test
    void builds_a_lowercased_trimmed_cloud_key() {
        assertThat(builder.buildUniqueKey(" Huawei ", " ACC-1 ", " CN-North-4 ", " ECS ", " I-1 "))
                .isEqualTo("huawei:acc-1:cn-north-4:ecs:i-1");
    }

    @Test
    void rejects_blank_or_colon_containing_components() {
        assertThatThrownBy(() -> builder.buildUniqueKey("", "acc", "cn-north-4", "ecs", "i-1"))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");
        assertThatThrownBy(() -> builder.buildUniqueKey("huawei", "acc", "cn:north", "ecs", "i-1"))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");
        assertThatThrownBy(() -> builder.buildUniqueKey("huawei", "acc", "cn-north-4", "ecs", " "))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");
    }

    @Test
    void over_long_key_keeps_a_readable_prefix_and_a_sha256_suffix() {
        String resourceId = "x".repeat(600);

        String key = builder.buildUniqueKey("huawei", "account-1", "cn-north-4", "ecs", resourceId);

        assertThat(key).hasSize(UniqueKeyBuilder.MAX_LENGTH);
        assertThat(key).startsWith("huawei:account-1:cn-north-4:ecs:xxxx");
        assertThat(key).matches(".*:[0-9a-f]{32}$");
        assertThat(builder.buildUniqueKey("huawei", "account-1", "cn-north-4", "ecs", resourceId))
                .isEqualTo(key);
        assertThat(builder.buildUniqueKey("huawei", "account-1", "cn-north-4", "ecs",
                resourceId + "y")).isNotEqualTo(key);
    }

    @Test
    void normalize_trims_lowercases_and_shortens_supplied_keys() {
        assertThat(builder.normalize("  Huawei:1:CN-North-4:ECS:I-1  "))
                .isEqualTo("huawei:1:cn-north-4:ecs:i-1");

        String normalized = builder.normalize("A".repeat(600));
        assertThat(normalized).hasSize(UniqueKeyBuilder.MAX_LENGTH);
        assertThat(normalized).matches(".*:[0-9a-f]{32}$");

        assertThatThrownBy(() -> builder.normalize("  "))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");
    }

    @Test
    void manual_and_machine_keys_follow_the_documented_shapes() {
        assertThat(builder.manual(" Default ", " AAA-01 ")).isEqualTo("manual:default:aaa-01");
        assertThat(builder.machine(" 9F2C-AA ")).isEqualTo("machine:9f2c-aa");
    }

    @Test
    void identity_never_derives_from_an_ip_address() {
        // Two hosts share the same private IP (IP drift / NAT) but stay distinct
        // because the identity only uses provider/account/region/type/resourceId.
        String first = builder.buildUniqueKey("huawei", "1", "cn-north-4", "ecs", "i-1");
        String second = builder.buildUniqueKey("huawei", "1", "cn-north-4", "ecs", "i-2");

        assertThat(first).isNotEqualTo(second);
        assertThat(first).doesNotContain("10.20.30.40");
        assertThat(second).doesNotContain("10.20.30.40");
    }
}