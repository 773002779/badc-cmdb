package com.acme.cmdb.quality.app;

import com.acme.cmdb.quality.domain.QualityReportView;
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
    private final QualitySamplingService samplingService;
    private final QualityReportService reportService;

    public QualityScheduler(QualityEngine engine, QualitySamplingService samplingService,
                            QualityReportService reportService) {
        this.engine = engine;
        this.samplingService = samplingService;
        this.reportService = reportService;
    }

    @Scheduled(cron = "${cmdb.quality.cron:0 15 3 * * *}")
    public void daily() {
        try {
            engine.run(QualityRunRequest.all("schedule"));
        } catch (RuntimeException e) {
            log.warn("Scheduled quality run failed: {}", e.getMessage());
        }
    }

    /** Monthly accuracy sample for the new period (FR-DQ-06). */
    @Scheduled(cron = "${cmdb.quality.sample-cron:0 30 4 1 * *}")
    public void monthlySamples() {
        try {
            SampleGenerateResult result = samplingService.generate(
                    new SampleGenerateRequest(null, null));
            log.info("Monthly accuracy sampling {}: {} new samples", result.period(),
                    result.generated());
        } catch (RuntimeException e) {
            log.warn("Scheduled accuracy sampling failed: {}", e.getMessage());
        }
    }

    /** Yesterday's daily report (FR-DQ-08). */
    @Scheduled(cron = "${cmdb.quality.report-daily-cron:0 0 6 * * *}")
    public void dailyReport() {
        try {
            QualityReportView report = reportService.generate(new ReportGenerateRequest("daily",
                    java.time.LocalDate.now().minusDays(1)));
            log.info("Daily quality report {} generated", report.periodStart());
        } catch (RuntimeException e) {
            log.warn("Scheduled daily report failed: {}", e.getMessage());
        }
    }

    /** Previous Monday–Sunday week report, generated every Monday. */
    @Scheduled(cron = "${cmdb.quality.report-weekly-cron:0 10 6 * * MON}")
    public void weeklyReport() {
        try {
            QualityReportView report = reportService.generate(new ReportGenerateRequest("weekly",
                    java.time.LocalDate.now().minusWeeks(1)));
            log.info("Weekly quality report {}..{} generated", report.periodStart(),
                    report.periodEnd());
        } catch (RuntimeException e) {
            log.warn("Scheduled weekly report failed: {}", e.getMessage());
        }
    }
}
