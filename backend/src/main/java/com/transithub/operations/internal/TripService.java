package com.transithub.operations.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.operations.TripTickets;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;

/**
 * Timetables and trips (Release 2 §5.4, decision R2-4, assumption A5).
 *
 * <ul>
 *   <li>A timetable creates trips for the next {@value #HORIZON_DAYS} days; generating
 *       again never duplicates a trip (unique per timetable and day).</li>
 *   <li>Ending a timetable cancels its future trips that have no tickets; trips with
 *       tickets stay for the manager to handle (AC-R2-TRP-03).</li>
 *   <li>A bus can be assigned to a trip; its layout must still have every sold seat (A5).</li>
 *   <li>Cancelling a trip tells ticketing, which notifies the passengers (R2-12).</li>
 * </ul>
 */
@Service
@Transactional
class TripService {

    static final int HORIZON_DAYS = 30;
    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    record Timetable(UUID id, UUID routeId, String routeName, LocalTime departureTime, List<String> days,
                     UUID busTypeId, String busTypeName, LocalDate validFrom, @Nullable LocalDate validUntil,
                     boolean active, long version) {
    }

    record TripSummary(UUID id, UUID routeId, String routeName, LocalDate serviceDate, Instant departureAt,
                       String status, String busTypeName, int seatCount, @Nullable UUID busId,
                       @Nullable String busRegistration, boolean extra, @Nullable String cancelReason, long version,
                       int ticketsSold, boolean departureRecordedBySystem) {

        TripSummary withTicketsSold(int sold) {
            return new TripSummary(id, routeId, routeName, serviceDate, departureAt, status, busTypeName, seatCount, busId,
                    busRegistration, extra, cancelReason, version, sold, departureRecordedBySystem);
        }
    }

    record Ended(Timetable timetable, int tripsCancelled, int tripsKeptWithTickets) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final Clock clock;
    private final List<TripTickets> tickets;

