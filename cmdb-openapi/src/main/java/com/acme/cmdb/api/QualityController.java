package com.acme.cmdb.api;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.quality.app.AccuracyReport;
import com.acme.cmdb.quality.app.IssueFilter;
import com.acme.cmdb.quality.app.IssuePage;
import com.acme.cmdb.quality.app.QualityDashboard;
import com.acme.cmdb.quality.app.QualityRunRequest;
import com.acme.cmdb.quality.app.QualityRunResult;
import com.acme.cmdb.quality.app.QualityReportService;
import com.acme.cmdb.quality.app.QualitySamplingService;
import com.acme.cmdb.quality.app.QualityService;
import com.acme.cmdb.quality.app.ReportGenerateRequest;
import com.acme.cmdb.quality.app.RuleCommand;
import com.acme.cmdb.quality.app.SampleFilter;
import com.acme.cmdb.quality.app.SampleGenerateRequest;
import com.acme.cmdb.quality.app.SampleGenerateResult;
import com.acme.cmdb.quality.app.SamplePage;
import com.acme.cmdb.quality.app.SampleVerifyCommand;
import com.acme.cmdb.quality.app.SubscriptionCommand;
import com.acme.cmdb.quality.domain.QualityReportView;
import com.acme.cmdb.quality.domain.QualityRule;
import com.acme.cmdb.quality.domain.QualitySampleView;
import com.acme.cmdb.quality.domain.ReportSubscriptionView;
import com.acme.cmdb.quality.infra.QualityRunMapper;
import com.acme.cmdb.quality.infra.QualitySnapshotMapper;
import com.acme.cmdb.security.RequiresPermission;
import com.acme.cmdb.security.UserContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Quality rules, issues, scores and the board (M2-2). */
@RestController
@RequestMapping("/api/v1/quality")
@RequiresPermission("quality:read")
public class QualityController {

    private final QualityService qualityService;
    private final QualitySamplingService samplingService;
    private final QualityReportService reportService;

    public QualityController(QualityService qualityService,
                             QualitySamplingService samplingService,
                             QualityReportService reportService) {
        this.qualityService = qualityService;
        this.samplingService = samplingService;
        this.reportService = reportService;
    }

    @GetMapping("/rules")
    public List<QualityRule> rules() {
        return qualityService.rules();
    }

    @PostMapping("/rules")
    @RequiresPermission("quality:write")
    @ResponseStatus(HttpStatus.CREATED)
    public QualityRule createRule(@RequestBody RuleCommand command) {
        return qualityService.createRule(command);
    }

    @PostMapping("/run")
    @RequiresPermission("quality:write")
    public QualityRunResult run(@RequestBody(required = false) QualityRunRequest request) {
        return qualityService.run(request == null ? QualityRunRequest.all("manual") : request);
    }

    @GetMapping("/issues")
    public IssuePage issues(
            @RequestParam(name = "status", defaultValue = "open") String status,
            @RequestParam(name = "level", required = false) String level,
            @RequestParam(name = "dimension", required = false) String dimension,
            @RequestParam(name = "ci_id", required = false) String ciId,
            @RequestParam(name = "rule_id", required = false) Long ruleId,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) {
        return qualityService.issues(new IssueFilter(status, level, dimension,
                ciId == null || ciId.isBlank() ? null : parseUuid(ciId, "ci_id"), ruleId,
                limit, offset));
    }

    @PostMapping("/issues/{id}/ignore")
    @RequiresPermission("quality:write")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void ignore(@PathVariable String id) {
        qualityService.ignore(parseUuid(id, "id"), UserContext.actor());
    }

    @GetMapping("/samples")
    public SamplePage samples(
            @RequestParam(name = "period", required = false) String period,
            @RequestParam(name = "ci_type", required = false) String ciType,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) {
        return samplingService.samples(new SampleFilter(period, ciType, status, limit, offset));
    }

    @PostMapping("/samples/generate")
    @RequiresPermission("quality:write")
    public SampleGenerateResult generateSamples(
            @RequestBody(required = false) SampleGenerateRequest request) {
        return samplingService.generate(request == null
                ? new SampleGenerateRequest(null, null) : request);
    }

    /** The server compares the reported value with the frozen system value. */
    @PutMapping("/samples/{id}")
    @RequiresPermission("quality:write")
    public QualitySampleView verifySample(@PathVariable long id,
                                         @RequestBody SampleVerifyCommand command) {
        return samplingService.verify(id, command, UserContext.actor());
    }

    @GetMapping("/accuracy")
    public AccuracyReport accuracy(
            @RequestParam(name = "period", required = false) String period) {
        return samplingService.accuracy(period);
    }

    @GetMapping("/scores")
    public List<QualitySnapshotMapper.ScoreRow> scores() {
        return qualityService.todayScores();
    }

    @GetMapping("/runs")
    public List<QualityRunMapper.RunView> runs(
            @RequestParam(name = "limit", defaultValue = "10") int limit) {
        return qualityService.recentRuns(limit);
    }

    @GetMapping("/reports")
    public List<QualityReportView> reports(
            @RequestParam(name = "period_type", required = false) String periodType,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return reportService.reports(periodType, limit);
    }

    @PostMapping("/reports/generate")
    @RequiresPermission("quality:write")
    public QualityReportView generateReport(
            @RequestBody(required = false) ReportGenerateRequest request) {
        return reportService.generate(request == null
                ? new ReportGenerateRequest(null, null) : request);
    }

    @GetMapping("/reports/{id}")
    public QualityReportView report(@PathVariable long id) {
        return reportService.report(id);
    }

    @GetMapping(value = "/reports/{id}/export", produces = "text/csv")
    public ResponseEntity<String> exportReport(@PathVariable long id) {
        QualityReportView report = reportService.report(id);
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"quality-"
                        + report.periodType() + "-" + report.periodStart() + ".csv\"")
                .body(reportService.exportCsv(id));
    }

    @GetMapping("/report-subscriptions")
    public List<ReportSubscriptionView> subscriptions() {
        return reportService.subscriptions();
    }

    @PostMapping("/report-subscriptions")
    @RequiresPermission("quality:write")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportSubscriptionView createSubscription(
            @RequestBody SubscriptionCommand command) {
        return reportService.createSubscription(command, UserContext.actor());
    }

    @DeleteMapping("/report-subscriptions/{id}")
    @RequiresPermission("quality:write")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSubscription(@PathVariable long id) {
        reportService.deleteSubscription(id);
    }

    @GetMapping("/dashboard")
    public QualityDashboard dashboard() {
        return qualityService.dashboard();
    }

    private static UUID parseUuid(String raw, String field) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, field + " must be a UUID");
        }
    }
}
