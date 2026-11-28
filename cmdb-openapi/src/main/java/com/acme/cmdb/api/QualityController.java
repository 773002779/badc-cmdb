package com.acme.cmdb.api;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.quality.app.IssueFilter;
import com.acme.cmdb.quality.app.IssuePage;
import com.acme.cmdb.quality.app.QualityDashboard;
import com.acme.cmdb.quality.app.QualityRunRequest;
import com.acme.cmdb.quality.app.QualityRunResult;
import com.acme.cmdb.quality.app.QualityService;
import com.acme.cmdb.quality.app.RuleCommand;
import com.acme.cmdb.quality.domain.QualityRule;
import com.acme.cmdb.quality.infra.QualityRunMapper;
import com.acme.cmdb.quality.infra.QualitySnapshotMapper;
import com.acme.cmdb.security.RequiresPermission;
import com.acme.cmdb.security.UserContext;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

    public QualityController(QualityService qualityService) {
        this.qualityService = qualityService;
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

    @GetMapping("/scores")
    public List<QualitySnapshotMapper.ScoreRow> scores() {
        return qualityService.todayScores();
    }

    @GetMapping("/runs")
    public List<QualityRunMapper.RunView> runs(
            @RequestParam(name = "limit", defaultValue = "10") int limit) {
        return qualityService.recentRuns(limit);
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
