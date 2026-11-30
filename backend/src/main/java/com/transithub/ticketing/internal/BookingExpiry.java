package com.transithub.ticketing.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * Closes online holds whose 10 minutes are up (R3-2). Their seats are already free for
 * everyone (an expired claim never blocks a seat); this marks the bookings EXPIRED. Each
 * company in its own scope and transaction. Off in tests, which call the service directly.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "transithub.bookings.expiry-enabled", havingValue = "true", matchIfMissing = true)
class BookingExpiry {

    private static final Logger log = LoggerFactory.getLogger(BookingExpiry.class);

    private final JdbcClient jdbc;
    private final OnlineBookingService bookings;
    private final Clock clock;

    BookingExpiry(JdbcClient jdbc, OnlineBookingService bookings, Clock clock) {
        this.jdbc = jdbc;
        this.bookings = bookings;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "15s", fixedDelayString = "${transithub.bookings.expiry-interval:30s}")
    void run() {
        List<UUID> companies = TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                SELECT DISTINCT company_id FROM booking WHERE status = 'HELD' AND held_until <= :now
                """).param("now", Timestamp.from(clock.instant())).query(UUID.class).list());
        for (UUID company : companies) {
            try {
                TenantContext.runAs(TenantScope.company(company), () -> bookings.expireOverdue(company));
            } catch (RuntimeException e) {
                log.warn("Could not close expired holds for company {}: {}", company, e.getMessage());
            }
        }
    }
}
