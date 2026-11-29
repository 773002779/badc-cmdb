package com.acme.cmdb.quality.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CiQualityService;
import com.acme.cmdb.core.app.CiQualityStats;
import com.acme.cmdb.quality.domain.QualityReportView;
import com.acme.cmdb.quality.domain.ReportSubscriptionView;
import com.acme.cmdb.quality.infra.GovernanceTaskMapper;
import com.acme.cmdb.quality.infra.QualityIssueMapper;
import com.acme.cmdb.quality.infra.QualityReportMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Daily/weekly quality reports (FR-DQ-08).
 *
 * <p>The payload is frozen in {@code quality_report} at generation time, so a
 * historical report never changes when current data does. Reports can be
 * exported as CSV. Subscriptions are delivered by e-mail when a mail transport
 * is configured ({@code spring.mail.host}); otherwise the delivery is recorded
 * as {@code skipped} instead of silently disappearing.</p>
 */
@Service
public class QualityReportService {

    private static final Logger log = LoggerFactory.getLogger(QualityReportService.class);
    private static final Set<String> PERIOD_TYPES = Set.of("daily", "weekly");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;

    private final QualityReportMapper reportMapper;
    private final QualityIssueMapper issueMapper;
    private final GovernanceTaskMapper taskMapper;
    private final CiQualityService ciQualityService;
    private final QualitySamplingService samplingService;
    private final ObjectProvider<JavaMailSender> mailSender;

    public QualityReportService(QualityReportMapper reportMapper, QualityIssueMapper issueMapper,
                                GovernanceTaskMapper taskMapper, CiQualityService ciQualityService,
                                QualitySamplingService samplingService,
                                ObjectProvider<JavaMailSender> mailSender) {
        this.reportMapper = reportMapper;
        this.issueMapper = issueMapper;
        this.taskMapper = taskMapper;
        this.ciQualityService = ciQualityService;
        this.samplingService = samplingService;
        this.mailSender = mailSender;
    }

    // ------------------------------------------------------------------
    // Generation
    // ------------------------------------------------------------------

    @Transactional
    public QualityReportView generate(ReportGenerateRequest request) {
        String periodType = periodType(request == null ? null : request.periodType());
        LocalDate anchor = request == null || request.date() == null
                ? LocalDate.now() : request.date();
        LocalDate start = "daily".equals(periodType) ? anchor
                : anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate end = "daily".equals(periodType) ? anchor : start.plusDays(6);

        Map<String, Object> payload = payload(periodType, start, end);
        long id = reportMapper.upsert(periodType, start, end, payload);
        QualityReportView report = reportMapper.findById(id).orElseThrow();
        deliver(report);
        return report;
    }

    public List<QualityReportView> reports(String periodType, int limit) {
        return reportMapper.list(periodType, limit);
    }

    public QualityReportView report(long id) {
        return reportMapper.findById(id).orElseThrow(() -> new CmdbException(
                ErrorCode.NOT_FOUND, "Quality report not found: " + id));
    }

    // ------------------------------------------------------------------
    // Subscriptions
    // ------------------------------------------------------------------

    public List<ReportSubscriptionView> subscriptions() {
        return reportMapper.subscriptions();
    }

    public ReportSubscriptionView createSubscription(SubscriptionCommand command,
                                                     String operator) {
        if (command == null || command.name() == null || command.name().isBlank()) {
            throw invalid("name is required");
        }
        String periodType = periodType(command.periodType());
        String recipients = normalizeRecipients(command.recipients());
        long id = reportMapper.insertSubscription(command.name().trim(), periodType, recipients,
                operator);
        return reportMapper.subscriptions().stream()
                .filter(subscription -> subscription.id() == id)
                .findFirst().orElseThrow();
    }

    public void deleteSubscription(long id) {
        if (reportMapper.deleteSubscription(id) == 0) {
            throw new CmdbException(ErrorCode.NOT_FOUND,
                    "Report subscription not found: " + id);
        }
    }

    // ------------------------------------------------------------------
    // Export
    // ------------------------------------------------------------------

    public String exportCsv(long id) {
        QualityReportView report = report(id);
        StringBuilder csv = new StringBuilder("section,metric,value\n");
        csv.append("report,period_type,").append(csv(report.periodType())).append('\n');
        csv.append("report,period_start,").append(report.periodStart()).append('\n');
        csv.append("report,period_end,").append(report.periodEnd()).append('\n');
        report.payload().forEach((key, value) -> appendCsv(csv, "summary." + key, value));
        return csv.toString();
    }

