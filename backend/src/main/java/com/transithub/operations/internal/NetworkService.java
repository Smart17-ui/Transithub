package com.transithub.operations.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
 * A company's network and fleet (Release 2 §5.2, AC-R2-NET-01..03): stops, routes, bus
 * types with seat layouts, buses and ticket offices. Reading needs {@code network.view};
 * changes need {@code network.manage}. Everything is the signed-in user's own company's:
 * row-level security refuses any other.
 */
@Service
@Transactional
class NetworkService {

    /** A rule about the network was broken; the message says which (HTTP 422). */
    static class NetworkRuleException extends RuntimeException {
        NetworkRuleException(String message) {
            super(message);
        }
    }

    record Stop(UUID id, String name, String town, boolean active, long version) {
    }

    record RouteStop(int position, UUID stopId, String stopName, String town, int minutesFromStart) {
    }

    record Route(UUID id, String name, boolean active, boolean requiresPassengerId, long version, List<RouteStop> stops) {
    }

    record BusType(UUID id, String name, int seatRows, String seatColumns, int seatCount, boolean active) {
    }

    record Bus(UUID id, String registrationNumber, UUID busTypeId, String busTypeName, int seatCount, boolean active,
               long version) {
    }

    record Office(UUID id, String name, UUID stopId, String stopName, boolean active, long version) {
    }

    record NewRouteStop(UUID stopId, int minutesFromStart) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final Clock clock;
    private final List<TripTickets> tickets;

