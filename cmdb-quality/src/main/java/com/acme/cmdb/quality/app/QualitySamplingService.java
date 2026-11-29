package com.acme.cmdb.quality.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.domain.Values;
import com.acme.cmdb.quality.domain.QualitySampleView;
import com.acme.cmdb.quality.infra.QualitySampleMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Accuracy sampling (FR-DQ-06).
 *
 * <p>Each month every CI type is a stratum: the sample size is
 * {@code n = z^2 p(1-p) / e^2} = 84 for z=1.96, p=0.98, e=0.03, and strata
 * smaller than that are sampled completely. The system value is frozen when the
 * sample is drawn; a steward reports the value observed in the source system and
 * the server stores the comparison verdict, so the accuracy number is derived
 * rather than typed in.</p>
 */
@Service
public class QualitySamplingService {

    private static final Logger log = LoggerFactory.getLogger(QualitySamplingService.class);
    private static final Pattern PERIOD = Pattern.compile("\\d{4}-(0[1-9]|1[0-2])");
    static final int DEFAULT_PER_TYPE = 84;
    private static final int MAX_PER_TYPE = 1000;

    private final QualitySampleMapper sampleMapper;

    public QualitySamplingService(QualitySampleMapper sampleMapper) {
        this.sampleMapper = sampleMapper;
    }

    @Transactional
    public SampleGenerateResult generate(SampleGenerateRequest request) {
        String period = period(request == null ? null : request.period());
        int perType = request == null || request.perType() == null
                ? DEFAULT_PER_TYPE
                : Math.max(1, Math.min(request.perType(), MAX_PER_TYPE));
        int generated = 0;
        List<String> types = new ArrayList<>();
        for (QualitySampleMapper.KeyAttr key : sampleMapper.keyAttributes()) {
            if (key.attrCode() == null) {
                continue;
            }
            int inserted = sampleMapper.generate(period, key.typeCode(), key.typeId(),
                    key.attrCode(), perType);
            generated += inserted;
            if (inserted > 0) {
                types.add(key.typeCode());
            }
        }
        log.info("Accuracy sampling {}: {} new samples across {} types", period, generated,
                types.size());
        return new SampleGenerateResult(period, perType, generated, types);
    }

    public SamplePage samples(SampleFilter filter) {
        return sampleMapper.find(filter);
    }

    public AccuracyReport accuracy(String period) {
        String scope = period(period);
        QualitySampleMapper.Stats stats = sampleMapper.stats(scope);
        double rate = QualitySampleMapper.rate(stats.correct(), stats.checked());
        double completion = QualitySampleMapper.rate(stats.checked(), stats.samples());
        return new AccuracyReport(scope, stats.samples(), stats.checked(), stats.correct(),
                rate, completion, sampleMapper.accuracyByType(scope));
    }

    @Transactional
    public QualitySampleView verify(long id, SampleVerifyCommand command, String operator) {
        QualitySampleView sample = sampleMapper.findById(id)
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                        "Quality sample not found: " + id));
        if (sample.verifiedAt() != null) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Sample is already verified: " + id);
        }
        Object actual = command == null ? null : command.actualValue();
        boolean correct = Values.sameValue(sample.systemValue(), actual);
        String note = command == null ? null : command.note();
        if (sampleMapper.verify(id, actual, correct, note, operator) == 0) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Sample changed concurrently, please reload: " + id);
        }
        return sampleMapper.findById(id).orElseThrow();
    }

    static String period(String raw) {
        if (raw == null || raw.isBlank()) {
            return YearMonth.now().toString();
        }
        String value = raw.trim();
        if (!PERIOD.matcher(value).matches()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "period must be YYYY-MM: " + raw);
        }
        return value;
    }
}