    @SuppressWarnings("unchecked")
    private static void appendCsv(StringBuilder csv, String section, Object value) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, nested) -> appendCsv(csv, section + "." + key, nested));
        } else if (value instanceof List<?> list) {
            csv.append(section).append(",items,")
                    .append(csv(String.valueOf(list))).append('\n');
        } else {
            csv.append(section).append(",value,").append(csv(String.valueOf(value))).append('\n');
        }
    }

    private static String csv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        return value.contains(",") || value.contains("\"") || value.contains("\n")
                ? '"' + escaped + '"' : escaped;
    }

    // ------------------------------------------------------------------
    // Payload / delivery
    // ------------------------------------------------------------------

    private Map<String, Object> payload(String periodType, LocalDate start, LocalDate end) {
        CiQualityStats stats = ciQualityService.stats();
        int open = issueMapper.countsBy("level").values().stream()
                .mapToInt(Integer::intValue).sum();
        QualityIssueMapper.Closure closure = issueMapper.closure(30);
        double closureRate = closure.total() == 0 ? 0d
                : Math.round(closure.resolved() * 1000d / closure.total()) / 10d;
        AccuracyReport accuracy = samplingService.accuracy(YearMonth.from(end).toString());
        GovernanceTaskMapper.Counters governance = taskMapper.counters();
        int governanceDenominator = governance.closed() + governance.open();
        double governanceClosedRate = governanceDenominator == 0 ? 0d
                : Math.round(governance.closed() * 1000d / governanceDenominator) / 10d;

        Map<String, Object> accuracyPayload = new LinkedHashMap<>();
        accuracyPayload.put("samples", accuracy.samples());
        accuracyPayload.put("checked", accuracy.checked());
        accuracyPayload.put("correct", accuracy.correct());
        accuracyPayload.put("rate", accuracy.rate());
        accuracyPayload.put("completion", accuracy.completion());

        Map<String, Object> governancePayload = new LinkedHashMap<>();
        governancePayload.put("open", governance.open());
        governancePayload.put("overdue", governance.overdue());
        governancePayload.put("closed", governance.closed());
        governancePayload.put("closed_rate", governanceClosedRate);

        List<Map<String, Object>> topRules = new ArrayList<>();
        for (QualityIssueMapper.RuleCount rule : issueMapper.topRules(5)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", rule.code());
            row.put("name", rule.name());
            row.put("dimension", rule.dimension());
            row.put("level", rule.level());
            row.put("open", rule.open());
            topRules.add(row);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("period_type", periodType);
        payload.put("period_start", start.toString());
        payload.put("period_end", end.toString());
        payload.put("generated_at", Instant.now().toString());
        payload.put("average_score", (int) Math.round(stats.averageScore()));
        payload.put("total_cis", stats.total());
        payload.put("scored_cis", stats.scored());
        payload.put("coverage", stats.total() == 0 ? 0d
                : Math.round(stats.scored() * 1000d / stats.total()) / 10d);
        payload.put("timeliness", stats.total() == 0 ? 0d
                : Math.round(stats.freshWithin7Days() * 1000d / stats.total()) / 10d);
        payload.put("open_issues", open);
        payload.put("opened_in_period", issueMapper.countOpened(start, end));
        payload.put("resolved_in_period", issueMapper.countResolved(start, end));
        payload.put("open_by_level", new LinkedHashMap<>(issueMapper.countsBy("level")));
        payload.put("open_by_dimension", new LinkedHashMap<>(issueMapper.countsBy("dimension")));
        payload.put("closure_rate_30d", closureRate);
        payload.put("accuracy", accuracyPayload);
        payload.put("governance", governancePayload);
        payload.put("top_rules", topRules);
        return payload;
    }

    private void deliver(QualityReportView report) {
        List<ReportSubscriptionView> subscriptions =
                reportMapper.subscriptionsFor(report.periodType());
        if (subscriptions.isEmpty()) {
            return;
        }
        JavaMailSender sender = mailSender.getIfAvailable();
        for (ReportSubscriptionView subscription : subscriptions) {
            for (String target : subscription.recipients().split(",")) {
                String address = target.trim();
                if (address.isEmpty()) {
                    continue;
                }
                if (sender == null) {
                    reportMapper.recordDelivery(report.id(), subscription.id(), address,
                            "skipped", "mail transport not configured (spring.mail.host)");
                    continue;
                }
                try {
                    SimpleMailMessage message = new SimpleMailMessage();
                    message.setTo(address);
                    message.setSubject("[CMDB] 质量" + ("weekly".equals(report.periodType())
                            ? "周报 " : "日报 ") + report.periodStart());
                    message.setText(summary(report));
                    sender.send(message);
                    reportMapper.recordDelivery(report.id(), subscription.id(), address,
                            "sent", null);
                } catch (RuntimeException e) {
                    log.warn("Report delivery to {} failed: {}", address, e.getMessage());
                    reportMapper.recordDelivery(report.id(), subscription.id(), address,
                            "failed", e.getMessage());
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static String summary(QualityReportView report) {
        Map<String, Object> payload = report.payload();
        Map<String, Object> accuracy = (Map<String, Object>) payload.getOrDefault("accuracy",
                Map.of());
        Map<String, Object> governance = (Map<String, Object>) payload.getOrDefault("governance",
                Map.of());
        return "期间：" + report.periodStart() + " ~ " + report.periodEnd()
                + "\n平均质量分：" + payload.get("average_score")
                + "\n未关闭问题：" + payload.get("open_issues")
                + "\n期间新增：" + payload.get("opened_in_period")
                + "，期间解决：" + payload.get("resolved_in_period")
                + "\n覆盖率：" + payload.get("coverage") + "%"
                + "，时效性：" + payload.get("timeliness") + "%"
                + "\n准确率：" + accuracy.get("rate") + "%"
                + "\n治理任务：" + governance.get("open") + " 个未关闭"
                + "\n\n数据来源：CMDB 质量引擎（口径固化，不可手工修改）";
    }

    private static String normalizeRecipients(String recipients) {
        if (recipients == null || recipients.isBlank()) {
            throw invalid("recipients is required");
        }
        List<String> valid = new ArrayList<>();
        for (String candidate : recipients.split(",")) {
            String address = candidate.trim();
            if (address.isEmpty()) {
                continue;
            }
            if (!EMAIL.matcher(address).matches()) {
                throw invalid("invalid e-mail address: " + address);
            }
            valid.add(address);
        }
        if (valid.isEmpty()) {
            throw invalid("at least one recipient is required");
        }
        return String.join(",", valid);
    }

    private static String periodType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "daily";
        }
        String value = raw.trim().toLowerCase();
        if (!PERIOD_TYPES.contains(value)) {
            throw invalid("period_type must be one of " + PERIOD_TYPES);
        }
        return value;
    }

    private static CmdbException invalid(String message) {
        return new CmdbException(ErrorCode.INVALID_REQUEST, message);
    }
}