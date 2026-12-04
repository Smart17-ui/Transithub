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
 * they are (in all and by route), tickets sold by channel, what is waiting for someone
 * (including trips that can't leave yet and drivers' papers running out), the next
 * departures with their bus and driver, and the last seven days of sales by channel.
 * Money is shown only to people who may see sales ({@code sales.view}).
 */
@Service
@Transactional(readOnly = true)
class OverviewService {

    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    /** {@code sold} counts seats (a seat sold for two stretches is one); {@code boarded} > 0: boarding has started. */
    record Departure(UUID tripId, String routeName, Instant departureAt, @Nullable String busRegistration,
                     @Nullable String driverName, @Nullable String conductorName, int sold, int boarded, int seats) {
    }

    /** Yesterday up to the same time of day, so today's figures compare like with like. */
    record SoFar(int tickets, @Nullable BigDecimal takings) {
    }

    record Day(LocalDate date, int tickets, int counterTickets, int onlineTickets, @Nullable BigDecimal takings) {
    }

    /** How full a route's trips are today (cancelled trips left out). */
    record RouteLoad(String routeName, int trips, int sold, int seats) {
    }

    /** Today's takings by channel and payment, and the commission on today's online tickets. */
    record Channels(int counterCashTickets, BigDecimal counterCash, int counterMobileTickets, BigDecimal counterMobile,
                    int onlineTickets, BigDecimal online, BigDecimal commission) {
    }

    record Overview(LocalDate date, String companyName, String companyCode, int tripsToday, int tripsDeparted,
                    int tripsCancelled, int seatsSoldToday, int seatsToday, int ticketsSoldToday,
                    @Nullable BigDecimal cashToday, @Nullable BigDecimal mobileMoneyToday, int refundsToApprove,
                    int refundsToPay, int cashUpsToCheck, int shiftsOpen, int passengersToResolve,
                    int shiftsOverdue, int departuresNotRecorded,
                    int tripsWithoutBus, int tripsWithoutDriver, int driversPapersExpiring, int paymentsUnresolved,
                    List<Departure> nextDepartures, List<Day> lastSevenDays, List<RouteLoad> routesToday,
                    @Nullable Channels channelsToday, SoFar yesterdaySoFar) {
    }

