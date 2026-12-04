package com.transithub.operations.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
import com.transithub.identity.CompanyContact;
import com.transithub.identity.Permission;
import com.transithub.identity.Role;
import com.transithub.identity.StaffDirectory;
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
 *   <li>A trip leaves only with a bus and a driver (R4-2); neither can be on two trips at once
 *       (R4-3), and a driver's licence and PSV permit must cover the trip (R4-4).</li>
 *   <li>A conductor (a staff member with the Conductor role) may be put on a trip; with the
 *       driver that is the trip's crew. Optional, and never on two trips at once either.</li>
 *   <li>Cancelling a trip tells ticketing, which notifies the passengers (R2-12).</li>
 * </ul>
 */
@Service
@Transactional
class TripService {

    static final int HORIZON_DAYS = 30;
    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    /** R4-3: time a bus and driver need between arriving and the next departure. */
    static final int TURNAROUND_MINUTES = 60;

    record Timetable(UUID id, UUID routeId, String routeName, LocalTime departureTime, List<String> days,
                     UUID busTypeId, String busTypeName, LocalDate validFrom, @Nullable LocalDate validUntil,
                     boolean active, long version) {
    }

    /**
     * One trip. {@code notReady} says, in plain words, what still stops a scheduled trip from
     * leaving (no bus, no driver, the driver's papers run out first); empty when it may leave.
     */
    record TripSummary(UUID id, UUID routeId, String routeName, LocalDate serviceDate, Instant departureAt,
                       Instant arrivalAt, String status, String busTypeName, int seatCount, @Nullable UUID busId,
                       @Nullable String busRegistration, @Nullable UUID driverId, @Nullable String driverName,
                       boolean extra, @Nullable String cancelReason, long version, int ticketsSold,
                       boolean departureRecordedBySystem, List<String> notReady, @Nullable String driverPhone,
                       @Nullable UUID conductorId, @Nullable String conductorName, @Nullable String conductorPhone) {

        TripSummary withTicketsSold(int sold) {
            return new TripSummary(id, routeId, routeName, serviceDate, departureAt, arrivalAt, status, busTypeName,
                    seatCount, busId, busRegistration, driverId, driverName, extra, cancelReason, version, sold,
                    departureRecordedBySystem, notReady, driverPhone, conductorId, conductorName, conductorPhone);
        }
    }

    record Ended(Timetable timetable, int tripsCancelled, int tripsKeptWithTickets) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final Clock clock;
    private final List<TripTickets> tickets;
    private final StaffDirectory staff;

