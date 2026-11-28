package com.acme.cmdb.quality.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily full quality run. Multi-replica deployments may duplicate the pass;
 * issues are upserted by (rule, CI) and scores are idempotent, so the worst case
 * is duplicated work rather than wrong data.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "cmdb.quality.enabled", havingValue = "true",
        matchIfMissing = true)
public class QualityScheduler {

    private static final Logger log = LoggerFactory.getLogger(QualityScheduler.class);

    private final QualityEngine engine;

    public QualityScheduler(QualityEngine engine) {
        this.engine = engine;
    }

    @Scheduled(cron = "${cmdb.quality.cron:0 15 3 * * *}")
    public void daily() {
        try {
            engine.run(QualityRunRequest.all("schedule"));
        } catch (RuntimeException e) {
            log.warn("Scheduled quality run failed: {}", e.getMessage());
        }
    }
}
