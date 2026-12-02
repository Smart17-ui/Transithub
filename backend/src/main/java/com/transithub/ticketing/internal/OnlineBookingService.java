package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.marketplace.OnlineSalesDirectory;
import com.transithub.operations.TripDirectory;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;

/**
 * Release 3 step 3c: an online passenger holds seats while paying (spec §5.2, AC-R3-HLD-01/02;
 * R3-2, R3-4; BP-03 B, C). Up to {@value #MAX_SEATS} seats on one trip and stretch, held for
 * {@value #HOLD_MINUTES} minutes. Held seats are claimed in the same inventory as counter
 * tickets (seat_claim), so neither channel can sell a seat the other has.
 *
 * <p>There is no sign-in: the passenger's browser receives a secret access token when the
 * hold is made and shows it to read or release the booking. Everything runs in the
 * company's scope (the controller sets it from the trip): an online booking is the
 * company's booking (R-40).
 */
@Service
@Transactional
class OnlineBookingService {

    static final int MAX_SEATS = 6;
    static final int HOLD_MINUTES = 10;
    /** B4: unpaid bookings one phone may hold with one company at a time. */
    static final int MAX_OPEN_PER_PHONE = 2;

    record PassengerInput(int seatNumber, String name, String type, @Nullable String idNumber) {
    }

    record HoldRequest(UUID tripId, int fromPosition, int toPosition, String phone, List<PassengerInput> passengers) {
    }

    record Seat(int seatNumber, String name, String type, BigDecimal price) {
    }

    /** A ticket of a paid booking, as the passenger may see it (no phone or ID number). */
    record IssuedTicket(String reference, int seatNumber, String name, String type, String status) {
    }

    /**
     * @param tickets               once paid: the booking's tickets
     * @param paidBookingOnSameTrip while not yet paid: the reference of a paid booking with the
     *                              same phone on the same trip, if any (AC-R3-DUP-01, R3-11)
     */
    record Booking(UUID id, String reference, String status, UUID tripId, String companyName, String routeName,
                   String fromStop, String toStop, Instant departsAt, Instant arrivesAt, List<Seat> seats,
                   BigDecimal total, Instant heldUntil, String contactPhone, long version,
                   List<IssuedTicket> tickets, @Nullable String paidBookingOnSameTrip) {
    }

    /** What the ticket link shows (AC-R3-TKT-01): the journey and the tickets, nothing more. */
    record TicketSet(String bookingReference, String status, String companyName, String routeName, String fromStop,
                     String toStop, Instant departsAt, Instant arrivesAt, @Nullable String busRegistration,
                     List<IssuedTicket> tickets) {
    }

    record Held(Booking booking, String accessToken) {
    }

    record PublicSeatMap(UUID tripId, String companyName, String routeName, String fromStop, String toStop,
                         Instant departsAt, Instant arrivesAt, int seatRows, String seatColumns, int seatCount,
                         List<Integer> taken, BigDecimal adultFare, @Nullable BigDecimal childFare,
                         boolean requiresPassengerId, Instant onlineClosesAt, int holdMinutes, int maxSeats) {
    }

    static class BookingNotFoundException extends RuntimeException {
    }

    // Zambian mobile numbers: Zamtel 095/075, MTN 096/076, Airtel 097/077.
    private static final Pattern MOBILE = Pattern.compile("^\\+260(95|96|97|75|76|77)\\d{7}$");
    private static final char[] REFERENCE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final TripDirectory trips;
    private final FareService fares;
    private final SalesService sales;
    private final OnlineSalesDirectory online;
    private final AuditRecorder audit;
    private final Clock clock;

    OnlineBookingService(JdbcClient jdbc, TripDirectory trips, FareService fares, SalesService sales,
                         OnlineSalesDirectory online, AuditRecorder audit, Clock clock) {
        this.jdbc = jdbc;
        this.trips = trips;
        this.fares = fares;
        this.sales = sales;
        this.online = online;
        this.audit = audit;
        this.clock = clock;
    }

    // --- seats --------------------------------------------------------------------

    /** The live seat map for a stretch of a trip on sale online (not the published copy). */
    @Transactional(readOnly = true)
    PublicSeatMap seatMap(UUID companyId, UUID tripId, int from, int to) {
        Open open = requireOnSale(companyId, tripId, false);
        TripDirectory.Trip trip = open.trip();
        SalesService.requireStretch(trip, from, to);
        long adult = fares.priceNgwee(trip.routeId(), from, to, "ADULT")
                .orElseThrow(() -> new TicketingRuleException("This journey isn't sold online."));
        return new PublicSeatMap(trip.id(), companyName(companyId), trip.routeName(), stop(trip, from).name(),
                stop(trip, to).name(), at(trip, from), at(trip, to), trip.seatRows(), trip.seatColumns(), trip.seatCount(),
                sales.takenSeats(tripId, from, to), Kwacha.of(adult),
                fares.priceNgwee(trip.routeId(), from, to, "CHILD").map(Kwacha::of).orElse(null),
                sales.requiresPassengerId(trip.routeId()), open.closesAt(), HOLD_MINUTES, MAX_SEATS);
    }

