package com.example.bygynal.common;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.function.Supplier;

/**
 * Действия «после фиксации транзакции»: письма и запросы в платёжную службу.
 * Так сбой почты или платёжной службы не откатывает уже принятое решение по заказу (ТЗ 5.2.3),
 * а при откате транзакции письмо о несостоявшемся действии не уходит.
 *
 * Действие выполняется в собственной новой транзакции: после фиксации старая транзакция уже закончена,
 * и записи в БД без новой транзакции не сохранились бы.
 */
@Component
public class AfterCommit {
    private final TransactionTemplate requiresNew;

    public AfterCommit(PlatformTransactionManager transactions) {
        this.requiresNew = new TransactionTemplate(transactions);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void run(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { safely(action); }
            });
        } else {
            safely(action);
        }
    }

    /** Выполнить в отдельной новой транзакции (для заданий планировщика и отложенных действий). */
    public <T> T inNewTransaction(Supplier<T> action) {
        return requiresNew.execute(status -> action.get());
    }

    private void safely(Runnable action) {
        try { requiresNew.executeWithoutResult(status -> action.run()); }
        catch (RuntimeException e) {
            // Планировщик повторит действие: письмо останется в очереди, возврат — в статусе «Ожидает возврата».
            LoggerFactory.getLogger(AfterCommit.class).warn("Отложенное действие не выполнено: {}", e.toString());
        }
    }
}
