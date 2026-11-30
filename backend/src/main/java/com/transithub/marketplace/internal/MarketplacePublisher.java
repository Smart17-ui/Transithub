package com.transithub.marketplace.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * Publishes the marketplace's public read model (ADR-0015, R-40, spec §5.2): the sellable
 * trips of <em>listed</em> companies (online sales on, payout account verified), the towns
 * they stop at, today's fares per stretch, and which seats are taken on which stretch.
 * Public data only: no passenger names, phones or company-internal details.
 *
 * <p>Rebuilt as a whole, in one transaction, so a search always sees one consistent
 * picture. It is a little behind the truth (the interval below); booking re-checks seats
 * against the real inventory. A trip is shown only if it is scheduled, online sales for it
 * have not closed, and its route has an adult fare for the stretch (B6).
 */
@Component
class MarketplacePublisher {

    private static final Logger log = LoggerFactory.getLogger(MarketplacePublisher.class);
    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    static final int HORIZON_DAYS = 31;

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;

    MarketplacePublisher(JdbcClient jdbc, TransactionTemplate transactions, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Rebuilds the read model. Runs as TransitHub (platform scope) to read every listed company. */
    int publish() {
        Integer trips = TenantContext.callAs(TenantScope.platform(), () -> transactions.execute(status -> rebuild()));
        return trips == null ? 0 : trips;
    }

    private int rebuild() {
        Timestamp now = Timestamp.from(clock.instant());
        LocalDate today = LocalDate.now(clock.withZone(ZAMBIA));
        jdbc.sql("DELETE FROM marketplace_trip").update();   // stops, fares and seat use cascade
        int trips = jdbc.sql("""
                WITH listed AS (
                    SELECT s.company_id, s.cutoff_minutes, coalesce(nullif(trim(c.trading_name), ''), c.legal_name) AS name
                      FROM company_online_sales s JOIN companies c ON c.id = s.company_id
                     WHERE s.enabled AND c.operational_status = 'ACTIVE'
                       AND EXISTS (SELECT 1 FROM company_payout_account p
                                    WHERE p.company_id = s.company_id AND p.status = 'VERIFIED'))
                INSERT INTO marketplace_trip (trip_id, company_id, company_name, route_name, departure_at, online_closes_at,
                                              seat_count, requires_passenger_id, published_at)
                SELECT t.id, t.company_id, l.name, r.name, t.departure_at,
                       t.departure_at - make_interval(mins => l.cutoff_minutes), bt.seat_count, r.requires_passenger_id, :now
                  FROM trip t
                  JOIN listed l ON l.company_id = t.company_id
                  JOIN route r ON r.id = t.route_id
                  JOIN bus_type bt ON bt.id = t.bus_type_id
                 WHERE t.status = 'SCHEDULED'
                   AND t.departure_at - make_interval(mins => l.cutoff_minutes) > :now
                   AND t.departure_at < CAST(:now AS TIMESTAMPTZ) + make_interval(days => :horizon)
                   AND EXISTS (SELECT 1 FROM fare f WHERE f.route_id = t.route_id AND f.passenger_type = 'ADULT'
                                                      AND f.valid_from <= :today)
                """).param("now", now).param("today", today).param("horizon", HORIZON_DAYS).update();
        jdbc.sql("""
                INSERT INTO marketplace_trip_stop (trip_id, position, stop_name, town, minutes_from_start)
                SELECT mt.trip_id, rs.position, s.name, s.town, rs.minutes_from_start
                  FROM marketplace_trip mt
                  JOIN trip t ON t.id = mt.trip_id
                  JOIN route_stop rs ON rs.route_id = t.route_id
                  JOIN stop s ON s.id = rs.stop_id
                """).update();
        // Today's price, as the counter charges it (the fare valid on the day of sale).
        jdbc.sql("""
                INSERT INTO marketplace_fare (trip_id, from_position, to_position, adult_ngwee, child_ngwee)
                SELECT mt.trip_id, a.from_position, a.to_position, a.amount_ngwee, ch.amount_ngwee
                  FROM marketplace_trip mt
                  JOIN trip t ON t.id = mt.trip_id
                  JOIN LATERAL (
                       SELECT DISTINCT ON (f.from_position, f.to_position) f.from_position, f.to_position, f.amount_ngwee
                         FROM fare f
                        WHERE f.route_id = t.route_id AND f.passenger_type = 'ADULT' AND f.valid_from <= :today
                        ORDER BY f.from_position, f.to_position, f.valid_from DESC) a ON true
                  LEFT JOIN LATERAL (
                       SELECT f.amount_ngwee FROM fare f
                        WHERE f.route_id = t.route_id AND f.passenger_type = 'CHILD' AND f.from_position = a.from_position
                          AND f.to_position = a.to_position AND f.valid_from <= :today
                        ORDER BY f.valid_from DESC LIMIT 1) ch ON true
                """).param("today", today).update();
        jdbc.sql("""
                INSERT INTO marketplace_seat_use (trip_id, seat_number, from_position, to_position)
                SELECT c.trip_id, c.seat_number, c.from_position, c.to_position
                  FROM seat_claim c JOIN marketplace_trip mt ON mt.trip_id = c.trip_id
                 WHERE c.active AND (c.expires_at IS NULL OR c.expires_at > :now)
                """).param("now", now).update();
        return trips;
    }

    /** Keeps the read model fresh. Off in tests, which call {@link #publish()} directly. */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "transithub.marketplace.publishing-enabled", havingValue = "true", matchIfMissing = true)
    static class Schedule {

        private final MarketplacePublisher publisher;

        Schedule(MarketplacePublisher publisher) {
            this.publisher = publisher;
        }

        @Scheduled(initialDelayString = "20s", fixedDelayString = "${transithub.marketplace.publish-interval:60s}")
        void refresh() {
            try {
                publisher.publish();
            } catch (RuntimeException e) {
                log.warn("Could not publish the marketplace: {}", e.getMessage());
            }
        }
    }
}
