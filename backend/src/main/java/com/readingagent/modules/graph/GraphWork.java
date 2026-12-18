package com.readingagent.modules.graph;

import com.readingagent.common.scheduling.ClusterTasks;
import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.modules.event.consumption.DomainEventConsumptionMapper;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** A delivery lease suppresses duplicate inference; only the final transaction consumes the event. */
@Component
public class GraphWork {
    @FunctionalInterface
    public interface Prepared<T> {
        T write();
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ClusterTasks tasks;
    private final DomainEventConsumptionMapper consumptions;

    public GraphWork(JdbcTemplate jdbc, TransactionTemplate transactions, ClusterTasks tasks,
                     DomainEventConsumptionMapper consumptions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.tasks = tasks;
        this.consumptions = consumptions;
    }

    public void consume(String consumer, String key, Supplier<Prepared<?>> prepare) {
        requireOutsideTransaction();
        if (!tasks.exclusive(consumer + ":" + key, () -> {
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT FROM domain_event_consumptions WHERE consumer_name=? AND event_key=?)
                    """, Boolean.class, consumer, key))) return;
            Prepared<?> prepared = prepare.get();
            commit(() -> {
                if (consumptions.claim(consumer, key) != 0) prepared.write();
                return null;
            });
        })) {
            throw new IllegalStateException("Event already in progress; retry delivery");
        }
    }

    // Even an empty Spring transaction scope can pin a connection via JDBC synchronization.
    public static void requireOutsideTransaction() {
        TaskCancellation.check();
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Run graph inference outside transaction synchronization");
        }
    }

    public <T> T commit(Prepared<T> prepared) {
        TaskCancellation.check();
        return transactions.execute(status -> {
            tasks.checkCurrent();
            T result = prepared.write();
            tasks.checkCurrent();
            return result;
        });
    }

    /** Serialize short graph mutations, including the empty-to-nonempty community transition. */
    public static void lockReader(JdbcOperations jdbc, long userId) {
        jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR NO KEY UPDATE", Long.class, userId);
    }

    public static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
