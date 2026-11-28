package com.acme.cmdb.quality.app;

import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.domain.Relation;
import com.acme.cmdb.quality.domain.QualityRule;

import java.util.List;
import java.util.UUID;

/** Inputs the engine provides to {@link RuleEvaluator}. */
public interface RuleContext {

    int openConflicts(UUID ciId);

    boolean duplicate(QualityRule rule, CiSummary ci);

    List<Relation> outgoing(UUID ciId);

    String relationType(Relation relation);

    /** CI type of a relation endpoint; {@code null} when it cannot be resolved. */
    String ciType(UUID ciId);
}
