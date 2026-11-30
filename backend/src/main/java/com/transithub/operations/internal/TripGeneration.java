package com.transithub.operations.internal;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * AC-R2-TRP-01: every night, and at start-up, keeps each company's trips 30 days ahead.
 * Each company is handled in its own scope and transaction, so one company's problem
 * never stops the others. Off in tests, which call the service directly.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "transithub.trips.generation-enabled", havingValue = "true", matchIfMissing = true)
class TripGeneration {

    private static final Logger log = LoggerFactory.getLogger(TripGeneration.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final TripService trips;

    TripGeneration(JdbcClient jdbc, TransactionTemplate transactions, TripService trips) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.trips = trips;
    }

    @Scheduled(cron = "${transithub.trips.generation-cron:0 15 1 * * *}", zone = "Africa/Lusaka")
    void nightly() {
        run();
    }

    @Scheduled(initialDelayString = "30s", fixedDelay = Long.MAX_VALUE)
    void atStartUp() {
        run();
    }

    void run() {
        List<UUID> companies = TenantContext.callAs(TenantScope.platform(), () ->
                jdbc.sql("SELECT DISTINCT company_id FROM timetable WHERE active").query(UUID.class).list());
        int created = 0;
        for (UUID company : companies) {
            try {
                Integer n = TenantContext.callAs(TenantScope.company(company),
                        () -> transactions.execute(status -> trips.generate(company, null)));
                created += n == null ? 0 : n;
            } catch (RuntimeException e) {
                log.warn("Could not create trips for company {}: {}", company, e.getMessage());
            }
        }
        if (created > 0) {
            log.info("Created {} trips from timetables", created);
        }
    }
}