    TripService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, Clock clock,
                List<TripTickets> tickets) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.clock = clock;
        this.tickets = tickets;
    }

    // --- timetables ------------------------------------------------------------

    @Transactional(readOnly = true)
    List<Timetable> timetables() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("""
                SELECT t.id, t.route_id, r.name AS route_name, t.departure_time, t.days_of_week, t.bus_type_id,
                       bt.name AS type_name, t.valid_from, t.valid_until, t.active, t.version
                  FROM timetable t JOIN route r ON r.id = t.route_id JOIN bus_type bt ON bt.id = t.bus_type_id
                 ORDER BY t.active DESC, lower(r.name), t.departure_time
                """)
                .query((rs, n) -> new Timetable(rs.getObject("id", UUID.class), rs.getObject("route_id", UUID.class),
                        rs.getString("route_name"), rs.getObject("departure_time", LocalTime.class),
                        List.of(rs.getString("days_of_week").split(",")), rs.getObject("bus_type_id", UUID.class),
                        rs.getString("type_name"), rs.getObject("valid_from", LocalDate.class),
                        rs.getObject("valid_until", LocalDate.class), rs.getBoolean("active"), rs.getLong("version")))
                .list();
    }

    Timetable createTimetable(UUID routeId, LocalTime departureTime, Set<DayOfWeek> days, UUID busTypeId,
                              LocalDate validFrom, @Nullable LocalDate validUntil) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        if (days.isEmpty()) {
            throw new NetworkService.NetworkRuleException("Choose at least one day of the week.");
        }
        if (validUntil != null && validUntil.isBefore(validFrom)) {
            throw new NetworkService.NetworkRuleException("The end date is before the start date.");
        }
        requireActive("route", routeId, "This route is retired.");
        requireActive("bus_type", busTypeId, "This bus type is retired.");
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO timetable (id, company_id, route_id, departure_time, days_of_week, bus_type_id,
                                       valid_from, valid_until, created_at, updated_at)
                VALUES (:id, :c, :route, :time, :days, :type, :from, :until, :now, :now)
                """)
                .param("id", id).param("c", companyId).param("route", routeId).param("time", departureTime)
                .param("days", dayCodes(days)).param("type", busTypeId).param("from", validFrom)
                .param("until", validUntil).param("now", now()).update();
        int created = generate(companyId, id);
        audit.record("trip.timetable-created", "Timetable", id, companyId, null,
                Map.of("departureTime", departureTime.toString(), "days", dayCodes(days), "tripsCreated", created));
        return timetable(id);
    }

    /** Stops the timetable from today; cancels its future trips that have no tickets. */
    Ended endTimetable(UUID id, long version) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        LocalDate today = today();
        int updated = jdbc.sql("""
                UPDATE timetable SET active = false, valid_until = GREATEST(valid_from, :today), updated_at = :now,
                       version = version + 1
                 WHERE id = :id AND version = :version AND active
                """)
                .param("today", today).param("now", now()).param("id", id).param("version", version).update();
        requireUpdated(updated);
        int cancelled = 0;
        int kept = 0;
        List<UUID> future = jdbc.sql("""
                SELECT id FROM trip WHERE timetable_id = :id AND status = 'SCHEDULED' AND departure_at > :now
                 ORDER BY id FOR UPDATE
                """).param("id", id).param("now", now()).query(UUID.class).list();
        for (UUID tripId : future) {
            if (tickets.stream().anyMatch(t -> t.hasLiveTickets(tripId))) {
                kept++;
            } else {
                markCancelled(tripId, "Timetable ended");
                cancelled++;
            }
        }
        audit.record("trip.timetable-ended", "Timetable", id, companyId, null,
                Map.of("tripsCancelled", cancelled, "tripsKeptWithTickets", kept));
        return new Ended(timetable(id), cancelled, kept);
    }

    /**
     * Creates the missing trips of the company's active timetables (or of one timetable)
     * from today to {@value #HORIZON_DAYS} days ahead. Departures already past are skipped.
     * Safe to run any number of times. Runs in the company's scope.
     */
    int generate(UUID companyId, @Nullable UUID timetableId) {
        LocalDate today = today();
        return jdbc.sql("""
                INSERT INTO trip (id, company_id, route_id, timetable_id, service_date, departure_at, bus_type_id,
                                  created_at, updated_at)
                SELECT uuidv7(), t.company_id, t.route_id, t.id, d.day,
                       (d.day + t.departure_time) AT TIME ZONE 'Africa/Lusaka', t.bus_type_id, now(), now()
                  FROM timetable t
                  JOIN route r ON r.id = t.route_id AND r.active
                  CROSS JOIN LATERAL (
                      SELECT g::date AS day
                        FROM generate_series(GREATEST(CAST(:today AS DATE), t.valid_from),
                                             LEAST(CAST(:today AS DATE) + :horizon,
                                                   COALESCE(t.valid_until, CAST(:today AS DATE) + :horizon)),
                                             interval '1 day') g) d
                 WHERE t.active AND t.company_id = :company
                   AND (CAST(:timetable AS UUID) IS NULL OR t.id = :timetable)
                   AND position(to_char(d.day, 'DY') IN t.days_of_week) > 0
                   AND (d.day + t.departure_time) AT TIME ZONE 'Africa/Lusaka' > now()
                ON CONFLICT (timetable_id, service_date) WHERE timetable_id IS NOT NULL DO NOTHING
                """)
                .param("today", today).param("horizon", HORIZON_DAYS).param("company", companyId)
                .param("timetable", timetableId)
                .update();
    }

    // --- trips -----------------------------------------------------------------

    @Transactional(readOnly = true)
    List<TripSummary> trips(LocalDate from, LocalDate to, @Nullable UUID routeId) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        List<TripSummary> found = jdbc.sql("""
                SELECT t.id, t.route_id, r.name AS route_name, t.service_date, t.departure_at, t.status,
                       bt.name AS type_name, bt.seat_count, t.bus_id, b.registration_number, t.timetable_id,
                       t.cancel_reason, t.version, t.departure_recorded_by_system
                  FROM trip t JOIN route r ON r.id = t.route_id JOIN bus_type bt ON bt.id = t.bus_type_id
                  LEFT JOIN bus b ON b.id = t.bus_id
                 WHERE t.service_date BETWEEN :from AND :to
                   AND (CAST(:route AS UUID) IS NULL OR t.route_id = :route)
                 ORDER BY t.departure_at, lower(r.name)
                """)
                .param("from", from).param("to", to).param("route", routeId)
                .query((rs, n) -> new TripSummary(rs.getObject("id", UUID.class), rs.getObject("route_id", UUID.class),
                        rs.getString("route_name"), rs.getObject("service_date", LocalDate.class),
                        rs.getTimestamp("departure_at").toInstant(), rs.getString("status"), rs.getString("type_name"),
                        rs.getInt("seat_count"), rs.getObject("bus_id", UUID.class), rs.getString("registration_number"),
                        rs.getObject("timetable_id") == null, rs.getString("cancel_reason"), rs.getLong("version"), 0,
                        rs.getBoolean("departure_recorded_by_system")))
                .list();
        java.util.Map<UUID, Integer> sold = new java.util.HashMap<>();
        List<UUID> ids = found.stream().map(TripSummary::id).toList();
        tickets.forEach(t -> t.liveTicketCounts(ids).forEach((trip, n) -> sold.merge(trip, n, Integer::sum)));
        return found.stream().map(t -> t.withTicketsSold(sold.getOrDefault(t.id(), 0))).toList();
    }

    TripSummary addExtraTrip(UUID routeId, LocalDateTime departure, UUID busTypeId) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        requireActive("route", routeId, "This route is retired.");
        requireActive("bus_type", busTypeId, "This bus type is retired.");
        Instant departureAt = departure.atZone(ZAMBIA).toInstant();
        if (!departureAt.isAfter(clock.instant())) {
            throw new NetworkService.NetworkRuleException("An extra trip must depart in the future.");
        }
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO trip (id, company_id, route_id, service_date, departure_at, bus_type_id, created_at, updated_at)
                VALUES (:id, :c, :route, :day, :at, :type, :now, :now)
                """)
                .param("id", id).param("c", companyId).param("route", routeId).param("day", departure.toLocalDate())
                .param("at", Timestamp.from(departureAt)).param("type", busTypeId).param("now", now()).update();
        audit.record("trip.extra-added", "Trip", id, companyId, null, Map.of("departureAt", departureAt.toString()));
        return trip(id);
    }

    /** A5: the bus's layout must still have every seat already sold on this trip. */
    TripSummary assignBus(UUID tripId, long version, UUID busId) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        lockTrip(tripId);
        TripSummary trip = trip(tripId);
        requireScheduled(trip);
        record BusRow(UUID typeId, int seats, boolean active, String registration) {
        }
        BusRow bus = jdbc.sql("""
                SELECT b.bus_type_id, t.seat_count, b.active, b.registration_number
                  FROM bus b JOIN bus_type t ON t.id = b.bus_type_id WHERE b.id = :id
                """).param("id", busId)
                .query((rs, n) -> new BusRow(rs.getObject("bus_type_id", UUID.class), rs.getInt("seat_count"),
                        rs.getBoolean("active"), rs.getString("registration_number")))
                .optional().orElseThrow(() -> new NetworkService.NetworkRuleException("Unknown bus."));
        if (!bus.active()) {
            throw new NetworkService.NetworkRuleException("This bus is off the road.");
        }
        int highest = tickets.stream().mapToInt(t -> t.highestSeatInUse(tripId)).max().orElse(0);
        if (highest > bus.seats()) {
            throw new NetworkService.NetworkRuleException("Seat " + highest + " is already sold, or being paid for online, on this trip, but "
                    + bus.registration() + " has only " + bus.seats() + " seats.");
        }
        int updated = jdbc.sql("""
                UPDATE trip SET bus_id = :bus, bus_type_id = :type, updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("bus", busId).param("type", bus.typeId()).param("now", now()).param("id", tripId)
                .param("version", version).update();
        requireUpdated(updated);
        audit.record("trip.bus-assigned", "Trip", tripId, companyId, null, Map.of("bus", bus.registration()));
        return trip(tripId);
    }

    /** R2-12: the company cancels a trip; ticketing notifies its passengers in the same transaction. */
    TripSummary cancelTrip(UUID tripId, long version, String reason) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        lockTrip(tripId);
        TripSummary trip = trip(tripId);
        requireScheduled(trip);
        if (trip.version() != version) {
            throw new OptimisticLockingFailureException("Trip changed by someone else.");
        }
        markCancelled(tripId, reason.strip());
        tickets.forEach(t -> t.tripCancelled(tripId, reason.strip()));
        audit.record("trip.cancelled", "Trip", tripId, companyId, reason.strip(), null);
        return trip(tripId);
    }

    /** The conductor or a manager marks the bus as departed; unboarded tickets become no-shows. */
    TripSummary depart(UUID tripId) {
        if (!authorization.has(Permission.BOARDING_MANAGE) && !authorization.has(Permission.TRIP_MANAGE)) {
            throw new org.springframework.security.access.AccessDeniedException("Conductors and managers mark departures.");
        }
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_VIEW);
        lockTrip(tripId);
        TripSummary trip = trip(tripId);
        requireScheduled(trip);
        jdbc.sql("""
                UPDATE trip SET status = 'DEPARTED', departed_at = :now, updated_at = :now, version = version + 1
                 WHERE id = :id AND status = 'SCHEDULED'
                """).param("now", now()).param("id", tripId).update();
        tickets.forEach(t -> t.tripDeparted(tripId));
        audit.record("trip.departed", "Trip", tripId, companyId, null, null);
        return trip(tripId);
    }

    /**
     * R2-13: trips still Scheduled {@code afterMinutes} after their departure time are marked
     * Departed by TransitHub, as if the conductor had pressed Depart: passengers not boarded
     * become no-shows. The trip records that the conductor didn't record it. Runs in the
     * company's scope, as the system (no signed-in user).
     */
    int departForgottenTrips(UUID companyId, int afterMinutes) {
        List<UUID> due = jdbc.sql("""
                SELECT id FROM trip WHERE status = 'SCHEDULED' AND departure_at <= :cutoff ORDER BY departure_at
                """).param("cutoff", java.sql.Timestamp.from(clock.instant().minus(java.time.Duration.ofMinutes(afterMinutes))))
                .query(UUID.class).list();
        int departed = 0;
        for (UUID tripId : due) {
            lockTrip(tripId);
            int updated = jdbc.sql("""
                    UPDATE trip SET status = 'DEPARTED', departed_at = :now, departure_recorded_by_system = true,
                           updated_at = :now, version = version + 1
                     WHERE id = :id AND status = 'SCHEDULED'
                    """).param("now", now()).param("id", tripId).update();
            if (updated == 1) {
                tickets.forEach(t -> t.tripDeparted(tripId));
                audit.record("trip.departed-automatically", "Trip", tripId, companyId,
                        "Departure not recorded by the conductor", Map.of("afterMinutes", afterMinutes));
                departed++;
            }
        }
        return departed;
    }

    // --- helpers ---------------------------------------------------------------

    /**
     * Locks the trip for a change to it (bus, cancellation, departure). Sales and moves hold
     * a shared lock on the trip (TripDirectory.findForTicketing) until they commit, so a
     * change waits for sales in flight and then sees their tickets, and a sale that starts
     * meanwhile waits and then sees the changed trip.
     */
    private void lockTrip(UUID tripId) {
        jdbc.sql("SELECT id FROM trip WHERE id = :id FOR UPDATE").param("id", tripId).query(UUID.class).optional()
                .orElseThrow(() -> new NetworkService.NetworkRuleException("Unknown trip."));
    }

    private void markCancelled(UUID tripId, String reason) {
        jdbc.sql("""
                UPDATE trip SET status = 'CANCELLED', cancel_reason = :reason, cancelled_at = :now, updated_at = :now,
                       version = version + 1
                 WHERE id = :id AND status = 'SCHEDULED'
                """).param("reason", reason).param("now", now()).param("id", tripId).update();
    }

    private TripSummary trip(UUID id) {
        return jdbc.sql("SELECT service_date FROM trip WHERE id = :id").param("id", id).query(LocalDate.class)
                .optional()
                .flatMap(day -> trips(day, day, null).stream().filter(t -> t.id().equals(id)).findFirst())
                .orElseThrow(() -> new NetworkService.NetworkRuleException("Unknown trip."));
    }

    private Timetable timetable(UUID id) {
        return timetables().stream().filter(t -> t.id().equals(id)).findFirst()
                .orElseThrow(() -> new NetworkService.NetworkRuleException("Unknown timetable."));
    }

    private static void requireScheduled(TripSummary trip) {
        if (!"SCHEDULED".equals(trip.status())) {
            throw new NetworkService.NetworkRuleException("This trip has already departed or been cancelled.");
        }
    }

    private void requireActive(String table, UUID id, String message) {
        Boolean active = jdbc.sql("SELECT active FROM " + table + " WHERE id = :id").param("id", id)
                .query(Boolean.class).optional()
                .orElseThrow(() -> new NetworkService.NetworkRuleException("Not found: " + table.replace('_', ' ') + "."));
        if (!active) {
            throw new NetworkService.NetworkRuleException(message);
        }
    }

    private static String dayCodes(Set<DayOfWeek> days) {
        return EnumSet.copyOf(days).stream()
                .map(d -> d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toUpperCase(Locale.ROOT))
                .collect(Collectors.joining(","));
    }

    private static void requireUpdated(int updated) {
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Changed by someone else, or not found.");
        }
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(ZAMBIA));
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
