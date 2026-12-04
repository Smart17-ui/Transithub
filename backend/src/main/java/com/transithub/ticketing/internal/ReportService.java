package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;

/**
 * Sales reports for a company over a period (Release 2 reporting): takings, tickets, how
 * full the buses ran, no-shows and refunds, by day, route, office, agent, payment method
 * and journey. Sales count on the day they were made (Zambia time); load factors count
 * the trips that departed in the period. Needs {@code sales.view}.
 */
@Service
@Transactional(readOnly = true)
class ReportService {

    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    record Totals(int tickets, BigDecimal takings, BigDecimal cash, BigDecimal mobileMoney, BigDecimal refundsPaid,
                  BigDecimal net, @Nullable BigDecimal averageFare, int trips, int seatsSold, int seatsOffered,
                  int boarded, int noShows, int cancelledTickets, int tripsCancelled) {
    }

    record DayRow(LocalDate date, int tickets, BigDecimal takings) {
    }

    record RouteRow(String route, int trips, int tickets, BigDecimal takings, int seatsSold, int seatsOffered) {
    }

    record NamedRow(String name, int tickets, BigDecimal takings) {
    }

    record JourneyRow(String from, String to, int tickets, BigDecimal takings) {
    }

    record AgentRow(String agent, int shifts, int tickets, BigDecimal takings, BigDecimal cashDifference) {
    }

    /** AC-R3-RPT-01: counter and online sales side by side; online also with TransitHub's commission. */
    record ChannelRow(String channel, int tickets, BigDecimal takings, BigDecimal commission) {
    }

    record Report(LocalDate from, LocalDate to, Totals totals, List<DayRow> byDay, List<RouteRow> byRoute,
                  List<NamedRow> byOffice, List<AgentRow> byAgent, List<NamedRow> byPayment, List<JourneyRow> topJourneys,
                  List<ChannelRow> byChannel) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;

