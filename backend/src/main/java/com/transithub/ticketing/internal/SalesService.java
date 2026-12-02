package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.Year;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.operations.TripDirectory;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;
import com.transithub.shared.notification.NotificationOutbox;

/**
 * Selling at the counter (Release 2 §5.5, decisions R2-1, R2-2, R2-3, R2-10, R2-11).
 *
 * <ul>
 *   <li>Only an agent with an open shift sells; the shift's office goes on every ticket.</li>
 *   <li>The seat map shows seats taken <b>for the passenger's stretch</b>; the database
 *       makes overlapping sales of one seat impossible, even at the same moment.</li>
 *   <li>Adults give name and phone; a child travelling with an adult gives a name; the ID
 *       number only where the company requires it on the route.</li>
 *   <li>Cash, or MTN MoMo / Airtel Money with the transaction ID the passenger received.</li>
 *   <li>Sales close at departure (A3); the price is today's fare and stays on the ticket.</li>
 * </ul>
 */
@Service
@Transactional
class SalesService {

    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    enum PaymentMethod { CASH, MTN_MOMO, AIRTEL_MONEY, ZAMTEL_MONEY }

    record Shift(UUID id, UUID officeId, String officeName, String status, Instant openedAt, int ticketsSold,
                 BigDecimal cashIn, BigDecimal cashOut, BigDecimal mobileMoney, long version) {
    }

    record SeatMap(UUID tripId, String routeName, Instant departureAt, String status, int seatRows, String seatColumns,
                   int seatCount, List<Integer> taken, List<TripDirectory.TripStop> stops,
                   @Nullable BigDecimal adultFare, @Nullable BigDecimal childFare, boolean requiresPassengerId) {
    }

    record Sale(UUID tripId, int fromPosition, int toPosition, int seatNumber, String passengerName,
                @Nullable String passengerPhone, @Nullable String passengerIdNumber, String passengerType,
                PaymentMethod paymentMethod, @Nullable String paymentReference) {
    }

    record Ticket(UUID id, String reference, String status, UUID tripId, String routeName, Instant tripDepartureAt,
                  String fromStop, String toStop, Instant departsFromStopAt, int seatNumber, String passengerName,
                  @Nullable String passengerPhone, @Nullable String passengerIdNumber, String passengerType,
                  BigDecimal price, String paymentMethod, @Nullable String paymentReference,
                  @Nullable String manualReceiptNumber, Instant soldAt, String soldBy, @Nullable String officeName,
                  String companyName, String companyCode, @Nullable String busRegistration,
                  @Nullable String cancelReason, long version, @Nullable UUID soldById, @Nullable UUID officeId) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final TripDirectory trips;
    private final FareService fares;
    private final NotificationOutbox outbox;
    private final Clock clock;