    // --- holding --------------------------------------------------------------------

    Held hold(UUID companyId, HoldRequest request) {
        Open open = requireOnSale(companyId, request.tripId(), true);
        TripDirectory.Trip trip = open.trip();
        int from = request.fromPosition();
        int to = request.toPosition();
        SalesService.requireStretch(trip, from, to);
        String phone = normalisePhone(request.phone());
        List<PassengerInput> passengers = request.passengers() == null ? List.of() : request.passengers();
        if (passengers.isEmpty() || passengers.size() > MAX_SEATS) {
            throw new TicketingRuleException("Choose 1 to " + MAX_SEATS + " seats.");
        }
        boolean needsId = sales.requiresPassengerId(trip.routeId());
        Set<Integer> seats = new HashSet<>();
        long total = 0;
        long[] prices = new long[passengers.size()];
        for (int i = 0; i < passengers.size(); i++) {
            PassengerInput p = passengers.get(i);
            if (p.seatNumber() < 1 || p.seatNumber() > trip.seatCount()) {
                throw new TicketingRuleException("This bus has seats 1 to " + trip.seatCount() + ".");
            }
            if (!seats.add(p.seatNumber())) {
                throw new TicketingRuleException("Each passenger needs their own seat.");
            }
            if (p.name() == null || p.name().isBlank()) {
                throw new TicketingRuleException("Enter each passenger's full name.");
            }
            String type = p.type() == null ? "" : p.type().toUpperCase(Locale.ROOT);
            if (!type.equals("ADULT") && !type.equals("CHILD")) {
                throw new TicketingRuleException("A passenger is an adult or a child.");
            }
            if (type.equals("ADULT") && needsId && (p.idNumber() == null || p.idNumber().isBlank())) {
                throw new TicketingRuleException("This route needs each adult's NRC or passport number.");
            }
            prices[i] = fares.priceNgwee(trip.routeId(), from, to, type).orElseThrow(() -> new TicketingRuleException(
                    type.equals("CHILD") ? "Children can't be booked online on this journey; book them as adults or at the ticket office."
                            : "This journey isn't sold online."));
            total += prices[i];
        }
        long openForPhone = jdbc.sql("""
                SELECT count(*) FROM booking
                 WHERE contact_phone = :phone AND status IN ('HELD', 'PAYING') AND held_until > :now
                """).param("phone", phone).param("now", now()).query(Long.class).single();
        if (openForPhone >= MAX_OPEN_PER_PHONE) {
            throw new TicketingRuleException("This phone number already has unpaid bookings waiting. Pay for one, or wait "
                    + HOLD_MINUTES + " minutes for them to lapse.");
        }

        UUID id = UuidV7.generate();
        String token = newToken();
        Instant heldUntil = clock.instant().plus(Duration.ofMinutes(HOLD_MINUTES));
        jdbc.sql("""
                INSERT INTO booking (id, company_id, reference, trip_id, from_position, to_position, contact_phone,
                                     total_ngwee, held_until, access_token_hash, created_at)
                VALUES (:id, :c, :ref, :trip, :from, :to, :phone, :total, :until, :hash, :now)
                """)
                .param("id", id).param("c", companyId).param("ref", newReference()).param("trip", trip.id())
                .param("from", from).param("to", to).param("phone", phone).param("total", total)
                .param("until", Timestamp.from(heldUntil)).param("hash", sha256(token)).param("now", now()).update();
        for (int i = 0; i < passengers.size(); i++) {
            PassengerInput p = passengers.get(i);
            UUID passengerId = UuidV7.generate();
            jdbc.sql("""
                    INSERT INTO booking_passenger (id, booking_id, company_id, seat_number, passenger_name, passenger_type,
                                                   passenger_id_number, price_ngwee)
                    VALUES (:id, :b, :c, :seat, :name, :type, :idNumber, :price)
                    """)
                    .param("id", passengerId).param("b", id).param("c", companyId).param("seat", p.seatNumber())
                    .param("name", p.name().strip().replaceAll("\\s+", " ")).param("type", p.type().toUpperCase(Locale.ROOT))
                    .param("idNumber", p.idNumber() == null || p.idNumber().isBlank() ? null : p.idNumber().strip())
                    .param("price", prices[i]).update();
            // The seat is claimed in the one inventory; a seat taken meanwhile fails here (ex_seat_claim).
            jdbc.sql("""
                    INSERT INTO seat_claim (id, company_id, trip_id, seat_number, from_position, to_position,
                                            booking_passenger_id, expires_at)
                    VALUES (uuidv7(), :c, :trip, :seat, :from, :to, :p, :until)
                    """)
                    .param("c", companyId).param("trip", trip.id()).param("seat", p.seatNumber()).param("from", from)
                    .param("to", to).param("p", passengerId).param("until", Timestamp.from(heldUntil)).update();
        }
        audit.record("booking.held", "Booking", id, companyId, null,
                Map.of("seats", seats.size(), "channel", "ONLINE", "heldMinutes", HOLD_MINUTES));
        return new Held(booking(id), token);
    }

