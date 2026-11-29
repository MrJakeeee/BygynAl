package com.example.bygynal.admin;

import com.example.bygynal.common.Web;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

/** Журнал действий администратора (ТЗ 4.15.7): кто, когда, что сделал и почему. */
@Component
public class AuditLog {
    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AuditLog(JdbcTemplate jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    public void record(Authentication a, String action, UUID target, String details) {
        UUID actor = Web.userId(a);
        jdbc.update("insert into admin_audit (id, actor_id, action, target_id, occurred_at, details) values (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), actor, action, target, Timestamp.from(clock.instant()), details);
        log.info("Admin {} action {} target {} {}", actor, action, target, details == null ? "" : details);
    }
}