    SalesService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, TripDirectory trips, FareService fares,
                 NotificationOutbox outbox, Clock clock) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.trips = trips;
        this.fares = fares;
        this.outbox = outbox;
        this.clock = clock;
    }

    // --- shifts ----------------------------------------------------------------

    Shift openShift(UUID officeId) {
        UUID companyId = authorization.requireInCompany(Permission.TICKET_SELL);
        Boolean active = jdbc.sql("SELECT active FROM ticket_office WHERE id = :id").param("id", officeId)
                .query(Boolean.class).optional().orElseThrow(() -> new TicketingRuleException("Unknown ticket office."));
        if (!active) {
            throw new TicketingRuleException("This ticket office is closed.");
        }
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO sales_shift (id, company_id, agent_user_id, office_id, opened_at)
                VALUES (:id, :c, :agent, :office, :now)
                """)
                .param("id", id).param("c", companyId).param("agent", me()).param("office", officeId).param("now", now())
                .update();
        audit.record("shift.opened", "SalesShift", id, companyId, null, Map.of("officeId", officeId.toString()));
        return shift(id).orElseThrow();
    }

    /** The agent's unfinished shift, if any. */
    @Transactional(readOnly = true)
    Optional<Shift> currentShift() {
        authorization.requireInCompany(Permission.TICKET_SELL);
        return jdbc.sql("SELECT id FROM sales_shift WHERE agent_user_id = :me AND status <> 'CLOSED'")
                .param("me", me()).query(UUID.class).optional().flatMap(this::shift);
    }

    Optional<Shift> shift(UUID id) {
        return jdbc.sql("""
                SELECT s.id, s.office_id, o.name AS office, s.status, s.opened_at, s.version,
                       (SELECT count(*) FROM ticket t WHERE t.shift_id = s.id) AS sold,
                       (SELECT coalesce(sum(t.price_ngwee), 0) FROM ticket t
                         WHERE t.shift_id = s.id AND t.payment_method = 'CASH') AS cash_in,
                       (SELECT coalesce(sum(r.amount_ngwee), 0) FROM refund r
                         WHERE r.paid_shift_id = s.id AND r.paid_method = 'CASH') AS cash_out,
                       (SELECT coalesce(sum(t.price_ngwee), 0) FROM ticket t
                         WHERE t.shift_id = s.id AND t.payment_method IN ('MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY')) AS mobile
                  FROM sales_shift s JOIN ticket_office o ON o.id = s.office_id
                 WHERE s.id = :id
                """)
                .param("id", id)
                .query((rs, n) -> new Shift(rs.getObject("id", UUID.class), rs.getObject("office_id", UUID.class),
                        rs.getString("office"), rs.getString("status"), rs.getTimestamp("opened_at").toInstant(),
                        rs.getInt("sold"), Kwacha.of(rs.getLong("cash_in")), Kwacha.of(rs.getLong("cash_out")),
                        Kwacha.of(rs.getLong("mobile")), rs.getLong("version")))
                .optional();
    }

    // --- seat map --------------------------------------------------------------

    @Transactional(readOnly = true)
    SeatMap seatMap(UUID tripId, int from, int to) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        TripDirectory.Trip trip = trips.find(tripId).orElseThrow(() -> new TicketingRuleException("Unknown trip."));
        requireStretch(trip, from, to);
        List<Integer> taken = takenSeats(tripId, from, to);
        return new SeatMap(trip.id(), trip.routeName(), trip.departureAt(), trip.status(), trip.seatRows(),
                trip.seatColumns(), trip.seatCount(), taken, trip.stops(),
                fares.priceNgwee(trip.routeId(), from, to, "ADULT").map(Kwacha::of).orElse(null),
                fares.priceNgwee(trip.routeId(), from, to, "CHILD").map(Kwacha::of).orElse(null),
                requiresPassengerId(trip.routeId()));
    }

    // --- selling ---------------------------------------------------------------

    Ticket sell(Sale sale) {
        UUID companyId = authorization.requireInCompany(Permission.TICKET_SELL);
        Shift shift = lockOpenShift(false)
                .orElseThrow(() -> new TicketingRuleException("Open your shift before selling."));
        return issue(companyId, sale, shift.id(), null);
    }

    /**
     * The agent's open shift, locked until the transaction ends: shared for a sale or a cash
     * payment on it, exclusive for closing it. So the expected cash stored at closing counts
     * every sale and payment on the shift, and nothing lands on a shift after it has closed.
     */
    Optional<Shift> lockOpenShift(boolean forClosing) {
        Optional<Shift> shift = jdbc.sql("SELECT id FROM sales_shift WHERE agent_user_id = :me AND status = 'OPEN' "
                        + (forClosing ? "FOR UPDATE" : "FOR SHARE"))
                .param("me", me()).query(UUID.class).optional().flatMap(this::shift);
        // R2-14: Monday's drawer is counted before Tuesday's sales start, so two days never mix.
        if (!forClosing && shift.isPresent()) {
            java.time.LocalDate opened = shift.get().openedAt().atZone(ZAMBIA).toLocalDate();
            if (opened.isBefore(java.time.LocalDate.now(clock.withZone(ZAMBIA)))) {
                throw new TicketingRuleException("Your shift from " + opened.format(
                        java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH))
                        + " is still open. Close it and count your drawer first, then start today's shift.");
            }
        }
        return shift;
    }

    /**
     * Issues one ticket. Shared by counter sales, manual-receipt back-capture (R-44) and
     * free moves after a trip is cancelled (R2-12, {@code shiftId} null, price carried over).
     */
    Ticket issue(UUID companyId, Sale sale, @Nullable UUID shiftId, @Nullable IssueOverride override) {
        TripDirectory.Trip trip = trips.findForTicketing(sale.tripId()).orElseThrow(() -> new TicketingRuleException("Unknown trip."));
        if (!trip.scheduled()) {
            throw new TicketingRuleException("This trip has been cancelled or has already left.");
        }
        boolean backCapture = override != null && override.manualReceiptNumber() != null;
        if (!backCapture && !trip.departureAt().isAfter(clock.instant())) {
            throw new TicketingRuleException("Sales for this trip closed at departure.");
        }
        requireStretch(trip, sale.fromPosition(), sale.toPosition());
        if (sale.seatNumber() < 1 || sale.seatNumber() > trip.seatCount()) {
            throw new TicketingRuleException("This bus has seats 1 to " + trip.seatCount() + ".");
        }
        String type = sale.passengerType().toUpperCase(Locale.ROOT);
        if (!type.equals("ADULT") && !type.equals("CHILD")) {
            throw new TicketingRuleException("A passenger is an adult or a child.");
        }
        String name = sale.passengerName().strip();
        String phone = blankToNull(sale.passengerPhone());
        String idNumber = blankToNull(sale.passengerIdNumber());
        if (name.isEmpty()) {
            throw new TicketingRuleException("Enter the passenger's name.");
        }
        if (type.equals("ADULT") && phone == null) {
            throw new TicketingRuleException("Enter the passenger's phone number, for their ticket and trip updates.");
        }
        if (type.equals("ADULT") && idNumber == null && requiresPassengerId(trip.routeId())) {
            throw new TicketingRuleException("This route needs the passenger's NRC or passport number.");
        }

        String method;
        String reference = null;
        long price;
        if (override != null && override.movedFrom() != null) {
            method = "MOVED";
            price = override.priceNgwee();
        } else {
            method = sale.paymentMethod().name();
            if (sale.paymentMethod() != PaymentMethod.CASH) {
                reference = blankToNull(sale.paymentReference());
                if (reference == null) {
                    throw new TicketingRuleException("Enter the mobile-money transaction ID from the passenger's message.");
                }
                reference = reference.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
            }
            price = override != null && override.online() != null ? override.online().priceNgwee()
                    : fares.priceNgwee(trip.routeId(), sale.fromPosition(), sale.toPosition(), type)
                    .orElseThrow(() -> new TicketingRuleException("No " + type.toLowerCase(Locale.ROOT) + " fare is set from "
                            + trip.stopAt(sale.fromPosition()).orElseThrow().name() + " to "
                            + trip.stopAt(sale.toPosition()).orElseThrow().name() + ". Ask your Operations Manager."));
        }
        OnlineIssue online = override == null ? null : override.online();
        boolean moved = override != null && override.movedFrom() != null;
        if (online == null && reference != null && onlinePaymentUsed(companyId, method, reference)) {
            // A transaction ID from an online booking's payment can't pay for a counter ticket too.
            throw new TicketingRuleException("This transaction ID was already used to pay for an online booking.");
        }

        UUID id = UuidV7.generate();
        long number = jdbc.sql("SELECT nextval('ticket_reference_seq')").query(Long.class).single();
        String ticketReference = "TKT-%d-%06d".formatted(Year.now(clock.withZone(ZAMBIA)).getValue(), number);
        jdbc.sql("""
                INSERT INTO ticket (id, company_id, reference, trip_id, from_position, to_position, seat_number,
                                    passenger_name, passenger_phone, passenger_id_number, passenger_type, price_ngwee,
                                    payment_method, payment_reference, manual_receipt_number, shift_id, sold_by, sold_at,
                                    moved_from_ticket_id, channel, booking_id, commission_ngwee)
                VALUES (:id, :c, :ref, :trip, :from, :to, :seat, :name, :phone, :idNumber, :type, :price, :method,
                        :payRef, :receipt, :shift, :by, :now, :movedFrom, :channel, :booking, :commission)
                """)
                .param("id", id).param("c", companyId).param("ref", ticketReference).param("trip", trip.id())
                .param("from", sale.fromPosition()).param("to", sale.toPosition()).param("seat", sale.seatNumber())
                .param("name", name).param("phone", phone).param("idNumber", idNumber).param("type", type)
                .param("price", price).param("method", method).param("payRef", reference)
                .param("receipt", override == null ? null : override.manualReceiptNumber())
                .param("shift", shiftId).param("by", online != null && !moved ? ONLINE_SELLER : me()).param("now", now())
                .param("movedFrom", override == null ? null : override.movedFrom())
                .param("channel", online != null ? "ONLINE" : "COUNTER")
                .param("booking", online == null ? null : online.bookingId())
                .param("commission", online == null ? 0L : online.commissionNgwee())
                .update();
        audit.record(override != null && override.movedFrom() != null ? "ticket.moved-in"
                        : backCapture ? "ticket.back-captured" : online != null ? "ticket.sold-online" : "ticket.sold",
                "Ticket", id, companyId, null,
                Map.of("reference", ticketReference, "tripId", trip.id().toString(), "seat", sale.seatNumber(),
                        "price", Kwacha.of(price).toPlainString(), "paymentMethod", method));
        Ticket ticket = find("t.id = :key", id).getFirst();
        // Online bookings get one SMS for the whole booking, with the ticket link (3e); a moved
        // ticket gets its own SMS, as at the counter.
        if (phone != null && (online == null || moved)) {
            outbox.enqueue("ticket:" + id, "ticket.issued", smsParameters(ticket), companyId);
        }
        return ticket;
    }

    /** For back-capture, free moves and online sales: what differs from a normal counter sale. */
    record IssueOverride(@Nullable String manualReceiptNumber, @Nullable UUID movedFrom, long priceNgwee,
                         @Nullable OnlineIssue online) {

        IssueOverride(@Nullable String manualReceiptNumber, @Nullable UUID movedFrom, long priceNgwee) {
            this(manualReceiptNumber, movedFrom, priceNgwee, null);
        }
    }

    /**
     * An online sale (Release 3 §5.3): paid through the payment provider, at the price held
     * with the booking, sold by "TransitHub online", with TransitHub's commission at the time
     * of sale (R3-7).
     */
    record OnlineIssue(UUID bookingId, long priceNgwee, long commissionNgwee) {
    }

    /** The seller recorded on online tickets (V28): a disabled account nobody signs in as. */
    static final UUID ONLINE_SELLER = UUID.fromString("00000000-0000-7000-8000-000000000001");

    // --- tickets ---------------------------------------------------------------

    @Transactional(readOnly = true)
    Optional<Ticket> ticket(UUID id) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return find("t.id = :key", id).stream().findFirst();
    }

    @Transactional(readOnly = true)
    Optional<Ticket> byReference(String reference) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return find("t.reference = :key", reference.strip().toUpperCase(Locale.ROOT)).stream().findFirst();
    }

    @Transactional(readOnly = true)
    List<Ticket> tripTickets(UUID tripId) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        return find("t.trip_id = :key", tripId);
    }

    List<Ticket> find(String condition, @Nullable Object key) {
        java.util.Map<String, Object> params = new java.util.HashMap<>();
        params.put("key", key);
        return findWhere(condition, params, "t.seat_number, t.from_position", 10_000);
    }

    /**
     * Tickets sold (Release 2): by date, agent, office, status or text (ticket number,
     * passenger name or phone). Managers and supervisors ({@code sales.view}) see everyone's
     * sales; an agent sees only their own. Newest first, at most 500.
     */
    @Transactional(readOnly = true)
    List<Ticket> search(java.time.LocalDate from, java.time.LocalDate to, @Nullable UUID soldBy, @Nullable UUID officeId,
                        @Nullable String status, @Nullable String text) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        UUID agent = soldBy;
        if (!authorization.has(Permission.SALES_VIEW)) {
            if (!authorization.has(Permission.TICKET_SELL)) {
                throw new org.springframework.security.access.AccessDeniedException("Ticket lists are for ticket staff and managers.");
            }
            agent = me();   // agents see their own sales only
        }
        java.util.Map<String, Object> params = new java.util.HashMap<>();
        params.put("start", Timestamp.from(from.atStartOfDay(ZAMBIA).toInstant()));
        params.put("end", Timestamp.from(to.plusDays(1).atStartOfDay(ZAMBIA).toInstant()));
        StringBuilder where = new StringBuilder("t.sold_at >= :start AND t.sold_at < :end");
        if (agent != null) {
            where.append(" AND t.sold_by = :agent");
            params.put("agent", agent);
        }
        if (officeId != null) {
            where.append(" AND s.office_id = :office");
            params.put("office", officeId);
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND t.status = :status");
            params.put("status", status.strip().toUpperCase(Locale.ROOT));
        }
        if (text != null && !text.isBlank()) {
            where.append(" AND (t.reference ILIKE :text OR t.passenger_name ILIKE :text"
                    + " OR replace(coalesce(t.passenger_phone, ''), ' ', '') ILIKE :phone)");
            params.put("text", "%" + text.strip() + "%");
            params.put("phone", "%" + text.strip().replace(" ", "") + "%");
        }
        return findWhere(where.toString(), params, "t.sold_at DESC", 500);
    }

    private List<Ticket> findWhere(String condition, java.util.Map<String, Object> params, String order, int limit) {
        return jdbc.sql("""
                SELECT t.id, t.reference, t.status, t.trip_id, r.name AS route_name, tr.departure_at,
                       fs.name AS from_stop, ts.name AS to_stop, frs.minutes_from_start AS from_minutes,
                       t.seat_number, t.passenger_name, t.passenger_phone, t.passenger_id_number, t.passenger_type,
                       t.price_ngwee, t.payment_method, t.payment_reference, t.manual_receipt_number, t.sold_at,
                       u.display_name AS sold_by,
                       coalesce(o.name, CASE WHEN t.channel = 'ONLINE' THEN 'Online (TransitHub)' END) AS office,
                       c.legal_name, c.company_code,
                       b.registration_number, t.cancel_reason, t.version, t.sold_by AS sold_by_id, s.office_id
                  FROM ticket t
                  JOIN trip tr ON tr.id = t.trip_id
                  JOIN route r ON r.id = tr.route_id
                  JOIN route_stop frs ON frs.route_id = tr.route_id AND frs.position = t.from_position
                  JOIN stop fs ON fs.id = frs.stop_id
                  JOIN route_stop trs ON trs.route_id = tr.route_id AND trs.position = t.to_position
                  JOIN stop ts ON ts.id = trs.stop_id
                  JOIN companies c ON c.id = t.company_id
                  LEFT JOIN user_account u ON u.id = t.sold_by
                  LEFT JOIN sales_shift s ON s.id = t.shift_id
                  LEFT JOIN ticket_office o ON o.id = s.office_id
                  LEFT JOIN bus b ON b.id = tr.bus_id
                 WHERE %s
                 ORDER BY %s
                 LIMIT %d
                """.formatted(condition, order, limit))
                .params(params)
                .query((rs, n) -> {
                    Instant departure = rs.getTimestamp("departure_at").toInstant();
                    return new Ticket(rs.getObject("id", UUID.class), rs.getString("reference"), rs.getString("status"),
                            rs.getObject("trip_id", UUID.class), rs.getString("route_name"), departure,
                            rs.getString("from_stop"), rs.getString("to_stop"),
                            departure.plusSeconds(60L * rs.getInt("from_minutes")), rs.getInt("seat_number"),
                            rs.getString("passenger_name"), rs.getString("passenger_phone"),
                            rs.getString("passenger_id_number"), rs.getString("passenger_type"),
                            Kwacha.of(rs.getLong("price_ngwee")), rs.getString("payment_method"),
                            rs.getString("payment_reference"), rs.getString("manual_receipt_number"),
                            rs.getTimestamp("sold_at").toInstant(),
                            rs.getString("sold_by") == null ? "" : rs.getString("sold_by"), rs.getString("office"),
                            rs.getString("legal_name"), rs.getString("company_code"), rs.getString("registration_number"),
                            rs.getString("cancel_reason"), rs.getLong("version"),
                            rs.getObject("sold_by_id", UUID.class), rs.getObject("office_id", UUID.class));
                })
                .list();
    }

    static Map<String, Object> smsParameters(Ticket t) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("reference", t.reference());
        p.put("company", t.companyName());
        p.put("from", t.fromStop());
        p.put("to", t.toStop());
        p.put("departsAt", t.departsFromStopAt().toString());
        p.put("seat", t.seatNumber());
        p.put("price", t.price().toPlainString());
        return p;
    }

    // --- helpers ---------------------------------------------------------------

    static void requireStretch(TripDirectory.Trip trip, int from, int to) {
        if (from < 0 || to <= from || to >= trip.stops().size()) {
            throw new TicketingRuleException("Choose where the passenger boards and a later stop where they get off.");
        }
    }

    /**
     * Seats taken for any part of the stretch: by a ticket, or held by an online passenger
     * who is paying (Release 3 §5.2). One inventory for every channel (BP-03 B, C).
     */
    List<Integer> takenSeats(UUID tripId, int from, int to) {
        return jdbc.sql("""
                SELECT DISTINCT seat_number FROM seat_claim
                 WHERE trip_id = :trip AND active AND (expires_at IS NULL OR expires_at > clock_timestamp())
                   AND int4range(from_position, to_position) && int4range(:from, :to)
                 ORDER BY seat_number
                """)
                .param("trip", tripId).param("from", from).param("to", to).query(Integer.class).list();
    }

    /** Whether a mobile-money transaction ID already paid for an online booking of the company. */
    private boolean onlinePaymentUsed(UUID companyId, String method, String reference) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM payment
                                WHERE company_id = :c AND network = :method AND upper(transaction_id) = :ref)
                    OR EXISTS (SELECT 1 FROM ticket
                                WHERE company_id = :c AND channel = 'ONLINE' AND payment_method = :method
                                  AND upper(payment_reference) = :ref)
                """).param("c", companyId).param("method", method).param("ref", reference)
                .query(Boolean.class).single();
    }

    boolean requiresPassengerId(UUID routeId) {
        return jdbc.sql("SELECT requires_passenger_id FROM route WHERE id = :id").param("id", routeId)
                .query(Boolean.class).optional().orElse(false);
    }

    UUID me() {
        return authorization.currentUserId().orElseThrow();
    }

    Timestamp now() {
        return Timestamp.from(clock.instant());
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
