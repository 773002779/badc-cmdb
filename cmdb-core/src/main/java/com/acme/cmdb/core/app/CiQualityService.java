package com.acme.cmdb.core.app;

import com.acme.cmdb.core.infra.CiMapper;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Derived quality score write port.
 *
 * <p>The quality module owns rule evaluation but must not update {@code ci}
 * directly. This service is the narrow, explicit exception to the single-write
 * path: it only sets {@code quality_score} and never touches version, history,
 * outbox or audit, because the score is derived metadata.</p>
 */
@Service
public class CiQualityService {

    private final CiMapper ciMapper;

    public CiQualityService(CiMapper ciMapper) {
        this.ciMapper = ciMapper;
    }

    public void recordScore(UUID ciId, int score) {
        ciMapper.updateQualityScore(ciId, Math.max(0, Math.min(100, score)));
    }

    public CiQualityStats stats() {
        return ciMapper.qualityStats();
    }
}