    @Transactional(readOnly = true)
    Booking view(UUID bookingId, String token) {
        requireToken(bookingId, token);
        return booking(bookingId);
    }

    /** The passenger lets the seats go (for example to choose others). */
    Booking release(UUID bookingId, String token) {
        requireToken(bookingId, token);
        int updated = jdbc.sql("""
                UPDATE booking SET status = 'RELEASED', closed_at = :now, version = version + 1
                 WHERE id = :id AND status = 'HELD'
                """).param("now", now()).param("id", bookingId).update();
        if (updated == 0) {
            throw new TicketingRuleException("This booking can no longer be released.");
        }
        releaseSeats(bookingId);
        audit.record("booking.released", "Booking", bookingId, companyOf(bookingId), null, null);
        return booking(bookingId);
    }

    /** Holds whose time is up: the seats were already free for others; this closes the booking. */
    int expireOverdue(UUID companyId) {
        List<UUID> overdue = jdbc.sql("""
                UPDATE booking SET status = 'EXPIRED', closed_at = :now, version = version + 1
                 WHERE company_id = :c AND status = 'HELD' AND held_until <= :now
                RETURNING id
                """).param("now", now()).param("c", companyId).query(UUID.class).list();
        overdue.forEach(this::releaseSeats);
        return overdue.size();
    }

    // --- helpers --------------------------------------------------------------------

    private record Open(TripDirectory.Trip trip, Instant closesAt) {
    }

    /** The trip is the company's, the company is listed, the trip is scheduled and online sales haven't closed. */
    /**
     * Before a payment prompt is sent: the company still sells online, and the bus is still
     * scheduled with online sales open. Locks the trip (FOR SHARE) until the payment is recorded.
     */
    void requireStillOnSale(UUID companyId, UUID tripId) {
        requireOnSale(companyId, tripId, true);
    }

    private Open requireOnSale(UUID companyId, UUID tripId, boolean lock) {
        OnlineSalesDirectory.Listing listing = online.listing(companyId)
                .orElseThrow(() -> new TicketingRuleException("This bus company isn't selling online at the moment."));
        TripDirectory.Trip trip = (lock ? trips.findForTicketing(tripId) : trips.find(tripId))
                .filter(t -> t.companyId().equals(companyId))
                .orElseThrow(() -> new TicketingRuleException("This trip isn't on sale online."));
        Instant closesAt = trip.departureAt().minus(Duration.ofMinutes(listing.cutoffMinutes()));
        if (!trip.scheduled() || !closesAt.isAfter(clock.instant())) {
            throw new TicketingRuleException("Online sales for this bus have closed. You may still find a seat at the ticket office.");
        }
        return new Open(trip, closesAt);
    }

    void releaseSeats(UUID bookingId) {
        jdbc.sql("""
                UPDATE seat_claim SET active = false
                 WHERE active AND booking_passenger_id IN (SELECT id FROM booking_passenger WHERE booking_id = :b)
                """).param("b", bookingId).update();
    }

    void requireToken(UUID bookingId, String token) {
        String stored = jdbc.sql("SELECT access_token_hash FROM booking WHERE id = :id").param("id", bookingId)
                .query(String.class).optional().orElseThrow(BookingNotFoundException::new);
        if (token == null || !MessageDigest.isEqual(stored.getBytes(StandardCharsets.US_ASCII),
                sha256(token).getBytes(StandardCharsets.US_ASCII))) {
            throw new BookingNotFoundException();   // same answer as an unknown booking
        }
    }