    ReportService(JdbcClient jdbc, Authorization authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    Report report(LocalDate from, LocalDate to) {
        authorization.requireInCompany(Permission.SALES_VIEW);
        if (to.isBefore(from) || from.plusDays(366).isBefore(to)) {
            throw new TicketingRuleException("Choose a period of at most one year.");
        }
        Timestamp start = Timestamp.from(from.atStartOfDay(ZAMBIA).toInstant());
        Timestamp end = Timestamp.from(to.plusDays(1).atStartOfDay(ZAMBIA).toInstant());

        // Sales made in the period (a free move after a cancelled trip is not a sale).
        String sold = "k.sold_at >= :start AND k.sold_at < :end AND k.payment_method <> 'MOVED'";

        record Money(int tickets, long takings, long cash, long mobile, int cancelled) {
        }
        Money money = jdbc.sql("""
                SELECT count(*) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings,
                       coalesce(sum(k.price_ngwee) FILTER (WHERE k.payment_method = 'CASH'), 0) AS cash,
                       coalesce(sum(k.price_ngwee) FILTER (WHERE k.payment_method IN ('MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY')), 0) AS mobile,
                       count(*) FILTER (WHERE k.status = 'CANCELLED') AS cancelled
                  FROM ticket k WHERE %s
                """.formatted(sold)).param("start", start).param("end", end)
                .query((rs, n) -> new Money(rs.getInt("tickets"), rs.getLong("takings"), rs.getLong("cash"),
                        rs.getLong("mobile"), rs.getInt("cancelled"))).single();
        long refunds = jdbc.sql("""
                SELECT coalesce(sum(amount_ngwee), 0) FROM refund WHERE status = 'PAID' AND paid_at >= :start AND paid_at < :end
                """).param("start", start).param("end", end).query(Long.class).single();

        record Ops(int trips, int cancelled, int seatsOffered, int seatsSold, int boarded, int noShows) {
        }
        Ops ops = jdbc.sql("""
                SELECT count(*) FILTER (WHERE t.status <> 'CANCELLED') AS trips,
                       count(*) FILTER (WHERE t.status = 'CANCELLED') AS cancelled,
                       coalesce(sum(bt.seat_count) FILTER (WHERE t.status <> 'CANCELLED'), 0) AS offered,
                       coalesce(sum(s.sold) FILTER (WHERE t.status <> 'CANCELLED'), 0) AS sold,
                       coalesce(sum(s.boarded), 0) AS boarded, coalesce(sum(s.no_show), 0) AS no_show
                  FROM trip t JOIN bus_type bt ON bt.id = t.bus_type_id
                  LEFT JOIN LATERAL (
                       SELECT count(DISTINCT k.seat_number) FILTER (WHERE k.status IN ('ISSUED', 'BOARDED', 'NO_SHOW')) AS sold,
                              count(*) FILTER (WHERE k.status = 'BOARDED') AS boarded,
                              count(*) FILTER (WHERE k.status = 'NO_SHOW') AS no_show
                         FROM ticket k WHERE k.trip_id = t.id) s ON true
                 WHERE t.departure_at >= :start AND t.departure_at < :end AND t.departure_at <= now()
                """).param("start", start).param("end", end)
                .query((rs, n) -> new Ops(rs.getInt("trips"), rs.getInt("cancelled"), rs.getInt("offered"),
                        rs.getInt("sold"), rs.getInt("boarded"), rs.getInt("no_show"))).single();

        Totals totals = new Totals(money.tickets(), Kwacha.of(money.takings()), Kwacha.of(money.cash()),
                Kwacha.of(money.mobile()), Kwacha.of(refunds), Kwacha.of(money.takings() - refunds),
                money.tickets() == 0 ? null : Kwacha.of(money.takings() / money.tickets()), ops.trips(), ops.seatsSold(),
                ops.seatsOffered(), ops.boarded(), ops.noShows(), money.cancelled(), ops.cancelled());

        List<DayRow> byDay = jdbc.sql("""
                SELECT d.day::date AS day, count(k.id) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings
                  FROM generate_series(CAST(:from AS DATE), CAST(:to AS DATE), interval '1 day') AS d(day)
                  LEFT JOIN ticket k ON (k.sold_at AT TIME ZONE 'Africa/Lusaka')::date = d.day::date AND k.payment_method <> 'MOVED'
                 GROUP BY d.day ORDER BY d.day
                """).param("from", from).param("to", to)
                .query((rs, n) -> new DayRow(rs.getObject("day", LocalDate.class), rs.getInt("tickets"),
                        Kwacha.of(rs.getLong("takings")))).list();

        // Two sides per route, as in the totals: takings are sales made in the period (whatever
        // the trip's date), so the route rows add up to the headline; trips and seats are the
        // trips departing in the period.
        List<RouteRow> byRoute = jdbc.sql("""
                WITH sales AS (
                    SELECT t.route_id, count(*) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings
                      FROM ticket k JOIN trip t ON t.id = k.trip_id
                     WHERE %s GROUP BY t.route_id),
                ops AS (
                    SELECT t.route_id, count(*) FILTER (WHERE t.status <> 'CANCELLED') AS trips,
                           coalesce(sum(bt.seat_count) FILTER (WHERE t.status <> 'CANCELLED'), 0) AS seats_offered,
                           coalesce(sum(s.sold) FILTER (WHERE t.status <> 'CANCELLED'), 0) AS seats_sold
                      FROM trip t JOIN bus_type bt ON bt.id = t.bus_type_id
                      LEFT JOIN LATERAL (
                           SELECT count(DISTINCT k.seat_number) FILTER (WHERE k.status IN ('ISSUED', 'BOARDED', 'NO_SHOW')) AS sold
                             FROM ticket k WHERE k.trip_id = t.id) s ON true
                     WHERE t.departure_at >= :start AND t.departure_at < :end GROUP BY t.route_id)
                SELECT r.name, coalesce(o.trips, 0) AS trips, coalesce(s.tickets, 0) AS tickets,
                       coalesce(s.takings, 0) AS takings, coalesce(o.seats_sold, 0) AS seats_sold,
                       coalesce(o.seats_offered, 0) AS seats_offered
                  FROM route r LEFT JOIN sales s ON s.route_id = r.id LEFT JOIN ops o ON o.route_id = r.id
                 WHERE s.route_id IS NOT NULL OR o.route_id IS NOT NULL
                 ORDER BY takings DESC, r.name
                """.formatted(sold)).param("start", start).param("end", end)
                .query((rs, n) -> new RouteRow(rs.getString("name"), rs.getInt("trips"), rs.getInt("tickets"),
                        Kwacha.of(rs.getLong("takings")), rs.getInt("seats_sold"), rs.getInt("seats_offered"))).list();

        List<NamedRow> byOffice = jdbc.sql("""
                SELECT coalesce(o.name, CASE WHEN k.channel = 'ONLINE' THEN 'Online (TransitHub)' ELSE 'Moved / other' END) AS name,
                       count(*) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings
                  FROM ticket k LEFT JOIN sales_shift s ON s.id = k.shift_id LEFT JOIN ticket_office o ON o.id = s.office_id
                 WHERE %s GROUP BY 1 ORDER BY takings DESC
                """.formatted(sold)).param("start", start).param("end", end)
                .query((rs, n) -> new NamedRow(rs.getString("name"), rs.getInt("tickets"), Kwacha.of(rs.getLong("takings")))).list();

        List<AgentRow> byAgent = jdbc.sql("""
                SELECT coalesce(u.display_name, 'Unknown') AS agent,
                       count(DISTINCT k.shift_id) AS shifts, count(*) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings,
                       coalesce((SELECT sum(sh.declared_cash_ngwee - sh.expected_cash_ngwee) FROM sales_shift sh
                                  WHERE sh.agent_user_id = k.sold_by AND sh.status = 'CLOSED'
                                    AND sh.opened_at >= :start AND sh.opened_at < :end), 0) AS difference
                  FROM ticket k LEFT JOIN user_account u ON u.id = k.sold_by
                 WHERE %s GROUP BY k.sold_by, u.display_name ORDER BY takings DESC
                """.formatted(sold)).param("start", start).param("end", end)
                .query((rs, n) -> new AgentRow(rs.getString("agent"), rs.getInt("shifts"), rs.getInt("tickets"),
                        Kwacha.of(rs.getLong("takings")), Kwacha.of(rs.getLong("difference")))).list();

        List<NamedRow> byPayment = jdbc.sql("""
                SELECT k.payment_method AS name, count(*) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings
                  FROM ticket k WHERE %s GROUP BY k.payment_method ORDER BY takings DESC
                """.formatted(sold)).param("start", start).param("end", end)
                .query((rs, n) -> new NamedRow(rs.getString("name"), rs.getInt("tickets"), Kwacha.of(rs.getLong("takings")))).list();

        List<JourneyRow> journeys = jdbc.sql("""
                SELECT fs.name AS from_stop, ts.name AS to_stop, count(*) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings
                  FROM ticket k JOIN trip t ON t.id = k.trip_id
                  JOIN route_stop f ON f.route_id = t.route_id AND f.position = k.from_position JOIN stop fs ON fs.id = f.stop_id
                  JOIN route_stop e ON e.route_id = t.route_id AND e.position = k.to_position JOIN stop ts ON ts.id = e.stop_id
                 WHERE %s GROUP BY fs.name, ts.name ORDER BY tickets DESC LIMIT 8
                """.formatted(sold)).param("start", start).param("end", end)
                .query((rs, n) -> new JourneyRow(rs.getString("from_stop"), rs.getString("to_stop"), rs.getInt("tickets"),
                        Kwacha.of(rs.getLong("takings")))).list();

        List<ChannelRow> byChannel = jdbc.sql("""
                SELECT k.channel, count(*) AS tickets, coalesce(sum(k.price_ngwee), 0) AS takings,
                       coalesce(sum(k.commission_ngwee), 0) AS commission
                  FROM ticket k WHERE %s GROUP BY k.channel ORDER BY k.channel
                """.formatted(sold)).param("start", start).param("end", end)
                .query((rs, n) -> new ChannelRow(rs.getString("channel"), rs.getInt("tickets"), Kwacha.of(rs.getLong("takings")),
                        Kwacha.of(rs.getLong("commission")))).list();

        return new Report(from, to, totals, byDay, byRoute, byOffice, byAgent, byPayment, journeys, byChannel);
    }
}
