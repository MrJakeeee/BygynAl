package com.example.bygynal.order;

import com.example.bygynal.notification.Mailer;
import com.example.bygynal.payment.Refunds;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Планировщик (ТЗ 3.4, 7.6), автор его действий — «Система». Каждое действие — условная операция по статусу
 * и выполняется для каждого заказа в своей транзакции, поэтому повторный проход ничего не ломает,
 * а ошибка с одним заказом не мешает остальным.
 * «Завершено» у предложений вычисляется при чтении по окончанию окна выдачи, отдельного шага не требует (7.6.3).
 */
@Component
public class OrderJobs {
    private static final Logger log = LoggerFactory.getLogger(OrderJobs.class);
    private final Orders orders;
    private final Refunds refunds;
    private final Mailer mailer;

    public OrderJobs(Orders orders, Refunds refunds, Mailer mailer) {
        this.orders = orders; this.refunds = refunds; this.mailer = mailer;
    }

    public void runAll() {
        each(orders.expiredReservations().stream().map(id -> (Runnable) () -> orders.expireReservation(id)), "снятие брони");
        each(orders.overduePickups().stream().map(id -> (Runnable) () -> orders.expirePickup(id)), "истечение заказа");
        each(orders.dueReminders().stream().map(id -> (Runnable) () -> orders.remind(id)), "напоминание");
        safely(refunds::retryPending, "повтор возвратов");
        safely(mailer::retryPending, "повтор писем");
    }

    private void each(java.util.stream.Stream<Runnable> actions, String name) {
        actions.forEach(a -> safely(() -> { a.run(); return 0; }, name));
    }

    private void safely(java.util.function.Supplier<Integer> action, String name) {
        try { action.get(); }
        catch (RuntimeException e) { log.warn("Планировщик: {} — {}", name, e.toString()); }
    }

    /** Запуск каждые 5 секунд. В тестах выключен (app.scheduler.enabled=false), там задания вызываются напрямую. */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "app.scheduler.enabled", havingValue = "true", matchIfMissing = true)
    static class Trigger {
        private final OrderJobs jobs;
        Trigger(OrderJobs jobs) { this.jobs = jobs; }

        @Scheduled(fixedDelayString = "${app.scheduler.delay-ms:5000}", initialDelay = 5000)
        void run() { jobs.runAll(); }
    }
}
