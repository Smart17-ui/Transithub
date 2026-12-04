package com.transithub.operations.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;

/**
 * The company's drivers (Release 4, R4-1): a record of each person who may drive its trips,
 * not a sign-in. Their driving licence and PSV permit expiry dates decide which trips they may
 * take (R4-4). Kept by whoever manages trips ({@code trip.manage}); never deleted, only taken
 * off the list, and only once they have no trips still to drive.
 */
@Service
@Transactional
class DriverService {

    /** Days ahead that papers running out are shown and alerted (R4-4). */
    static final int PAPERS_WARNING_DAYS = 14;

    record Driver(UUID id, String employeeNumber, String fullName, String phone, String licenceNumber,
                  String licenceClass, LocalDate licenceExpiresOn, LocalDate psvExpiresOn, boolean active,
                  int upcomingTrips, @Nullable String papersWarning, long version) {
    }

    record Details(String fullName, String phone, String licenceNumber, String licenceClass,
                   LocalDate licenceExpiresOn, LocalDate psvExpiresOn) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final Clock clock;

    DriverService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, Clock clock) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    List<Driver> drivers() {
        authorization.requireInCompany(Permission.TRIP_MANAGE);
        LocalDate today = today();
        return jdbc.sql("""
                SELECT d.id, d.employee_number, d.full_name, d.phone, d.licence_number, d.licence_class,
                       d.licence_expires_on, d.psv_expires_on, d.active, d.version,
                       (SELECT count(*) FROM trip t WHERE t.driver_id = d.id AND t.status = 'SCHEDULED') AS upcoming
                  FROM driver d
                 ORDER BY d.active DESC, lower(d.full_name)
                """)
                .query((rs, n) -> {
                    LocalDate licence = rs.getObject("licence_expires_on", LocalDate.class);
                    LocalDate psv = rs.getObject("psv_expires_on", LocalDate.class);
                    return new Driver(rs.getObject("id", UUID.class), rs.getString("employee_number"),
                            rs.getString("full_name"), rs.getString("phone"), rs.getString("licence_number"),
                            rs.getString("licence_class"), licence, psv, rs.getBoolean("active"), rs.getInt("upcoming"),
                            rs.getBoolean("active") ? papersWarning(licence, psv, today) : null, rs.getLong("version"));
                })
                .list();
    }

    Driver addDriver(String employeeNumber, Details d) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO driver (id, company_id, employee_number, full_name, phone, licence_number, licence_class,
                                    licence_expires_on, psv_expires_on, created_at, updated_at)
                VALUES (:id, :c, :number, :name, :phone, :licence, :class, :licenceExpires, :psvExpires, :now, :now)
                """)
                .param("id", id).param("c", companyId).param("number", employeeNumber.strip())
                .param("name", d.fullName().strip()).param("phone", d.phone().strip())
                .param("licence", d.licenceNumber().strip()).param("class", d.licenceClass().strip())
                .param("licenceExpires", d.licenceExpiresOn()).param("psvExpires", d.psvExpiresOn())
                .param("now", now()).update();
        audit.record("driver.added", "Driver", id, companyId, null,
                Map.of("name", d.fullName().strip(), "employeeNumber", employeeNumber.strip()));
        return driver(id);
    }

    /**
     * Changes a driver's details, or takes them off the list. A driver still on trips to come
     * can't be taken off: put someone else on those trips first. New expiry dates that fall
     * before a trip they are on show on that trip as a reason it can't leave.
     */
    Driver updateDriver(UUID id, long version, Details d, boolean active) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        if (!active) {
            int upcoming = jdbc.sql("SELECT count(*) FROM trip WHERE driver_id = :id AND status = 'SCHEDULED'")
                    .param("id", id).query(Integer.class).single();
            if (upcoming > 0) {
                throw new NetworkService.NetworkRuleException(d.fullName().strip() + " is on " + upcoming + " trip"
                        + (upcoming == 1 ? "" : "s") + " still to come. Put another driver on "
                        + (upcoming == 1 ? "it" : "them") + " first.");
            }
        }
        int updated = jdbc.sql("""
                UPDATE driver SET full_name = :name, phone = :phone, licence_number = :licence, licence_class = :class,
                       licence_expires_on = :licenceExpires, psv_expires_on = :psvExpires, active = :active,
                       updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("name", d.fullName().strip()).param("phone", d.phone().strip())
                .param("licence", d.licenceNumber().strip()).param("class", d.licenceClass().strip())
                .param("licenceExpires", d.licenceExpiresOn()).param("psvExpires", d.psvExpiresOn())
                .param("active", active).param("now", now()).param("id", id).param("version", version).update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Changed by someone else, or not found.");
        }
        audit.record(active ? "driver.updated" : "driver.removed", "Driver", id, companyId, null,
                Map.of("name", d.fullName().strip()));
        return driver(id);
    }

    /** "PSV permit expires on 10 Dec 2026", when either paper runs out within the warning period. */
    static @Nullable String papersWarning(LocalDate licence, LocalDate psv, LocalDate today) {
        LocalDate limit = today.plusDays(PAPERS_WARNING_DAYS);
        boolean licenceFirst = !licence.isAfter(psv);
        LocalDate first = licenceFirst ? licence : psv;
        if (first.isAfter(limit)) {
            return null;
        }
        String paper = licenceFirst ? "Driving licence" : "PSV permit";
        String when = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH).format(first);
        return paper + (first.isBefore(today) ? " expired on " : " expires on ") + when;
    }

    private Driver driver(UUID id) {
        return drivers().stream().filter(d -> d.id().equals(id)).findFirst()
                .orElseThrow(() -> new NetworkService.NetworkRuleException("Unknown driver."));
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(TripService.ZAMBIA));
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
