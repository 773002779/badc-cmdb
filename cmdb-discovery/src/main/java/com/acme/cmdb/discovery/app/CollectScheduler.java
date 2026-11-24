package com.acme.cmdb.discovery.app;

import com.acme.cmdb.discovery.domain.CollectTask;
import com.acme.cmdb.discovery.infra.CollectTaskMapper;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Polls due collection tasks. ShedLock guarantees a single runner across
 * replicas; a failing task is pushed to its next interval so it cannot hot-loop.
 */
@Component
public class CollectScheduler {

    private static final System.Logger LOG =
            System.getLogger(CollectScheduler.class.getName());
    private static final int BATCH = 20;

    private final CollectTaskMapper taskMapper;
    private final CollectService collectService;

    public CollectScheduler(CollectTaskMapper taskMapper, CollectService collectService) {
        this.taskMapper = taskMapper;
        this.collectService = collectService;
    }

    @Scheduled(fixedDelayString = "${cmdb.collect.poll-interval-ms:30000}")
    @SchedulerLock(name = "collectDueTasks", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1S")
    public void runDue() {
        for (CollectTask task : taskMapper.findDue(Instant.now(), BATCH)) {
            try {
                collectService.run(task.id(), "schedule");
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING,
                        "Collection task " + task.id() + " failed; rescheduling", e);
                taskMapper.updateAfterRun(task.id(), Instant.now(),
                        Instant.now().plusSeconds(task.intervalSeconds(
                                CollectService.DEFAULT_INTERVAL_SECONDS)));
            }
        }
    }
}