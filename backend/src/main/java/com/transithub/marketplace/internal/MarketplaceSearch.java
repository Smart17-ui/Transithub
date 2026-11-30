package com.transithub.marketplace.internal;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Public trip search (spec §5.2, AC-R3-SRC-01/02). Reads only the marketplace read model
 * (ADR-0015), never a company's own tables, so it needs no sign-in and shows nothing private.
 */
@Service
@Transactional(readOnly = true)
class MarketplaceSearch {

    /** One way to make the passenger's journey: a trip, where they board and where they get off. */
    record Offer(UUID tripId, String companyName, String routeName,
                 int fromPosition, String fromStop, String fromTown, Instant departsAt,
                 int toPosition, String toStop, String toTown, Instant arrivesAt,
                 BigDecimal adultFare, @Nullable BigDecimal childFare, int freeSeats, int seatCount,
                 boolean requiresPassengerId, Instant onlineClosesAt) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    MarketplaceSearch(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Towns with at least one trip on sale, for the search form. */
    List<String> towns() {
        return jdbc.sql("""
                SELECT min(s.town) AS town FROM marketplace_trip_stop s
                  JOIN marketplace_trip t ON t.trip_id = s.trip_id
                 WHERE t.online_closes_at > :now
                 GROUP BY lower(s.town) ORDER BY 1
                """).param("now", Timestamp.from(clock.instant())).query(String.class).list();
    }

    /**
     * Trips that stop at {@code fromTown} and later at {@code toTown}, leaving {@code fromTown}
     * on {@code date} (Zambia time), still on sale online, cheapest stretch first by departure.
     * If a route stops twice in a town, the first stop there is used to board and the next
     * one after it in the destination town to get off.
     */
    List<Offer> search(String fromTown, String toTown, LocalDate date) {
        return jdbc.sql("""
                SELECT mt.trip_id, mt.company_name, mt.route_name, mt.seat_count, mt.requires_passenger_id, mt.online_closes_at,
                       f.position AS from_position, f.stop_name AS from_stop, f.town AS from_town,
                       mt.departure_at + make_interval(mins => f.minutes_from_start) AS departs_at,
                       ts.position AS to_position, ts.stop_name AS to_stop, ts.town AS to_town,
                       mt.departure_at + make_interval(mins => ts.minutes_from_start) AS arrives_at,
                       fare.adult_ngwee, fare.child_ngwee,
                       mt.seat_count - (SELECT count(DISTINCT u.seat_number) FROM marketplace_seat_use u
                                         WHERE u.trip_id = mt.trip_id
                                           AND int4range(u.from_position, u.to_position)
                                               && int4range(f.position, ts.position)) AS free_seats
                  FROM marketplace_trip mt
                  JOIN LATERAL (SELECT * FROM marketplace_trip_stop s
                                 WHERE s.trip_id = mt.trip_id AND lower(s.town) = lower(:from)
                                 ORDER BY s.position LIMIT 1) f ON true
                  JOIN LATERAL (SELECT * FROM marketplace_trip_stop s
                                 WHERE s.trip_id = mt.trip_id AND lower(s.town) = lower(:to) AND s.position > f.position
                                 ORDER BY s.position LIMIT 1) ts ON true
                  JOIN marketplace_fare fare ON fare.trip_id = mt.trip_id
                                            AND fare.from_position = f.position AND fare.to_position = ts.position
                 WHERE ((mt.departure_at + make_interval(mins => f.minutes_from_start)) AT TIME ZONE 'Africa/Lusaka')::date = :date
                   AND mt.online_closes_at > :now
                 ORDER BY departs_at, mt.company_name
                """)
                .param("from", fromTown.strip()).param("to", toTown.strip()).param("date", date)
                .param("now", Timestamp.from(clock.instant()))
                .query((rs, n) -> new Offer(rs.getObject("trip_id", UUID.class), rs.getString("company_name"),
                        rs.getString("route_name"), rs.getInt("from_position"), rs.getString("from_stop"),
                        rs.getString("from_town"), rs.getTimestamp("departs_at").toInstant(), rs.getInt("to_position"),
                        rs.getString("to_stop"), rs.getString("to_town"), rs.getTimestamp("arrives_at").toInstant(),
                        kwacha(rs.getLong("adult_ngwee")),
                        rs.getObject("child_ngwee") == null ? null : kwacha(rs.getLong("child_ngwee")),
                        Math.max(0, rs.getInt("free_seats")), rs.getInt("seat_count"), rs.getBoolean("requires_passenger_id"),
                        rs.getTimestamp("online_closes_at").toInstant()))
                .list();
    }

    private static BigDecimal kwacha(long ngwee) {
        return BigDecimal.valueOf(ngwee, 2);
    }
}
