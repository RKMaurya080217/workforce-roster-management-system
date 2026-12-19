package com.weeklyroster.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Coordinates database write operations to prevent SQLite snapshot conflicts (SQLITE_BUSY_SNAPSHOT).
 * SQLite WAL mode allows concurrent readers, but strictly forbids upgrading a deferred read transaction
 * to a write if another transaction committed concurrently.
 * 
 * For SQLite environments, this coordinator serializes write operations across application threads
 * and guarantees transactions start strictly AFTER acquiring the single-writer lock.
 * For MySQL (production environments), operations execute directly with zero locking overhead.
 */
@Component
public class DatabaseWriteCoordinator {

    private static final Logger log = LoggerFactory.getLogger(DatabaseWriteCoordinator.class);

    // Fair lock ensures orderly FIFO execution of write transactions
    private final ReentrantLock writeLock = new ReentrantLock(true);

    @Value("${spring.datasource.url:}")
    private String datasourceUrl;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    public boolean isSqlite() {
        return datasourceUrl != null && datasourceUrl.contains("sqlite");
    }

    /**
     * Executes a write operation within a single-writer lock for SQLite,
     * including bounded retries for transient lock contentions.
     */
    public <T> T executeWrite(Supplier<T> writeAction) {
        if (!isSqlite()) {
            return writeAction.get();
        }

        int maxAttempts = 3;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            boolean acquired = false;
            try {
                acquired = writeLock.tryLock(30, TimeUnit.SECONDS);
                if (!acquired) {
                    throw new CannotAcquireLockException("Timed out waiting for SQLite write lock after 30 seconds");
                }
                return writeAction.get();
            } catch (org.springframework.dao.TransientDataAccessException e) {
                log.warn("[DatabaseWriteCoordinator] Transient write lock contention on attempt {}/{}: {}",
                        attempt, maxAttempts, e.getMessage());
                if (attempt == maxAttempts) {
                    throw e;
                }
                try {
                    Thread.sleep(150L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new CannotAcquireLockException("Interrupted during lock backoff", ie);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CannotAcquireLockException("Thread interrupted while acquiring SQLite write lock", e);
            } finally {
                if (acquired) {
                    writeLock.unlock();
                }
            }
        }
        throw new CannotAcquireLockException("Exceeded maximum write retry attempts");
    }

    /**
     * Executes a transactional write operation.
     * On SQLite, the single-writer lock is acquired FIRST, and a new transaction
     * is opened ONLY AFTER the lock is held. This prevents SQLITE_BUSY_SNAPSHOT completely.
     *
     * If invoked inside an already-active SQLite transaction:
     * - When the current thread already holds writeLock (reentrant call), it joins the active transaction directly.
     * - Otherwise it logs a warning and still acquires writeLock before executing within the active transaction
     *   (never opening a second SQLite writer connection via REQUIRES_NEW to avoid self-deadlock).
     */
    public <T> T executeTransactionalWrite(Supplier<T> writeAction) {
        if (transactionManager == null) {
            return isSqlite() ? executeWrite(writeAction) : writeAction.get();
        }
        if (!isSqlite()) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            return template.execute(status -> writeAction.get());
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            if (!writeLock.isHeldByCurrentThread()) {
                log.warn("[DatabaseWriteCoordinator] Nested executeTransactionalWrite entered inside an active SQLite transaction without holding writeLock (readOnly={}). Serializing with writeLock inside the existing transaction; callers should invoke executeTransactionalWrite outside @Transactional to eliminate SQLITE_BUSY_SNAPSHOT risk.",
                        TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                return executeWrite(() -> {
                    TransactionTemplate template = new TransactionTemplate(transactionManager);
                    return template.execute(status -> writeAction.get());
                });
            }
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            return template.execute(status -> writeAction.get());
        }

        return executeWrite(() -> {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return template.execute(status -> writeAction.get());
        });
    }

    public void executeTransactionalWriteVoid(Runnable writeAction) {
        executeTransactionalWrite(() -> {
            writeAction.run();
            return null;
        });
    }

    public void executeWrite(Runnable writeAction) {
        executeWrite(() -> {
            writeAction.run();
            return null;
        });
    }

    public void executeWriteVoid(Runnable writeAction) {
        executeWrite(() -> {
            writeAction.run();
            return null;
        });
    }
}
