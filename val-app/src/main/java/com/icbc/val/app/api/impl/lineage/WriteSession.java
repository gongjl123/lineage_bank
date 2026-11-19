package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 准备阶段可续期的写租约；仓储在提交时核对 fencing token，阻止失去租约的旧写入者提交。 */
final class WriteSession implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(WriteSession.class);
    private final LineageRepository repository;
    private final WriteLease lease;
    private final ScheduledExecutorService heartbeat;
    private volatile boolean lost;

    WriteSession(LineageRepository repository, String owner, long durationMillis) {
        this.repository = repository;
        this.lease = repository.acquireWrite(owner, durationMillis);
        this.heartbeat =
                Executors.newSingleThreadScheduledExecutor(
                        runnable -> {
                            Thread thread = new Thread(runnable, "lineage-write-lease");
                            thread.setDaemon(true);
                            return thread;
                        });
        heartbeat.scheduleWithFixedDelay(
                this::renew, durationMillis / 3, durationMillis / 3, TimeUnit.MILLISECONDS);
    }

    void renew() {
        try {
            if (!repository.renewWrite(lease)) {
                lost = true;
            }
        } catch (RuntimeException exception) {
            lost = true;
            LOG.warn("Writer heartbeat failed; publication must be revalidated", exception);
        }
    }

    WriteLease prepareCommit() {
        heartbeat.shutdown();
        if (lost || !repository.renewWrite(lease)) {
            throw new IllegalStateException("数据写入资格已失效，请重新提交。");
        }
        return lease;
    }

    String operationId() {
        return lease.owner();
    }

    @Override
    public void close() {
        heartbeat.shutdownNow();
        try {
            repository.releaseWrite(lease);
        } catch (RuntimeException exception) {
            // 操作已经提交后，释放租约失败不能把业务成功改判为失败。
            LOG.warn("Writer release failed; its lease will expire", exception);
        }
    }
}