    /** How far ahead a trip with no bus or driver is flagged, and a driver's papers counted as running out. */
    static final int CREW_WARNING_DAYS = 7;
    static final int PAPERS_WARNING_DAYS = 30;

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
                       coalesce(sum((SELECT count(DISTINCT k.seat_number) FROM ticket k WHERE k.trip_id = t.id AND k.status IN ('ISSUED', 'BOARDED', 'NO_SHOW')))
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

        Timestamp yesterdayStart = Timestamp.from(today.minusDays(1).atStartOfDay(ZAMBIA).toInstant());
        Timestamp yesterdayNow = Timestamp.from(clock.instant().minus(java.time.Duration.ofDays(1)));
        SoFar yesterday = jdbc.sql("""
                SELECT count(*) AS tickets, coalesce(sum(price_ngwee), 0) AS takings
                  FROM ticket WHERE sold_at >= :from AND sold_at < :to AND payment_method <> 'MOVED'
                """).param("from", yesterdayStart).param("to", yesterdayNow)
                .query((rs, n) -> new SoFar(rs.getInt("tickets"), money ? Kwacha.of(rs.getLong("takings")) : null)).single();

        int toApprove = count("SELECT count(*) FROM refund WHERE status = 'REQUESTED'");
        int toPay = count("SELECT count(*) FROM refund WHERE status = 'APPROVED'");
        int cashUps = count("SELECT count(*) FROM sales_shift WHERE status = 'CLOSING'");
        int open = count("SELECT count(*) FROM sales_shift WHERE status = 'OPEN'");
        int overdue = count("SELECT count(*) FROM sales_shift WHERE status = 'OPEN' AND opened_at < now() - interval '12 hours'");
        int notRecorded = count("""
                SELECT count(*) FROM trip WHERE departure_recorded_by_system AND departed_at > now() - interval '24 hours'
                """);
        Timestamp now = Timestamp.from(clock.instant());
        Timestamp crewHorizon = Timestamp.from(clock.instant().plus(java.time.Duration.ofDays(CREW_WARNING_DAYS)));
        int withoutBus = jdbc.sql("""
                SELECT count(*) FROM trip WHERE status = 'SCHEDULED' AND bus_id IS NULL
                   AND departure_at > :now AND departure_at < :horizon
                """).param("now", now).param("horizon", crewHorizon).query(Integer.class).single();
        int withoutDriver = jdbc.sql("""
                SELECT count(*) FROM trip WHERE status = 'SCHEDULED' AND driver_id IS NULL
                   AND departure_at > :now AND departure_at < :horizon
                """).param("now", now).param("horizon", crewHorizon).query(Integer.class).single();
        int papers = jdbc.sql("""
                SELECT count(*) FROM driver WHERE active
                   AND (licence_expires_on < :limit OR psv_expires_on < :limit)
                """).param("limit", today.plusDays(PAPERS_WARNING_DAYS)).query(Integer.class).single();
        int unresolved = count("SELECT count(*) FROM payment WHERE status = 'UNRESOLVED'");
        int toResolve = count("""
                SELECT count(*) FROM ticket k JOIN trip t ON t.id = k.trip_id WHERE k.status = 'ISSUED' AND t.status = 'CANCELLED'
                """);

        List<Departure> next = jdbc.sql("""
                SELECT t.id, r.name, t.departure_at, b.registration_number, d.full_name AS driver_name,
                       cu.display_name AS conductor_name, bt.seat_count,
                       (SELECT count(DISTINCT k.seat_number) FROM ticket k WHERE k.trip_id = t.id AND k.status IN ('ISSUED', 'BOARDED')) AS sold,
                       (SELECT count(*) FROM ticket k WHERE k.trip_id = t.id AND k.status = 'BOARDED') AS boarded
                  FROM trip t JOIN route r ON r.id = t.route_id JOIN bus_type bt ON bt.id = t.bus_type_id
                  LEFT JOIN bus b ON b.id = t.bus_id
                  LEFT JOIN driver d ON d.id = t.driver_id
                  LEFT JOIN user_account cu ON cu.id = t.conductor_id
                 WHERE t.status = 'SCHEDULED' AND t.departure_at > :now
                 ORDER BY t.departure_at LIMIT 6
                """).param("now", now)
                .query((rs, n) -> new Departure(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getTimestamp("departure_at").toInstant(), rs.getString("registration_number"),
                        rs.getString("driver_name"), rs.getString("conductor_name"), rs.getInt("sold"), rs.getInt("boarded"),
                        rs.getInt("seat_count")))
                .list();

        List<Day> week = jdbc.sql("""
                SELECT d.day, count(k.id) AS tickets,
                       count(k.id) FILTER (WHERE k.channel = 'COUNTER') AS counter_tickets,
                       count(k.id) FILTER (WHERE k.channel = 'ONLINE') AS online_tickets,
                       coalesce(sum(k.price_ngwee), 0) AS takings
                  FROM generate_series(CAST(:from AS DATE), CAST(:today AS DATE), interval '1 day') AS d(day)
                  LEFT JOIN ticket k ON (k.sold_at AT TIME ZONE 'Africa/Lusaka')::date = d.day::date
                                    AND k.payment_method <> 'MOVED'
                 GROUP BY d.day ORDER BY d.day
                """).param("from", today.minusDays(6)).param("today", today)
                .query((rs, n) -> new Day(rs.getTimestamp("day").toLocalDateTime().toLocalDate(), rs.getInt("tickets"),
                        rs.getInt("counter_tickets"), rs.getInt("online_tickets"),
                        money ? Kwacha.of(rs.getLong("takings")) : null))
                .list();

        List<RouteLoad> routes = jdbc.sql("""
                SELECT r.name, count(*) AS trips, coalesce(sum(bt.seat_count), 0) AS seats,
                       coalesce(sum((SELECT count(DISTINCT k.seat_number) FROM ticket k WHERE k.trip_id = t.id AND k.status IN ('ISSUED', 'BOARDED', 'NO_SHOW'))), 0) AS sold
                  FROM trip t JOIN route r ON r.id = t.route_id JOIN bus_type bt ON bt.id = t.bus_type_id
                 WHERE t.service_date = :today AND t.status <> 'CANCELLED'
                 GROUP BY r.name ORDER BY r.name
                """).param("today", today)
                .query((rs, n) -> new RouteLoad(rs.getString("name"), rs.getInt("trips"), rs.getInt("sold"), rs.getInt("seats")))
                .list();

        Channels channels = !money ? null : jdbc.sql("""
                SELECT count(*) FILTER (WHERE channel = 'COUNTER' AND payment_method = 'CASH') AS cash_tickets,
                       coalesce(sum(price_ngwee) FILTER (WHERE channel = 'COUNTER' AND payment_method = 'CASH'), 0) AS cash,
                       count(*) FILTER (WHERE channel = 'COUNTER' AND payment_method <> 'CASH') AS mobile_tickets,
                       coalesce(sum(price_ngwee) FILTER (WHERE channel = 'COUNTER' AND payment_method <> 'CASH'), 0) AS mobile,
                       count(*) FILTER (WHERE channel = 'ONLINE') AS online_tickets,
                       coalesce(sum(price_ngwee) FILTER (WHERE channel = 'ONLINE'), 0) AS online,
                       coalesce(sum(commission_ngwee), 0) AS commission
                  FROM ticket WHERE sold_at >= :from AND sold_at < :to AND payment_method <> 'MOVED'
                """).param("from", dayStart).param("to", dayEnd)
                .query((rs, n) -> new Channels(rs.getInt("cash_tickets"), Kwacha.of(rs.getLong("cash")),
                        rs.getInt("mobile_tickets"), Kwacha.of(rs.getLong("mobile")), rs.getInt("online_tickets"),
                        Kwacha.of(rs.getLong("online")), Kwacha.of(rs.getLong("commission"))))
                .single();

        return new Overview(today, company.name(), company.code(), trips.total(), trips.departed(), trips.cancelled(),
                trips.sold(), trips.seats(), sales.tickets(), money ? Kwacha.of(sales.cash()) : null,
                money ? Kwacha.of(sales.mobile()) : null, toApprove, toPay, cashUps, open, toResolve, overdue, notRecorded,
                withoutBus, withoutDriver, papers, unresolved, next, week, routes, channels, yesterday);
    }

    private int count(String sql) {
        return jdbc.sql(sql).query(Integer.class).single();
    }
}
