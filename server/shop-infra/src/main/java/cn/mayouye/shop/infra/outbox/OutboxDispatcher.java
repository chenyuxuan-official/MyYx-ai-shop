package cn.mayouye.shop.infra.outbox;

import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 可靠 Outbox 异步投递调度器：
 * 1. 抢占前先将“末次领取后崩溃且租约过期（attempts >= max_attempts）”任务自动转 DEAD，防止滞留 PROCESSING；
 * 2. 短事务内通过 FOR UPDATE SKIP LOCKED 抢占任务并写入每次唯一的租约凭证（locked_by / locked_until）；
 * 3. 事务外执行业务处理器，回写状态时严格校验 locked_by CAS 防止过期执行者覆写新结果。
 */
@Component
public class OutboxDispatcher {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);
    private static final long LEASE_SECONDS = 60L;

    private final OutboxTaskMapper outboxTaskMapper;
    private final List<OutboxTaskHandler> handlers;
    private final TransactionTemplate requiresNewTx;
    private final boolean schedulingEnabled;
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final ExecutorService asyncExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "shop-outbox-async");
        t.setDaemon(true);
        return t;
    });
    private final Object asyncIdleMonitor = new Object();
    private int inFlightAsyncTasks = 0;

    public OutboxDispatcher(
            OutboxTaskMapper outboxTaskMapper,
            List<OutboxTaskHandler> handlers,
            PlatformTransactionManager transactionManager,
            @Value("${shop.outbox.scheduling-enabled:true}") boolean schedulingEnabled) {
        this.outboxTaskMapper = outboxTaskMapper;
        this.handlers = handlers;
        this.schedulingEnabled = schedulingEnabled;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void triggerAfterCommit(Long taskId) {
        if (taskId == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submitAsyncDispatch(taskId);
                }
            });
        } else {
            submitAsyncDispatch(taskId);
        }
    }

    private void submitAsyncDispatch(Long taskId) {
        synchronized (asyncIdleMonitor) {
            inFlightAsyncTasks++;
        }
        try {
            asyncExecutor.submit(() -> {
                try {
                    dispatchTaskById(taskId);
                } catch (Exception ex) {
                    log.warn("Async outbox dispatch failed for taskId={}: {}", taskId, ex.getMessage());
                } finally {
                    markAsyncTaskDone();
                }
            });
        } catch (RuntimeException ex) {
            markAsyncTaskDone();
            throw ex;
        }
    }

    private void markAsyncTaskDone() {
        synchronized (asyncIdleMonitor) {
            inFlightAsyncTasks--;
            if (inFlightAsyncTasks == 0) {
                asyncIdleMonitor.notifyAll();
            }
        }
    }

    /** 等待所有已提交的 afterCommit 异步投递任务执行完毕（供集成测试边界隔离使用）。 */
    public boolean awaitAsyncIdle(long timeout, TimeUnit unit) {
        long deadlineNanos = System.nanoTime() + Math.max(0L, unit.toNanos(timeout));
        synchronized (asyncIdleMonitor) {
            while (inFlightAsyncTasks > 0) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    return false;
                }
                long millis = remainingNanos / 1_000_000L;
                int nanos = (int) (remainingNanos % 1_000_000L);
                try {
                    asyncIdleMonitor.wait(millis, nanos);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    @Scheduled(fixedDelayString = "${shop.outbox.poll-delay-ms:5000}")
    public void scheduledPoll() {
        if (!schedulingEnabled) {
            return;
        }
        try {
            dispatchBatch(20);
        } catch (Exception ex) {
            log.warn("Scheduled outbox poll error: {}", ex.getMessage());
        }
    }

    public boolean dispatchTaskById(Long taskId) {
        OutboxTaskEntity claimed = requiresNewTx.execute(status -> {
            Instant now = Instant.now();
            outboxTaskMapper.markExpiredExhaustedTaskDeadById(taskId, now);
            OutboxTaskEntity task = outboxTaskMapper.selectTaskByIdForUpdateSkipLocked(taskId, now);
            if (task == null) {
                return null;
            }
            claimTask(task, now);
            return task;
        });
        if (claimed == null) {
            return false;
        }
        executeClaimedTask(claimed);
        return true;
    }

    public int dispatchBatch(int limit) {
        List<OutboxTaskEntity> claimed = requiresNewTx.execute(status -> {
            Instant now = Instant.now();
            outboxTaskMapper.markExpiredExhaustedTasksDead(now);
            List<OutboxTaskEntity> due = outboxTaskMapper.selectDueTasksForUpdateSkipLocked(now, limit);
            for (OutboxTaskEntity task : due) {
                claimTask(task, now);
            }
            return due;
        });
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        int processed = 0;
        for (OutboxTaskEntity task : claimed) {
            executeClaimedTask(task);
            processed++;
        }
        return processed;
    }

    private void claimTask(OutboxTaskEntity task, Instant now) {
        String leaseOwner = workerId + ":" + UUID.randomUUID().toString().substring(0, 8);
        task.setStatus("PROCESSING");
        task.setAttempts((task.getAttempts() == null ? 0 : task.getAttempts()) + 1);
        task.setLockedBy(leaseOwner);
        task.setLockedUntil(now.plusSeconds(LEASE_SECONDS));
        task.setUpdatedAt(now);
        outboxTaskMapper.updateById(task);
    }

    private void executeClaimedTask(OutboxTaskEntity task) {
        String leaseOwner = task.getLockedBy();
        try {
            OutboxTaskHandler handler = handlers.stream()
                    .filter(h -> h.supports(task.getTaskType()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No OutboxTaskHandler for type=" + task.getTaskType()));
            // 事务外执行（可能含邮件发送等 I/O）
            handler.handle(task);
            markSucceeded(task.getId(), leaseOwner);
        } catch (Exception ex) {
            String sanitizedError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            if (sanitizedError.length() > 500) {
                sanitizedError = sanitizedError.substring(0, 500);
            }
            log.warn("Outbox task failed id={} type={} attempts={}: {}",
                    task.getId(), task.getTaskType(), task.getAttempts(), sanitizedError);
            if (ex instanceof NonRetryableOutboxException) {
                markFailedOrDead(task.getId(), leaseOwner, task.getMaxAttempts(), task.getMaxAttempts(), sanitizedError);
            } else {
                markFailedOrDead(task.getId(), leaseOwner, task.getAttempts(), task.getMaxAttempts(), sanitizedError);
            }
        }
    }

    /** 严格核对 locked_by 租约归属，过期执行者更新 0 行、严禁覆写新执行者结果。 */
    public boolean markSucceeded(Long taskId, String leaseOwner) {
        if (taskId == null || leaseOwner == null || leaseOwner.isBlank()) {
            return false;
        }
        Integer updated = requiresNewTx.execute(status ->
                outboxTaskMapper.completeWithLease(taskId, leaseOwner, Instant.now()));
        return updated != null && updated == 1;
    }

    public boolean markFailedOrDead(
            Long taskId, String leaseOwner, Integer attempts, Integer maxAttempts, String error) {
        if (taskId == null || leaseOwner == null || leaseOwner.isBlank()) {
            return false;
        }
        Integer updated = requiresNewTx.execute(status -> {
            Instant now = Instant.now();
            int cur = attempts == null ? 1 : attempts;
            int max = maxAttempts == null ? 5 : maxAttempts;
            String newStatus = cur >= max ? "DEAD" : "PENDING";
            Instant nextRetryAt = cur >= max
                    ? null
                    : now.plusSeconds(Math.min(300L, (1L << Math.min(cur, 8)) * 5L));
            return outboxTaskMapper.failWithLease(taskId, leaseOwner, newStatus, nextRetryAt, error, now);
        });
        return updated != null && updated == 1;
    }

    @PreDestroy
    public void shutdown() {
        asyncExecutor.shutdown();
        try {
            asyncExecutor.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
