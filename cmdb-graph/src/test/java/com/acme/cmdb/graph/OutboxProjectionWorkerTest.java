package com.acme.cmdb.graph;

import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.infra.OutboxMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Poller contract: mark after success, keep pending after a graph failure. */
class OutboxProjectionWorkerTest {

    private final OutboxMapper outboxMapper = mock(OutboxMapper.class);
    private final GraphProjector projector = mock(GraphProjector.class);

    @Test
    void marks_each_projected_event_as_sent() {
        OutboxEvent first = event();
        OutboxEvent second = event();
        when(outboxMapper.findPending(2)).thenReturn(List.of(first, second));
        when(projector.project(any())).thenReturn(true);
        when(outboxMapper.countPending()).thenReturn(0);

        worker(true).drain();

        verify(projector).project(first);
        verify(projector).project(second);
        verify(outboxMapper).markSent(first.eventId());
        verify(outboxMapper).markSent(second.eventId());
        verify(outboxMapper, never()).recordFailure(any(), anyInt());
    }

    @Test
    void a_graph_failure_leaves_the_event_pending_and_stops_the_batch() {
        OutboxEvent first = event();
        OutboxEvent second = event();
        when(outboxMapper.findPending(2)).thenReturn(List.of(first, second));
        when(projector.project(first)).thenThrow(new GraphUnavailableException("down", null));
        when(outboxMapper.countPending()).thenReturn(2);

        worker(true).drain();

        verify(outboxMapper).recordFailure(first.eventId(), 3);
        verify(outboxMapper, never()).markSent(first.eventId());
        verify(projector, never()).project(second);
    }

    @Test
    void an_unknown_event_is_consumed_without_projection() {
        OutboxEvent event = event();
        when(outboxMapper.findPending(2)).thenReturn(List.of(event));
        when(projector.project(event)).thenReturn(false);
        when(outboxMapper.countPending()).thenReturn(0);

        worker(true).drain();

        verify(outboxMapper).markSent(event.eventId());
        verify(outboxMapper, never()).recordFailure(any(), anyInt());
    }

    @Test
    void disabled_poller_does_not_touch_the_outbox() {
        worker(false).drain();

        verifyNoInteractions(outboxMapper, projector);
    }

    private OutboxProjectionWorker worker(boolean enabled) {
        return new OutboxProjectionWorker(outboxMapper, projector, enabled, 2, 1, 3);
    }

    private static OutboxEvent event() {
        return OutboxEvent.ciEvent(UUID.randomUUID(), OutboxEvent.EVENT_CI_UPDATED,
                Map.of("version", 2), Instant.now());
    }
}
