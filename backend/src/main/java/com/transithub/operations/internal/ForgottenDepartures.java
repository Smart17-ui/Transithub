package com.transithub.operations.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * R2-13: every few minutes, trips still Scheduled two hours after their departure time are
 * marked Departed for the conductor who forgot (passengers not boarded become no-shows).
 * Each company in its own scope and transaction. Off in tests, which call the service directly.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "transithub.trips.auto-depart-enabled", havingValue = "true", matchIfMissing = true)
class ForgottenDepartures {

    private static final Logger log = LoggerFactory.getLogger(ForgottenDepartures.class);

    private final JdbcClient jdbc;
    private final TripService trips;
    private final Clock clock;
    private final int afterMinutes;

    ForgottenDepartures(JdbcClient jdbc, TripService trips, Clock clock,
                        @Value("${transithub.trips.auto-depart-after-minutes:120}") int afterMinutes) {
        this.jdbc = jdbc;
        this.trips = trips;
        this.clock = clock;
        this.afterMinutes = afterMinutes;
    }

    @Scheduled(initialDelayString = "60s", fixedDelayString = "${transithub.trips.auto-depart-interval:5m}")
    void run() {
        Timestamp cutoff = Timestamp.from(clock.instant().minus(Duration.ofMinutes(afterMinutes)));
        List<UUID> companies = TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                SELECT DISTINCT company_id FROM trip WHERE status = 'SCHEDULED' AND departure_at <= :cutoff
                   AND bus_id IS NOT NULL AND driver_id IS NOT NULL
                """).param("cutoff", cutoff).query(UUID.class).list());
        for (UUID company : companies) {
            try {
                Integer n = TenantContext.callAs(TenantScope.company(company), () -> trips.departForgottenTrips(company, afterMinutes));
                if (n != null && n > 0) {
                    log.info("Marked {} trip(s) departed for company {}: departure not recorded by the conductor", n, company);
                }
            } catch (RuntimeException e) {
                log.warn("Could not mark forgotten departures for company {}: {}", company, e.getMessage());
            }
        }
    }
}
