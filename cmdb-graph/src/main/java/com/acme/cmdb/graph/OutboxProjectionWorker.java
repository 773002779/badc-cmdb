package com.acme.cmdb.graph;

import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.infra.OutboxMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Drains the transactional outbox into Neo4j.
 *
 * <p>M1 has no Kafka yet, so the graph projection polls {@code outbox_event}
 * directly. The poller marks an event {@code sent} only after a successful
 * merge; a graph outage leaves rows pending (with a retry counter) so the next
 * tick replays them. Once Kafka is deployed this worker becomes the consumer
 * body, and the outbox stays the single source of truth either way.</p>
 *
 * <p>Multiple replicas may poll concurrently: {@link GraphProjector} merges by
 * id, so applying the same event twice is idempotent, and only one update flips
 * the row to {@code sent}.</p>
 */
@Component
@EnableScheduling
public class OutboxProjectionWorker {

    private static final Logger log = LoggerFactory.getLogger(OutboxProjectionWorker.class);

    private final OutboxMapper outboxMapper;
    private final GraphProjector projector;
    private final boolean enabled;
    private final int batchSize;
    private final int maxBatches;
    private final int maxRetries;

    public OutboxProjectionWorker(
            OutboxMapper outboxMapper,
            GraphProjector projector,
            @Value("${cmdb.graph.projection.enabled:true}") boolean enabled,
            @Value("${cmdb.graph.projection.batch-size:200}") int batchSize,
            @Value("${cmdb.graph.projection.max-batches-per-tick:10}") int maxBatches,
            @Value("${cmdb.graph.projection.max-retries:20}") int maxRetries) {
        this.outboxMapper = outboxMapper;
        this.projector = projector;
        this.enabled = enabled;
        this.batchSize = Math.max(1, batchSize);
        this.maxBatches = Math.max(1, maxBatches);
        this.maxRetries = Math.max(1, maxRetries);
    }

    @Scheduled(fixedDelayString = "${cmdb.graph.projection.interval-ms:2000}")
    public void drain() {
        if (!enabled) {
            return;
        }
        int projected = 0;
        int skipped = 0;
        boolean paused = false;
        for (int batch = 0; batch < maxBatches && !paused; batch++) {
            List<OutboxEvent> events = outboxMapper.findPending(batchSize);
            if (events.isEmpty()) {
                break;
            }
            for (OutboxEvent event : events) {
                try {
                    if (projector.project(event)) {
                        projected++;
                    } else {
                        skipped++;
                    }
                    // Unknown event types are still consumed: the graph rebuild
                    // is the recovery path for payloads this projector cannot use.
                    outboxMapper.markSent(event.eventId());
                } catch (RuntimeException e) {
                    outboxMapper.recordFailure(event.eventId(), maxRetries);
                    log.warn("Graph projection paused at outbox event {} ({}): {}",
                            event.eventId(), event.eventType(), e.getMessage());
                    paused = true;
                    break;
                }
            }
            if (events.size() < batchSize) {
                break;
            }
        }
        if (projected > 0 || skipped > 0 || paused) {
            log.info("Graph projection: projected={}, skipped={}, pending={}{}",
                    projected, skipped, outboxMapper.countPending(),
                    paused ? " (paused, will retry)" : "");
        }
    }
}