    NetworkService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, Clock clock,
                   List<TripTickets> tickets) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.clock = clock;
        this.tickets = tickets;
    }

    // --- stops -----------------------------------------------------------------

    @Transactional(readOnly = true)
    List<Stop> stops() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("SELECT id, name, town, active, version FROM stop ORDER BY active DESC, lower(name)")
                .query((rs, n) -> new Stop(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("town"),
                        rs.getBoolean("active"), rs.getLong("version")))
                .list();
    }

    Stop createStop(String name, String town) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO stop (id, company_id, name, town, created_at, updated_at)
                VALUES (:id, :c, :name, :town, :now, :now)
                """)
                .param("id", id).param("c", companyId).param("name", name.strip()).param("town", town.strip())
                .param("now", now()).update();
        audit.record("network.stop-created", "Stop", id, companyId, null, Map.of("name", name.strip()));
        return stop(id);
    }

    Stop updateStop(UUID id, long version, String name, String town, boolean active) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        Stop before = stop(id);
        if (!active && before.active() && inActiveRoute(id)) {
            throw new NetworkRuleException("This stop is on an active route. Retire the route first.");
        }
        int updated = jdbc.sql("""
                UPDATE stop SET name = :name, town = :town, active = :active, updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("name", name.strip()).param("town", town.strip()).param("active", active).param("now", now())
                .param("id", id).param("version", version).update();
        requireUpdated(updated);
        audit.record("network.stop-updated", "Stop", id, companyId, null,
                Map.of("name", name.strip(), "active", active));
        return stop(id);
    }

    // --- routes ----------------------------------------------------------------

    @Transactional(readOnly = true)
    List<Route> routes() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        record Row(UUID id, String name, boolean active, boolean idRequired, long version, int position, UUID stopId,
                   String stopName, String town, int minutes) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT r.id, r.name, r.active, r.requires_passenger_id, r.version, rs.position, rs.stop_id, s.name AS stop_name, s.town,
                       rs.minutes_from_start
                  FROM route r JOIN route_stop rs ON rs.route_id = r.id JOIN stop s ON s.id = rs.stop_id
                 ORDER BY r.active DESC, lower(r.name), r.id, rs.position
                """)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("name"), rs.getBoolean("active"),
                        rs.getBoolean("requires_passenger_id"), rs.getLong("version"), rs.getInt("position"), rs.getObject("stop_id", UUID.class),
                        rs.getString("stop_name"), rs.getString("town"), rs.getInt("minutes_from_start")))
                .list();
        Map<UUID, Route> byId = new LinkedHashMap<>();
        for (Row row : rows) {
            byId.computeIfAbsent(row.id(), id -> new Route(id, row.name(), row.active(), row.idRequired(), row.version(),
                            new ArrayList<>()))
                    .stops().add(new RouteStop(row.position(), row.stopId(), row.stopName(), row.town(), row.minutes()));
        }
        return List.copyOf(byId.values());
    }

    /**
     * AC-R2-NET-01: at least two different active stops, the first at minute 0, minutes
     * strictly increasing. A route's stops never change afterwards (tickets refer to them).
     */
    Route createRoute(String name, List<NewRouteStop> stops) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        if (stops.size() < 2) {
            throw new NetworkRuleException("A route needs at least two stops.");
        }
        if (stops.getFirst().minutesFromStart() != 0) {
            throw new NetworkRuleException("The first stop is the departure: its time from departure is 0 minutes.");
        }
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < stops.size(); i++) {
            NewRouteStop s = stops.get(i);
            if (!seen.add(s.stopId())) {
                throw new NetworkRuleException("Each stop can appear only once on a route.");
            }
            if (i > 0 && s.minutesFromStart() <= stops.get(i - 1).minutesFromStart()) {
                throw new NetworkRuleException("Each stop must come later than the one before it.");
            }
            Boolean active = jdbc.sql("SELECT active FROM stop WHERE id = :id").param("id", s.stopId())
                    .query(Boolean.class).optional().orElseThrow(() -> new NetworkRuleException("Unknown stop."));
            if (!active) {
                throw new NetworkRuleException("A retired stop can't be used on a new route.");
            }
        }
        UUID id = UuidV7.generate();
        Timestamp now = now();
        jdbc.sql("INSERT INTO route (id, company_id, name, created_at, updated_at) VALUES (:id, :c, :name, :now, :now)")
                .param("id", id).param("c", companyId).param("name", name.strip()).param("now", now).update();
        for (int i = 0; i < stops.size(); i++) {
            jdbc.sql("""
                    INSERT INTO route_stop (route_id, position, company_id, stop_id, minutes_from_start)
                    VALUES (:route, :position, :c, :stop, :minutes)
                    """)
                    .param("route", id).param("position", i).param("c", companyId)
                    .param("stop", stops.get(i).stopId()).param("minutes", stops.get(i).minutesFromStart()).update();
        }
        audit.record("network.route-created", "Route", id, companyId, null,
                Map.of("name", name.strip(), "stops", stops.size()));
        return route(id);
    }

    /** Retired routes can't get new timetables or trips; existing trips are unaffected. */
    Route setRouteActive(UUID id, long version, boolean active) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        int updated = jdbc.sql("""
                UPDATE route SET active = :active, updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("active", active).param("now", now()).param("id", id).param("version", version).update();
        requireUpdated(updated);
        audit.record(active ? "network.route-reactivated" : "network.route-retired", "Route", id, companyId, null, null);
        return route(id);
    }

    /** Whether passengers on this route must give an NRC or passport number (company decides, R-15). */
    Route setPassengerIdRequired(UUID id, long version, boolean required) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        int updated = jdbc.sql("""
                UPDATE route SET requires_passenger_id = :required, updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("required", required).param("now", now()).param("id", id).param("version", version).update();
        requireUpdated(updated);
        audit.record("network.route-passenger-id", "Route", id, companyId, null, Map.of("required", required));
        return route(id);
    }

    // --- bus types and buses ---------------------------------------------------

    @Transactional(readOnly = true)
    List<BusType> busTypes() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("SELECT id, name, seat_rows, seat_columns, seat_count, active FROM bus_type ORDER BY lower(name)")
                .query((rs, n) -> new BusType(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("seat_rows"),
                        rs.getString("seat_columns"), rs.getInt("seat_count"), rs.getBoolean("active")))
                .list();
    }

    /** AC-R2-NET-02: e.g. 15 rows of "AB-CD" (2+2) = 60 numbered seats. */
    BusType createBusType(String name, int seatRows, String seatColumns) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        String columns = SeatLayout.normalise(seatColumns);
        int seats = SeatLayout.seatCount(seatRows, columns);
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO bus_type (id, company_id, name, seat_rows, seat_columns, seat_count, created_at)
                VALUES (:id, :c, :name, :rows, :columns, :count, :now)
                """)
                .param("id", id).param("c", companyId).param("name", name.strip()).param("rows", seatRows)
                .param("columns", columns).param("count", seats).param("now", now()).update();
        audit.record("network.bus-type-created", "BusType", id, companyId, null,
                Map.of("name", name.strip(), "seats", seats));
        return busTypes().stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
    }

    @Transactional(readOnly = true)
    List<Bus> buses() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("""
                SELECT b.id, b.registration_number, b.bus_type_id, t.name AS type_name, t.seat_count, b.active, b.version
                  FROM bus b JOIN bus_type t ON t.id = b.bus_type_id
                 ORDER BY b.active DESC, b.registration_number
                """)
                .query((rs, n) -> new Bus(rs.getObject("id", UUID.class), rs.getString("registration_number"),
                        rs.getObject("bus_type_id", UUID.class), rs.getString("type_name"), rs.getInt("seat_count"),
                        rs.getBoolean("active"), rs.getLong("version")))
                .list();
    }

    Bus createBus(String registrationNumber, UUID busTypeId) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        requireBusType(busTypeId);
        UUID id = UuidV7.generate();
        String registration = normaliseRegistration(registrationNumber);
        jdbc.sql("""
                INSERT INTO bus (id, company_id, registration_number, bus_type_id, created_at, updated_at)
                VALUES (:id, :c, :reg, :type, :now, :now)
                """)
                .param("id", id).param("c", companyId).param("reg", registration).param("type", busTypeId)
                .param("now", now()).update();
        audit.record("network.bus-added", "Bus", id, companyId, null, Map.of("registrationNumber", registration));
        return bus(id);
    }

    Bus updateBus(UUID id, long version, UUID busTypeId, boolean active) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        requireBusType(busTypeId);
        UUID oldType = jdbc.sql("SELECT bus_type_id FROM bus WHERE id = :id").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> new NetworkRuleException("Unknown bus."));
        if (!oldType.equals(busTypeId)) {
            moveScheduledTripsToType(id, busTypeId);
        }
        int updated = jdbc.sql("""
                UPDATE bus SET bus_type_id = :type, active = :active, updated_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("type", busTypeId).param("active", active).param("now", now()).param("id", id)
                .param("version", version).update();
        requireUpdated(updated);
        audit.record("network.bus-updated", "Bus", id, companyId, null, Map.of("active", active));
        return bus(id);
    }

    // --- ticket offices --------------------------------------------------------

    @Transactional(readOnly = true)
    List<Office> offices() {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return jdbc.sql("""
                SELECT o.id, o.name, o.stop_id, s.name AS stop_name, o.active, o.version
                  FROM ticket_office o JOIN stop s ON s.id = o.stop_id
                 ORDER BY o.active DESC, lower(o.name)
                """)
                .query((rs, n) -> new Office(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getObject("stop_id", UUID.class), rs.getString("stop_name"), rs.getBoolean("active"),
                        rs.getLong("version")))
                .list();
    }

    Office createOffice(String name, UUID stopId) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        stop(stopId);
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO ticket_office (id, company_id, name, stop_id, created_at, updated_at)
                VALUES (:id, :c, :name, :stop, :now, :now)
                """)
                .param("id", id).param("c", companyId).param("name", name.strip()).param("stop", stopId)
                .param("now", now()).update();
        audit.record("network.office-created", "TicketOffice", id, companyId, null, Map.of("name", name.strip()));
        return office(id);
    }

    Office updateOffice(UUID id, long version, String name, UUID stopId, boolean active) {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_MANAGE);
        stop(stopId);
        int updated = jdbc.sql("""
                UPDATE ticket_office SET name = :name, stop_id = :stop, active = :active, updated_at = :now,
                       version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("name", name.strip()).param("stop", stopId).param("active", active).param("now", now())
                .param("id", id).param("version", version).update();
        requireUpdated(updated);
        audit.record("network.office-updated", "TicketOffice", id, companyId, null, Map.of("active", active));
        return office(id);
    }

    // --- helpers ---------------------------------------------------------------

    private Stop stop(UUID id) {
        return jdbc.sql("SELECT id, name, town, active, version FROM stop WHERE id = :id").param("id", id)
                .query((rs, n) -> new Stop(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("town"),
                        rs.getBoolean("active"), rs.getLong("version")))
                .optional().orElseThrow(() -> new NetworkRuleException("Unknown stop."));
    }

    private Route route(UUID id) {
        return routes().stream().filter(r -> r.id().equals(id)).findFirst()
                .orElseThrow(() -> new NetworkRuleException("Unknown route."));
    }

    private Bus bus(UUID id) {
        return buses().stream().filter(b -> b.id().equals(id)).findFirst()
                .orElseThrow(() -> new NetworkRuleException("Unknown bus."));
    }

    private Office office(UUID id) {
        return offices().stream().filter(o -> o.id().equals(id)).findFirst()
                .orElseThrow(() -> new NetworkRuleException("Unknown ticket office."));
    }

    /**
     * Release 2 A5: the bus's scheduled trips take its new seat layout, but only if every seat
     * already sold on them exists in it. The trips are locked first, so no sale on them
     * (which holds a shared lock on its trip) can slip in between the check and the change.
     */
    private void moveScheduledTripsToType(UUID busId, UUID busTypeId) {
        int seats = jdbc.sql("SELECT seat_count FROM bus_type WHERE id = :id").param("id", busTypeId)
                .query(Integer.class).single();
        record TripRow(UUID id, java.time.LocalDate day) {
        }
        List<TripRow> trips = jdbc.sql("""
                SELECT id, service_date FROM trip WHERE bus_id = :bus AND status = 'SCHEDULED' ORDER BY id FOR UPDATE
                """).param("bus", busId)
                .query((rs, n) -> new TripRow(rs.getObject("id", UUID.class), rs.getObject("service_date", java.time.LocalDate.class)))
                .list();
        for (TripRow trip : trips) {
            int highest = tickets.stream().mapToInt(t -> t.highestSeatInUse(trip.id())).max().orElse(0);
            if (highest > seats) {
                throw new NetworkRuleException("Seat " + highest + " is sold on this bus's trip of " + trip.day()
                        + ", but the new bus type has only " + seats + " seats. Put another bus on that trip first.");
            }
        }
        jdbc.sql("""
                UPDATE trip SET bus_type_id = :type, updated_at = :now, version = version + 1
                 WHERE bus_id = :bus AND status = 'SCHEDULED'
                """).param("type", busTypeId).param("now", now()).param("bus", busId).update();
    }

    private void requireBusType(UUID id) {
        Boolean active = jdbc.sql("SELECT active FROM bus_type WHERE id = :id").param("id", id).query(Boolean.class)
                .optional().orElseThrow(() -> new NetworkRuleException("Unknown bus type."));
        if (!active) {
            throw new NetworkRuleException("This bus type is retired.");
        }
    }

    private boolean inActiveRoute(UUID stopId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM route_stop rs JOIN route r ON r.id = rs.route_id
                                WHERE rs.stop_id = :id AND r.active)
                """).param("id", stopId).query(Boolean.class).single();
    }

    private static String normaliseRegistration(String registration) {
        return registration.strip().toUpperCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static void requireUpdated(int updated) {
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Changed by someone else, or not found.");
        }
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