    Booking booking(UUID id) {
        record Head(UUID id, String reference, String status, UUID tripId, int from, int to, long total, Instant heldUntil,
                    String phone, UUID companyId, long version) {
        }
        Head h = jdbc.sql("""
                SELECT id, reference, status, trip_id, from_position, to_position, total_ngwee, held_until, contact_phone,
                       company_id, version
                  FROM booking WHERE id = :id
                """).param("id", id)
                .query((rs, n) -> new Head(rs.getObject("id", UUID.class), rs.getString("reference"), rs.getString("status"),
                        rs.getObject("trip_id", UUID.class), rs.getInt("from_position"), rs.getInt("to_position"),
                        rs.getLong("total_ngwee"), rs.getTimestamp("held_until").toInstant(), rs.getString("contact_phone"),
                        rs.getObject("company_id", UUID.class), rs.getLong("version")))
                .optional().orElseThrow(BookingNotFoundException::new);
        TripDirectory.Trip trip = trips.find(h.tripId()).orElseThrow();
        List<Seat> seats = jdbc.sql("""
                SELECT seat_number, passenger_name, passenger_type, price_ngwee FROM booking_passenger
                 WHERE booking_id = :id ORDER BY seat_number
                """).param("id", id)
                .query((rs, n) -> new Seat(rs.getInt("seat_number"), rs.getString("passenger_name"),
                        rs.getString("passenger_type"), Kwacha.of(rs.getLong("price_ngwee")))).list();
        // A hold whose time is up reads as expired straight away, before the clean-up job has run.
        String status = "HELD".equals(h.status()) && !h.heldUntil().isAfter(clock.instant()) ? "EXPIRED" : h.status();
        String duplicate = !"HELD".equals(status) && !"PAYING".equals(status) ? null : jdbc.sql("""
                SELECT reference FROM booking
                 WHERE trip_id = :trip AND contact_phone = :phone AND status = 'PAID' AND id <> :id
                 ORDER BY created_at DESC LIMIT 1
                """).param("trip", h.tripId()).param("phone", h.phone()).param("id", id).query(String.class).optional()
                .orElse(null);
        return new Booking(h.id(), h.reference(), status, h.tripId(), companyName(h.companyId()), trip.routeName(),
                stop(trip, h.from()).name(), stop(trip, h.to()).name(), at(trip, h.from()), at(trip, h.to()), seats,
                Kwacha.of(h.total()), h.heldUntil(), h.phone(), h.version(), issuedTickets(id), duplicate);
    }

    /** The tickets behind a ticket link (the controller found the booking by the link's hash). */
    @Transactional(readOnly = true)
    TicketSet ticketSet(UUID bookingId) {
        Booking b = booking(bookingId);
        TripDirectory.Trip trip = trips.find(b.tripId()).orElseThrow();
        return new TicketSet(b.reference(), b.status(), b.companyName(), b.routeName(), b.fromStop(), b.toStop(),
                b.departsAt(), b.arrivesAt(), trip.busRegistration(), b.tickets());
    }

    private List<IssuedTicket> issuedTickets(UUID bookingId) {
        return jdbc.sql("""
                SELECT reference, seat_number, passenger_name, passenger_type, status FROM ticket
                 WHERE booking_id = :b ORDER BY seat_number
                """).param("b", bookingId)
                .query((rs, n) -> new IssuedTicket(rs.getString("reference"), rs.getInt("seat_number"),
                        rs.getString("passenger_name"), rs.getString("passenger_type"), rs.getString("status")))
                .list();
    }

    private UUID companyOf(UUID bookingId) {
        return jdbc.sql("SELECT company_id FROM booking WHERE id = :id").param("id", bookingId).query(UUID.class).single();
    }

    private String companyName(UUID companyId) {
        return jdbc.sql("SELECT coalesce(nullif(trim(trading_name), ''), legal_name) FROM companies WHERE id = :id")
                .param("id", companyId).query(String.class).single();
    }

    private static TripDirectory.TripStop stop(TripDirectory.Trip trip, int position) {
        return trip.stopAt(position).orElseThrow();
    }

    private static Instant at(TripDirectory.Trip trip, int position) {
        return trip.departureAt().plus(Duration.ofMinutes(stop(trip, position).minutesFromStart()));
    }

    static String normalisePhone(@Nullable String raw) {
        String compact = raw == null ? "" : raw.replaceAll("[\\s()-]", "");
        String phone = compact.startsWith("+260") ? compact
                : compact.startsWith("260") ? "+" + compact
                : compact.startsWith("0") ? "+260" + compact.substring(1)
                : compact;
        if (!MOBILE.matcher(phone).matches()) {
            throw new TicketingRuleException("Enter a Zambian mobile number, for example 0977 123 456.");
        }
        return phone;
    }

    private static String newReference() {
        StringBuilder reference = new StringBuilder("BK");
        for (int i = 0; i < 8; i++) {
            reference.append(REFERENCE_ALPHABET[RANDOM.nextInt(REFERENCE_ALPHABET.length)]);
        }
        return reference.toString();
    }

    static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
