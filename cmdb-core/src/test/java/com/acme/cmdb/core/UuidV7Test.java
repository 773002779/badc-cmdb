package com.acme.cmdb.core;

import com.acme.cmdb.core.domain.UuidV7;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UuidV7Test {

    @Test
    void generates_rfc_9562_time_ordered_ids() {
        UUID first = UuidV7.generate();
        UUID second = UuidV7.generate();

        assertThat(first.version()).isEqualTo(7);
        assertThat(first.variant()).isEqualTo(2);
        assertThat(second.version()).isEqualTo(7);

        long firstMillis = first.getMostSignificantBits() >>> 16;
        long secondMillis = second.getMostSignificantBits() >>> 16;
        assertThat(firstMillis).isPositive();
        assertThat(secondMillis).isGreaterThanOrEqualTo(firstMillis);
        assertThat(first).isNotEqualTo(second);
    }
}