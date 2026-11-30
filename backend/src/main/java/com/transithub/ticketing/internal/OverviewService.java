package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;

/**
 * The company's day at a glance, for the workspace overview: today's trips and how full
 * they are, tickets sold, what is waiting for someone, and the last seven days of sales.
 * Money is shown only to people who may see sales ({@code sales.view}).
 */
@Service
@Transactional(readOnly = true)
class OverviewService {

    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    record Departure(UUID tripId, String routeName, Instant departureAt, @Nullable String busRegistration, int sold,
                     int seats) {
    }

    record Day(LocalDate date, int tickets, @Nullable BigDecimal takings) {
    }

    record Overview(LocalDate date, String companyName, String companyCode, int tripsToday, int tripsDeparted,
                    int tripsCancelled, int seatsSoldToday, int seatsToday, int ticketsSoldToday,
                    @Nullable BigDecimal cashToday, @Nullable BigDecimal mobileMoneyToday, int refundsToApprove,
                    int refundsToPay, int cashUpsToCheck, int shiftsOpen, int passengersToResolve,
                    int shiftsOverdue, int departuresNotRecorded,
                    List<Departure> nextDepartures, List<Day> lastSevenDays) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final Clock clock;

    OverviewService(JdbcClient jdbc, Authorization authorization, Clock clock) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.clock = clock;
    }

    Overview overview() {
        UUID companyId = authorization.requireInCompany(Permission.NETWORK_VIEW);
        boolean money = authorization.has(Permission.SALES_VIEW);
        LocalDate today = LocalDate.now(clock.withZone(ZAMBIA));
        Timestamp dayStart = Timestamp.from(today.atStartOfDay(ZAMBIA).toInstant());
        Timestamp dayEnd = Timestamp.from(today.plusDays(1).atStartOfDay(ZAMBIA).toInstant());

        record Company(String name, String code) {
        }
        Company company = jdbc.sql("SELECT legal_name, company_code FROM companies WHERE id = :c").param("c", companyId)
                .query((rs, n) -> new Company(rs.getString("legal_name"), rs.getString("company_code"))).single();

        record Trips(int total, int departed, int cancelled, int seats, int sold) {
        }
        Trips trips = jdbc.sql("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE t.status IN ('DEPARTED', 'COMPLETED')) AS departed,
                       count(*) FILTER (WHERE t.status = 'CANCELLED') AS cancelled,
                       coalesce(sum(bt.seat_count) FILTER (WHERE t.status <> 'CANCELLED'), 0) AS seats,
                       coalesce(sum((SELECT count(*) FROM ticket k WHERE k.trip_id = t.id AND k.status IN ('ISSUED', 'BOARDED', 'NO_SHOW')))
                                FILTER (WHERE t.status <> 'CANCELLED'), 0) AS sold
                  FROM trip t JOIN bus_type bt ON bt.id = t.bus_type_id
                 WHERE t.service_date = :today
                """).param("today", today)
                .query((rs, n) -> new Trips(rs.getInt("total"), rs.getInt("departed"), rs.getInt("cancelled"),
                        rs.getInt("seats"), rs.getInt("sold"))).single();

        record Sales(int tickets, long cash, long mobile) {
        }
        Sales sales = jdbc.sql("""
                SELECT count(*) AS tickets,
                       coalesce(sum(price_ngwee) FILTER (WHERE payment_method = 'CASH'), 0) AS cash,
                       coalesce(sum(price_ngwee) FILTER (WHERE payment_method IN ('MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY')), 0) AS mobile
                  FROM ticket WHERE sold_at >= :from AND sold_at < :to AND payment_method <> 'MOVED'
                """).param("from", dayStart).param("to", dayEnd)
                .query((rs, n) -> new Sales(rs.getInt("tickets"), rs.getLong("cash"), rs.getLong("mobile"))).single();

        int toApprove = count("SELECT count(*) FROM refund WHERE status = 'REQUESTED'");
        int toPay = count("SELECT count(*) FROM refund WHERE status = 'APPROVED'");
        int cashUps = count("SELECT count(*) FROM sales_shift WHERE status = 'CLOSING'");
        int open = count("SELECT count(*) FROM sales_shift WHERE status = 'OPEN'");
        int overdue = count("SELECT count(*) FROM sales_shift WHERE status = 'OPEN' AND opened_at < now() - interval '12 hours'");
        int notRecorded = count("""
                SELECT count(*) FROM trip WHERE departure_recorded_by_system AND departed_at > now() - interval '24 hours'
                """);
        int toResolve = count("""
                SELECT count(*) FROM ticket k JOIN trip t ON t.id = k.trip_id WHERE k.status = 'ISSUED' AND t.status = 'CANCELLED'
                """);

        List<Departure> next = jdbc.sql("""
                SELECT t.id, r.name, t.departure_at, b.registration_number, bt.seat_count,
                       (SELECT count(*) FROM ticket k WHERE k.trip_id = t.id AND k.status IN ('ISSUED', 'BOARDED')) AS sold
                  FROM trip t JOIN route r ON r.id = t.route_id JOIN bus_type bt ON bt.id = t.bus_type_id
                  LEFT JOIN bus b ON b.id = t.bus_id
                 WHERE t.status = 'SCHEDULED' AND t.departure_at > :now
                 ORDER BY t.departure_at LIMIT 6
                """).param("now", Timestamp.from(clock.instant()))
                .query((rs, n) -> new Departure(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getTimestamp("departure_at").toInstant(), rs.getString("registration_number"),
                        rs.getInt("sold"), rs.getInt("seat_count")))
                .list();

        List<Day> week = jdbc.sql("""
                SELECT d.day, count(k.id) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings
                  FROM generate_series(CAST(:from AS DATE), CAST(:today AS DATE), interval '1 day') AS d(day)
                  LEFT JOIN ticket k ON (k.sold_at AT TIME ZONE 'Africa/Lusaka')::date = d.day::date
                                    AND k.payment_method <> 'MOVED'
                 GROUP BY d.day ORDER BY d.day
                """).param("from", today.minusDays(6)).param("today", today)
                .query((rs, n) -> new Day(rs.getTimestamp("day").toLocalDateTime().toLocalDate(), rs.getInt("tickets"),
                        money ? Kwacha.of(rs.getLong("takings")) : null))
                .list();

        return new Overview(today, company.name(), company.code(), trips.total(), trips.departed(), trips.cancelled(),
                trips.sold(), trips.seats(), sales.tickets(), money ? Kwacha.of(sales.cash()) : null,
                money ? Kwacha.of(sales.mobile()) : null, toApprove, toPay, cashUps, open, toResolve, overdue, notRecorded,
                next, week);
    }

    private int count(String sql) {
        return jdbc.sql(sql).query(Integer.class).single();
    }
}
