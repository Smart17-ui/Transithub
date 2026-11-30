package com.transithub.operations;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Trips as other modules need them (ticketing: selling, boarding): the route's stops in
 * order, the departure, the status and the seat layout. Read in the caller's scope, so
 * a company only ever finds its own trips (row-level security).
 */
@Component
public class TripDirectory {

    public record TripStop(int position, UUID stopId, String name, String town, int minutesFromStart) {
    }

    public record Trip(UUID id, UUID companyId, UUID routeId, String routeName, LocalDate serviceDate,
                       Instant departureAt, String status, UUID busTypeId, int seatRows, String seatColumns,
                       int seatCount, @Nullable String busRegistration, List<TripStop> stops) {

        public boolean scheduled() {
            return "SCHEDULED".equals(status);
        }

        public Optional<TripStop> stopAt(int position) {
            return stops.stream().filter(s -> s.position() == position).findFirst();
        }
    }

    private final JdbcClient jdbc;

    TripDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The trip, held with a shared lock until the caller's transaction ends: for issuing a
     * ticket on it. Sales don't block each other (the seat exclusion constraint settles
     * seats), but a trip change (cancelling, ending its timetable, changing the bus) waits
     * for them, and they wait for it. Needs a transaction.
     */
    public Optional<Trip> findForTicketing(UUID tripId) {
        boolean exists = jdbc.sql("SELECT id FROM trip WHERE id = :id FOR SHARE").param("id", tripId)
                .query(UUID.class).optional().isPresent();
        return exists ? find(tripId) : Optional.empty();
    }

    public Optional<Trip> find(UUID tripId) {
        record Head(UUID id, UUID companyId, UUID routeId, String routeName, LocalDate serviceDate, Instant departureAt,
                    String status, UUID busTypeId, int rows, String columns, int seats, @Nullable String bus) {
        }
        Optional<Head> head = jdbc.sql("""
                SELECT t.id, t.company_id, t.route_id, r.name AS route_name, t.service_date, t.departure_at, t.status,
                       t.bus_type_id, bt.seat_rows, bt.seat_columns, bt.seat_count, b.registration_number
                  FROM trip t JOIN route r ON r.id = t.route_id JOIN bus_type bt ON bt.id = t.bus_type_id
                  LEFT JOIN bus b ON b.id = t.bus_id
                 WHERE t.id = :id
                """)
                .param("id", tripId)
                .query((rs, n) -> new Head(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                        rs.getObject("route_id", UUID.class), rs.getString("route_name"),
                        rs.getObject("service_date", LocalDate.class), rs.getTimestamp("departure_at").toInstant(),
                        rs.getString("status"), rs.getObject("bus_type_id", UUID.class), rs.getInt("seat_rows"),
                        rs.getString("seat_columns"), rs.getInt("seat_count"), rs.getString("registration_number")))
                .optional();
        return head.map(h -> new Trip(h.id(), h.companyId(), h.routeId(), h.routeName(), h.serviceDate(),
                h.departureAt(), h.status(), h.busTypeId(), h.rows(), h.columns(), h.seats(), h.bus(),
                routeStops(h.routeId())));
    }

    public List<TripStop> routeStops(UUID routeId) {
        return jdbc.sql("""
                SELECT rs.position, rs.stop_id, s.name, s.town, rs.minutes_from_start
                  FROM route_stop rs JOIN stop s ON s.id = rs.stop_id
                 WHERE rs.route_id = :route ORDER BY rs.position
                """)
                .param("route", routeId)
                .query((rs, n) -> new TripStop(rs.getInt("position"), rs.getObject("stop_id", UUID.class),
                        rs.getString("name"), rs.getString("town"), rs.getInt("minutes_from_start")))
                .list();
    }
}
