package com.transithub.operations.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.transithub.identity.Permission;
import com.transithub.identity.StaffAlerts;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * Release 4 alerts for whoever manages trips ({@code trip.manage}):
 * <ul>
 *   <li>R4-2: a trip still without a bus or driver 12 hours before it leaves, and again 2
 *       hours before;</li>
 *   <li>R4-4: a driver whose driving licence or PSV permit runs out within
 *       {@value DriverService#PAPERS_WARNING_DAYS} days (once per expiry date).</li>
 * </ul>
 * Each alert is a notification in the workspace (an audit event) and, for those who asked
 * for them, an email. Every few minutes; each company in its own scope and transaction. Off
 * in tests, which call {@link #check(UUID)} directly.
 */
@Component
@ConditionalOnProperty(name = "transithub.trips.crew-alerts-enabled", havingValue = "true", matchIfMissing = true)
class CrewAlerts {

    private static final Logger log = LoggerFactory.getLogger(CrewAlerts.class);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("HH:mm 'on' EEE d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final JdbcClient jdbc;
    private final StaffAlerts alerts;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    CrewAlerts(JdbcClient jdbc, StaffAlerts alerts, AuditRecorder audit, TransactionTemplate tx, Clock clock) {
        this.jdbc = jdbc;
        this.alerts = alerts;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "90s", fixedDelayString = "${transithub.trips.crew-alerts-interval:5m}")
    void run() {
        Instant now = clock.instant();
        List<UUID> companies = TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                SELECT company_id FROM trip
                 WHERE status = 'SCHEDULED' AND (bus_id IS NULL OR driver_id IS NULL) AND crew_alert_step < 2
                   AND departure_at > :now AND departure_at <= :horizon
                UNION
                SELECT company_id FROM driver WHERE active AND least(licence_expires_on, psv_expires_on) <= :papers
                   AND papers_alerted_on IS DISTINCT FROM least(licence_expires_on, psv_expires_on)
                """)
                .param("now", Timestamp.from(now)).param("horizon", Timestamp.from(now.plus(Duration.ofHours(12))))
                .param("papers", LocalDate.now(clock.withZone(TripService.ZAMBIA)).plusDays(DriverService.PAPERS_WARNING_DAYS))
                .query(UUID.class).list());
        for (UUID company : companies) {
            try {
                Integer n = TenantContext.callAs(TenantScope.company(company), () -> check(company));
                if (n != null && n > 0) {
                    log.info("Sent {} crew alert(s) for company {}", n, company);
                }
            } catch (RuntimeException e) {
                log.warn("Could not send crew alerts for company {}: {}", company, e.getMessage());
            }
        }
    }

    /** Sends the company's due alerts, in one transaction; returns how many. Run in the company's scope. */
    int check(UUID companyId) {
        Integer sent = tx.execute(status -> tripsWithoutCrew(companyId) + papersRunningOut(companyId));
        return sent == null ? 0 : sent;
    }

    private int tripsWithoutCrew(UUID companyId) {
        Instant now = clock.instant();
        record Trip(UUID id, String route, Instant departs, boolean bus, boolean driver, int step) {
        }
        List<Trip> due = jdbc.sql("""
                SELECT t.id, r.name, t.departure_at, t.bus_id IS NOT NULL AS has_bus, t.driver_id IS NOT NULL AS has_driver,
                       CASE WHEN t.departure_at <= :two THEN 2 ELSE 1 END AS step
                  FROM trip t JOIN route r ON r.id = t.route_id
                 WHERE t.status = 'SCHEDULED' AND (t.bus_id IS NULL OR t.driver_id IS NULL)
                   AND t.departure_at > :now AND t.departure_at <= :twelve
                   AND t.crew_alert_step < CASE WHEN t.departure_at <= :two THEN 2 ELSE 1 END
                 ORDER BY t.departure_at
                   FOR UPDATE OF t SKIP LOCKED
                """)
                .param("now", Timestamp.from(now)).param("two", Timestamp.from(now.plus(Duration.ofHours(2))))
                .param("twelve", Timestamp.from(now.plus(Duration.ofHours(12))))
                .query((rs, n) -> new Trip(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getTimestamp("departure_at").toInstant(), rs.getBoolean("has_bus"), rs.getBoolean("has_driver"),
                        rs.getInt("step")))
                .list();
        for (Trip t : due) {
            String missing = !t.bus() && !t.driver() ? "a bus and a driver" : !t.bus() ? "a bus" : "a driver";
            String departs = WHEN.format(t.departs().atZone(TripService.ZAMBIA));
            jdbc.sql("UPDATE trip SET crew_alert_step = :step WHERE id = :id").param("step", t.step()).param("id", t.id())
                    .update();
            audit.record("trip.crew-missing", "Trip", t.id(), companyId, "Needs " + missing,
                    Map.of("route", t.route(), "departs", departs, "missing", missing));
            alerts.waitingFor(companyId, Permission.TRIP_MANAGE, "alert.trip-crew-missing",
                    Map.of("route", t.route(), "departs", departs, "missing", missing));
        }
        return due.size();
    }

    private int papersRunningOut(UUID companyId) {
        LocalDate limit = LocalDate.now(clock.withZone(TripService.ZAMBIA)).plusDays(DriverService.PAPERS_WARNING_DAYS);
        record Driver(UUID id, String name, LocalDate licence, LocalDate psv) {
        }
        List<Driver> due = jdbc.sql("""
                SELECT id, full_name, licence_expires_on, psv_expires_on FROM driver
                 WHERE active AND least(licence_expires_on, psv_expires_on) <= :limit
                   AND papers_alerted_on IS DISTINCT FROM least(licence_expires_on, psv_expires_on)
                 ORDER BY id FOR UPDATE SKIP LOCKED
                """).param("limit", limit)
                .query((rs, n) -> new Driver(rs.getObject("id", UUID.class), rs.getString("full_name"),
                        rs.getObject("licence_expires_on", LocalDate.class), rs.getObject("psv_expires_on", LocalDate.class)))
                .list();
        for (Driver d : due) {
            boolean licenceFirst = !d.licence().isAfter(d.psv());
            LocalDate first = licenceFirst ? d.licence() : d.psv();
            String paper = licenceFirst ? "driving licence" : "PSV permit";
            int trips = jdbc.sql("""
                    SELECT count(*) FROM trip t
                     WHERE t.driver_id = :id AND t.status = 'SCHEDULED' AND t.service_date >= :first
                    """).param("id", d.id()).param("first", first).query(Integer.class).single();
            jdbc.sql("UPDATE driver SET papers_alerted_on = :first WHERE id = :id").param("first", first)
                    .param("id", d.id()).update();
            Map<String, Object> details = Map.of("driver", d.name(), "paper", paper, "expires", DATE.format(first),
                    "trips", trips);
            audit.record("driver.papers-expiring", "Driver", d.id(), companyId, null, details);
            alerts.waitingFor(companyId, Permission.TRIP_MANAGE, "alert.driver-papers-expiring", details);
        }
        return due.size();
    }
}