    TripService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, Clock clock,
                List<TripTickets> tickets, StaffDirectory staff) {
        this.staff = staff;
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
                       bt.name AS type_name, bt.seat_count, t.bus_id, b.registration_number, b.active AS bus_active,
                       t.driver_id, d.full_name AS driver_name, d.active AS driver_active, d.licence_expires_on,
                       d.psv_expires_on, d.phone AS driver_phone, t.conductor_id, cu.display_name AS conductor_name,
                       cu.phone AS conductor_phone, t.timetable_id, t.cancel_reason, t.version, t.departure_recorded_by_system,
                       (SELECT max(rs.minutes_from_start) FROM route_stop rs WHERE rs.route_id = t.route_id) AS minutes
                  FROM trip t JOIN route r ON r.id = t.route_id JOIN bus_type bt ON bt.id = t.bus_type_id
                  LEFT JOIN bus b ON b.id = t.bus_id
                  LEFT JOIN driver d ON d.id = t.driver_id
                  LEFT JOIN user_account cu ON cu.id = t.conductor_id
                 WHERE t.service_date BETWEEN :from AND :to
                   AND (CAST(:route AS UUID) IS NULL OR t.route_id = :route)
                 ORDER BY t.departure_at, lower(r.name)
                """)
                .param("from", from).param("to", to).param("route", routeId)
                .query((rs, n) -> {
                    Instant departureAt = rs.getTimestamp("departure_at").toInstant();
                    Instant arrivalAt = departureAt.plus(Duration.ofMinutes(rs.getInt("minutes")));
                    String status = rs.getString("status");
                    UUID busId = rs.getObject("bus_id", UUID.class);
                    UUID driverId = rs.getObject("driver_id", UUID.class);
                    List<String> notReady = "SCHEDULED".equals(status)
                            ? notReady(busId != null, busId == null || rs.getBoolean("bus_active"), driverId != null,
                                    driverId == null || rs.getBoolean("driver_active"),
                                    rs.getObject("licence_expires_on", LocalDate.class),
                                    rs.getObject("psv_expires_on", LocalDate.class), arrivalAt)
                            : List.of();
                    return new TripSummary(rs.getObject("id", UUID.class), rs.getObject("route_id", UUID.class),
                            rs.getString("route_name"), rs.getObject("service_date", LocalDate.class), departureAt,
                            arrivalAt, status, rs.getString("type_name"), rs.getInt("seat_count"), busId,
                            rs.getString("registration_number"), driverId, rs.getString("driver_name"),
                            rs.getObject("timetable_id") == null, rs.getString("cancel_reason"), rs.getLong("version"), 0,
                            rs.getBoolean("departure_recorded_by_system"), notReady, rs.getString("driver_phone"),
                            rs.getObject("conductor_id", UUID.class), rs.getString("conductor_name"),
                            rs.getString("conductor_phone"));
                })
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
        // R4-3: the bus row is held until commit, so a second manager putting it elsewhere waits and sees this trip.
        jdbc.sql("SELECT id FROM bus WHERE id = :id FOR UPDATE").param("id", busId).query(UUID.class).single();
        clash("bus_id", busId, trip).ifPresent(other -> {
            throw new NetworkService.NetworkRuleException("Bus " + bus.registration() + " is on " + other + ".");
        });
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

    /**
     * R4-1..R4-4: who drives the trip. The driver must be on the company's list, have a driving
     * licence and PSV permit valid on the day the trip arrives, and not be driving another trip
     * then (with {@value #TURNAROUND_MINUTES} minutes to turn round between trips).
     */
    TripSummary assignDriver(UUID tripId, long version, UUID driverId) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        lockTrip(tripId);
        TripSummary trip = trip(tripId);
        requireScheduled(trip);
        record DriverRow(String name, boolean active, LocalDate licence, LocalDate psv) {
        }
        // Held until commit (R4-3): a second manager putting this driver on another trip waits and sees this one.
        DriverRow driver = jdbc.sql("""
                SELECT full_name, active, licence_expires_on, psv_expires_on FROM driver WHERE id = :id FOR UPDATE
                """).param("id", driverId)
                .query((rs, n) -> new DriverRow(rs.getString("full_name"), rs.getBoolean("active"),
                        rs.getObject("licence_expires_on", LocalDate.class), rs.getObject("psv_expires_on", LocalDate.class)))
                .optional().orElseThrow(() -> new NetworkService.NetworkRuleException("Unknown driver."));
        if (!driver.active()) {
            throw new NetworkService.NetworkRuleException(driver.name() + " is no longer on your list of drivers.");
        }
        papersProblem(driver.licence(), driver.psv(), trip.arrivalAt()).ifPresent(problem -> {
            throw new NetworkService.NetworkRuleException(driver.name() + "'s " + problem + ", before this trip arrives.");
        });
        clash("driver_id", driverId, trip).ifPresent(other -> {
            throw new NetworkService.NetworkRuleException(driver.name() + " is driving " + other + ".");
        });
        int updated = jdbc.sql("""
                UPDATE trip SET driver_id = :driver, updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("driver", driverId).param("now", now()).param("id", tripId).param("version", version).update();
        requireUpdated(updated);
        audit.record("trip.driver-assigned", "Trip", tripId, companyId, null, Map.of("driver", driver.name()));
        return trip(tripId);
    }

    /**
     * Who works the trip with the driver: a conductor, that is a staff member who currently holds
     * the Conductor role in this company, and who isn't on another trip on the road at the same
     * time (with {@value #TURNAROUND_MINUTES} minutes to turn round).
     */
    TripSummary assignConductor(UUID tripId, long version, UUID conductorId) {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        lockTrip(tripId);
        TripSummary trip = trip(tripId);
        requireScheduled(trip);
        CompanyContact conductor = staff.companyMemberWithRole(conductorId, companyId, Role.CONDUCTOR)
                .orElseThrow(() -> new NetworkService.NetworkRuleException(
                        "This person is not one of your conductors. Give them the Conductor role under Your staff first."));
        // Held until commit, as for drivers (R4-3): a second manager putting this conductor on another trip waits.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:key))").param("key", "conductor:" + conductorId)
                .query((rs, n) -> 1).single();
        clash("conductor_id", conductorId, trip).ifPresent(other -> {
            throw new NetworkService.NetworkRuleException(conductor.displayName() + " is working " + other + ".");
        });
        int updated = jdbc.sql("""
                UPDATE trip SET conductor_id = :conductor, updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("conductor", conductorId).param("now", now()).param("id", tripId).param("version", version).update();
        requireUpdated(updated);
        audit.record("trip.conductor-assigned", "Trip", tripId, companyId, null, Map.of("conductor", conductor.displayName()));
        return trip(tripId);
    }

    /** The company's conductors, with how many trips to come each is on, for choosing a trip's crew. */
    @Transactional(readOnly = true)
    List<Conductor> conductors() {
        UUID companyId = authorization.requireInCompany(Permission.TRIP_MANAGE);
        Map<UUID, Integer> upcoming = new java.util.HashMap<>();
        jdbc.sql("SELECT conductor_id, count(*) AS n FROM trip WHERE status = 'SCHEDULED' AND conductor_id IS NOT NULL GROUP BY conductor_id")
                .query((rs, n) -> upcoming.put(rs.getObject("conductor_id", UUID.class), rs.getInt("n"))).list();
        return staff.companyMembersWithRole(companyId, Role.CONDUCTOR).stream()
                .map(c -> new Conductor(c.id(), c.displayName(), c.phone(), upcoming.getOrDefault(c.id(), 0)))
                .toList();
    }

    record Conductor(UUID id, String name, @Nullable String phone, int upcomingTrips) {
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
        if (!trip.notReady().isEmpty()) {   // R4-2
            throw new NetworkService.NetworkRuleException("This trip can't leave yet: " + String.join("; ", trip.notReady())
                    + ". " + (authorization.has(Permission.TRIP_MANAGE) ? "Put them right on Timetable and trips."
                            : "Ask your operations manager to put it right."));
        }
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
     * company's scope, as the system (no signed-in user). A trip with no bus or driver can't
     * have left (R4-2): it stays Scheduled, on the overview, for the manager to sort out.
     */
    int departForgottenTrips(UUID companyId, int afterMinutes) {
        List<UUID> due = jdbc.sql("""
                SELECT id FROM trip WHERE status = 'SCHEDULED' AND departure_at <= :cutoff
                   AND bus_id IS NOT NULL AND driver_id IS NOT NULL
                 ORDER BY departure_at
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

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    /** What still stops a scheduled trip from leaving, in plain words (R4-2, R4-4). */
    static List<String> notReady(boolean hasBus, boolean busOnRoad, boolean hasDriver, boolean driverOnList,
                                 @Nullable LocalDate licence, @Nullable LocalDate psv, Instant arrivalAt) {
        List<String> problems = new java.util.ArrayList<>();
        if (!hasBus && !hasDriver) {
            problems.add("needs a bus and a driver");
        } else if (!hasBus) {
            problems.add("needs a bus");
        } else if (!hasDriver) {
            problems.add("needs a driver");
        }
        if (hasBus && !busOnRoad) {
            problems.add("the bus is off the road");
        }
        if (hasDriver && !driverOnList) {
            problems.add("the driver is no longer on your list");
        }
        if (hasDriver && licence != null && psv != null) {
            papersProblem(licence, psv, arrivalAt).ifPresent(p -> problems.add("the driver's " + p));
        }
        return List.copyOf(problems);
    }

    /** R4-4: a driving licence and PSV permit must still be valid on the day the trip arrives. */
    static java.util.Optional<String> papersProblem(LocalDate licence, LocalDate psv, Instant arrivalAt) {
        LocalDate arrives = arrivalAt.atZone(ZAMBIA).toLocalDate();
        if (licence.isBefore(arrives)) {
            return java.util.Optional.of("driving licence expires on " + DATE.format(licence));
        }
        if (psv.isBefore(arrives)) {
            return java.util.Optional.of("PSV permit expires on " + DATE.format(psv));
        }
        return java.util.Optional.empty();
    }

    /**
     * R4-3: another trip, not cancelled, that has this bus or driver while this trip is on the
     * road, counting {@value #TURNAROUND_MINUTES} minutes after each arrival to turn round. Said
     * in plain words, for example "the 06:00 Lusaka-Livingstone on Fri 4 Dec, until about 13:00".
     */
    private java.util.Optional<String> clash(String column, UUID who, TripSummary trip) {
        record Other(String route, Instant departs, Instant arrives) {
        }
        return jdbc.sql("""
                SELECT r.name, o.departure_at,
                       o.departure_at + make_interval(mins => (SELECT max(rs.minutes_from_start) FROM route_stop rs
                                                                WHERE rs.route_id = o.route_id)) AS arrives
                  FROM trip o JOIN route r ON r.id = o.route_id
                 WHERE o.%s = :who AND o.id <> :trip AND o.status <> 'CANCELLED'
                   AND o.departure_at < :until
                   AND o.departure_at + make_interval(mins => (SELECT max(rs.minutes_from_start) FROM route_stop rs
                                                                WHERE rs.route_id = o.route_id) + :turnaround) > :from
                 ORDER BY o.departure_at LIMIT 1
                """.formatted(column))
                .param("who", who).param("trip", trip.id())
                .param("from", Timestamp.from(trip.departureAt()))
                .param("until", Timestamp.from(trip.arrivalAt().plus(Duration.ofMinutes(TURNAROUND_MINUTES))))
                .param("turnaround", TURNAROUND_MINUTES)
                .query((rs, n) -> new Other(rs.getString("name"), rs.getTimestamp("departure_at").toInstant(),
                        rs.getTimestamp("arrives").toInstant()))
                .optional()
                .map(o -> "the " + TIME.format(o.departs().atZone(ZAMBIA)) + " " + o.route() + " on "
                        + DAY.format(o.departs().atZone(ZAMBIA)) + ", until about " + TIME.format(o.arrives().atZone(ZAMBIA))
                        + " (plus " + TURNAROUND_MINUTES + " minutes to turn round)");
    }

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
