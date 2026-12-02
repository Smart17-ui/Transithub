package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.marketplace.OnlineSalesDirectory;
import com.transithub.operations.TripDirectory;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;
import com.transithub.shared.notification.NotificationOutbox;
import com.transithub.shared.storage.SecretSealer;

/**
 * Release 3 step 3f: the passenger manages their own online booking without an account
 * (spec §5.4, AC-R3-MNG-01..03; R3-6, R3-12; BP-03 J). The booking reference and phone
 * number ask for a one-time SMS code; the right code opens a short manage session, in which
 * the passenger can cancel a ticket (refund by the company's policy, approved by a
 * supervisor, paid back only to the number that paid) or correct a name until online sales
 * close.
 *
 * <p>Against guessing: a wrong reference or phone gets the same answer as a right one (no SMS
 * is sent); a code lives {@value #CODE_MINUTES} minutes and allows {@value #MAX_ATTEMPTS} tries;
 * at most {@value #MAX_CODES} codes per booking per half hour; only hashes are stored.
 */
@Service
@Transactional
class ManageBookingService {

    static final int CODE_MINUTES = 10;
    static final int MAX_ATTEMPTS = 5;
    static final int MAX_CODES = 3;
    static final int SESSION_MINUTES = 30;

    record ManagedTicket(String reference, int seatNumber, String name, String type, String status, BigDecimal price,
                         @Nullable BigDecimal refundIfCancelled, boolean canCancel, boolean canChangeName,
                         @Nullable String refundStatus) {
    }

    record Managed(String reference, String companyName, String routeName, String fromStop, String toStop,
                   Instant departsAt, Instant arrivesAt, @Nullable String busRegistration, Instant changesUntil,
                   boolean requiresPassengerId, List<ManagedTicket> tickets) {
    }

    record Session(String token, Instant expiresAt) {
    }

    /** One answer for every wrong code, so nothing is learnt from it. */
    static class WrongCodeException extends RuntimeException {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final OnlineBookingService bookings;
    private final RefundService refunds;
    private final SalesService sales;
    private final TripDirectory trips;
    private final OnlineSalesDirectory online;
    private final NotificationOutbox outbox;
    private final SecretSealer sealer;
    private final AuditRecorder audit;
    private final Clock clock;

    ManageBookingService(JdbcClient jdbc, OnlineBookingService bookings, RefundService refunds, SalesService sales,
                         TripDirectory trips, OnlineSalesDirectory online, NotificationOutbox outbox, SecretSealer sealer,
                         AuditRecorder audit, Clock clock) {
        this.jdbc = jdbc;
        this.bookings = bookings;
        this.refunds = refunds;
        this.sales = sales;
        this.trips = trips;
        this.online = online;
        this.outbox = outbox;
        this.sealer = sealer;
        this.audit = audit;
        this.clock = clock;
    }

    // --- the SMS code ------------------------------------------------------------------

    /** Sends a code to the booking's phone, if the phone matches and the booking is paid. Says nothing either way. */
    void requestCode(UUID bookingId, String phone) {
        String normalised;
        try {
            normalised = OnlineBookingService.normalisePhone(phone);
        } catch (TicketingRuleException notAPhone) {
            return;
        }
        record Row(UUID companyId, String phone, String status, String reference) {
        }
        Row b = jdbc.sql("SELECT company_id, contact_phone, status, reference FROM booking WHERE id = :id FOR UPDATE")
                .param("id", bookingId)
                .query((rs, n) -> new Row(rs.getObject("company_id", UUID.class), rs.getString("contact_phone"),
                        rs.getString("status"), rs.getString("reference")))
                .single();
        if (!b.phone().equals(normalised) || !"PAID".equals(b.status())) {
            return;
        }
        long recent = jdbc.sql("""
                SELECT count(*) FROM booking_access_code WHERE booking_id = :b AND created_at > :since
                """).param("b", bookingId).param("since", Timestamp.from(clock.instant().minus(Duration.ofMinutes(30))))
                .query(Long.class).single();
        if (recent >= MAX_CODES) {
            return;
        }
        String code = "%06d".formatted(RANDOM.nextInt(1_000_000));
        jdbc.sql("""
                INSERT INTO booking_access_code (id, company_id, booking_id, code_hash, expires_at, created_at)
                VALUES (:id, :c, :b, :hash, :until, :now)
                """)
                .param("id", UuidV7.generate()).param("c", b.companyId()).param("b", bookingId)
                .param("hash", codeHash(bookingId, code))
                .param("until", Timestamp.from(clock.instant().plus(Duration.ofMinutes(CODE_MINUTES))))
                .param("now", now()).update();
        outbox.enqueue("booking:" + bookingId, "booking.code",
                Map.of("reference", b.reference(), "minutes", CODE_MINUTES, "sealedToken", sealer.seal(code)), b.companyId());
    }

    /** The right code (with the same phone) opens a manage session; a wrong one uses up a try. */
    @Transactional(noRollbackFor = WrongCodeException.class)
    Session startSession(UUID bookingId, String phone, String code) {
        String normalised;
        try {
            normalised = OnlineBookingService.normalisePhone(phone);
        } catch (TicketingRuleException notAPhone) {
            throw new WrongCodeException();
        }
        String contact = jdbc.sql("SELECT contact_phone FROM booking WHERE id = :id").param("id", bookingId)
                .query(String.class).single();
        record Code(UUID id, String hash, int attempts) {
        }
        Optional<Code> latest = jdbc.sql("""
                SELECT id, code_hash, attempts FROM booking_access_code
                 WHERE booking_id = :b AND used_at IS NULL AND expires_at > :now
                 ORDER BY created_at DESC LIMIT 1 FOR UPDATE
                """).param("b", bookingId).param("now", now())
                .query((rs, n) -> new Code(rs.getObject("id", UUID.class), rs.getString("code_hash"), rs.getInt("attempts")))
                .optional();
        if (latest.isEmpty() || latest.get().attempts() >= MAX_ATTEMPTS || !contact.equals(normalised)) {
            throw new WrongCodeException();
        }
        Code c = latest.get();
        jdbc.sql("UPDATE booking_access_code SET attempts = attempts + 1 WHERE id = :id").param("id", c.id()).update();
        boolean right = code != null && MessageDigest.isEqual(c.hash().getBytes(StandardCharsets.US_ASCII),
                codeHash(bookingId, code.strip()).getBytes(StandardCharsets.US_ASCII));
        if (!right) {
            throw new WrongCodeException();
        }
        String token = OnlineBookingService.newToken();
        Instant until = clock.instant().plus(Duration.ofMinutes(SESSION_MINUTES));
        jdbc.sql("""
                UPDATE booking_access_code SET used_at = :now, session_hash = :hash, session_expires_at = :until WHERE id = :id
                """).param("now", now()).param("hash", OnlineBookingService.sha256(token)).param("until", Timestamp.from(until))
                .param("id", c.id()).update();
        return new Session(token, until);
    }

    // --- managing -------------------------------------------------------------------------

    @Transactional(readOnly = true)
    Managed view(UUID bookingId) {
        OnlineBookingService.Booking b = bookings.booking(bookingId);
        TripDirectory.Trip trip = trips.find(b.tripId()).orElseThrow();
        Instant changesUntil = changesUntil(trip);
        // Each ticket on its own trip: a ticket moved after a cancellation (R2-12) is on another bus.
        Map<UUID, TripDirectory.Trip> tripsById = new java.util.HashMap<>(Map.of(trip.id(), trip));
        List<ManagedTicket> tickets = jdbc.sql("""
                SELECT t.id, t.trip_id, t.reference, t.seat_number, t.passenger_name, t.passenger_type, t.status, t.price_ngwee,
                       (SELECT r.status FROM refund r WHERE r.ticket_id = t.id ORDER BY r.requested_at DESC LIMIT 1) AS refund_status
                  FROM ticket t WHERE t.booking_id = :b ORDER BY t.sold_at, t.seat_number
                """).param("b", bookingId)
                .query((rs, n) -> {
                    boolean issued = "ISSUED".equals(rs.getString("status"));
                    UUID ticketId = rs.getObject("id", UUID.class);
                    TripDirectory.Trip on = tripsById.computeIfAbsent(rs.getObject("trip_id", UUID.class),
                            id -> trips.find(id).orElseThrow());
                    // A trip the company cancelled can still be cancelled by the passenger, in full (R2-12).
                    boolean cancellable = issued && ("CANCELLED".equals(on.status())
                            || (on.scheduled() && on.departureAt().isAfter(clock.instant())));
                    boolean renamable = issued && on.scheduled() && clock.instant().isBefore(changesUntil(on));
                    return new ManagedTicket(rs.getString("reference"), rs.getInt("seat_number"), rs.getString("passenger_name"),
                            rs.getString("passenger_type"), rs.getString("status"), Kwacha.of(rs.getLong("price_ngwee")),
                            cancellable ? refunds.quoteForPassenger(ticketId) : null,
                            cancellable, renamable, rs.getString("refund_status"));
                })
                .list();
        return new Managed(b.reference(), b.companyName(), b.routeName(), b.fromStop(), b.toStop(), b.departsAt(),
                b.arrivesAt(), trip.busRegistration(), changesUntil, sales.requiresPassengerId(trip.routeId()), tickets);
    }

    /** R3-6: cancel one ticket of the booking; the refund follows the company's policy. */
    Managed cancel(UUID bookingId, String ticketReference) {
        TicketRow t = ticketOf(bookingId, ticketReference);
        refunds.cancelByPassenger(t.companyId(), t.id(), t.version());
        return view(bookingId);
    }

    /** R3-12: correct or change a passenger's name (and ID) until online sales close; seat and fare type stay. */
    Managed changeName(UUID bookingId, String ticketReference, String newName, @Nullable String idNumber) {
        TicketRow t = ticketOf(bookingId, ticketReference);
        TripDirectory.Trip trip = trips.find(t.tripId()).orElseThrow();
        if (!"ISSUED".equals(t.status()) || !trip.scheduled() || !clock.instant().isBefore(changesUntil(trip))) {
            throw new TicketingRuleException("Names can be changed only until online sales close for this bus.");
        }
        String name = newName == null ? "" : newName.strip().replaceAll("\\s+", " ");
        if (name.isEmpty() || name.length() > 200) {
            throw new TicketingRuleException("Enter the passenger's full name.");
        }
        String id = idNumber == null || idNumber.isBlank() ? null : idNumber.strip().toUpperCase(Locale.ROOT);
        if ("ADULT".equals(t.type()) && id == null && sales.requiresPassengerId(trip.routeId())) {
            throw new TicketingRuleException("This route needs the new passenger's NRC or passport number.");
        }
        int updated = jdbc.sql("""
                UPDATE ticket SET passenger_name = :name, passenger_id_number = :idNumber, version = version + 1
                 WHERE id = :id AND version = :version AND status = 'ISSUED'
                """).param("name", name).param("idNumber", id).param("id", t.id()).param("version", t.version()).update();
        if (updated == 0) {
            throw new TicketingRuleException("This ticket was just changed. Please look again.");
        }
        jdbc.sql("""
                INSERT INTO ticket_name_change (id, company_id, ticket_id, old_name, new_name, old_id_number, new_id_number, changed_at)
                VALUES (:id, :c, :t, :old, :new, :oldId, :newId, :now)
                """).param("id", UuidV7.generate()).param("c", t.companyId()).param("t", t.id()).param("old", t.name())
                .param("new", name).param("oldId", t.idNumber()).param("newId", id).param("now", now()).update();
        audit.record("ticket.name-changed", "Ticket", t.id(), t.companyId(), "Changed online by the passenger",
                Map.of("reference", ticketReference));
        return view(bookingId);
    }

    // --- helpers --------------------------------------------------------------------------

    private record TicketRow(UUID id, UUID companyId, UUID tripId, String status, String name, @Nullable String idNumber,
                             String type, long version) {
    }

    /** Only the booking's own online tickets can be reached from its manage session. */
    private TicketRow ticketOf(UUID bookingId, String reference) {
        return jdbc.sql("""
                SELECT id, company_id, trip_id, status, passenger_name, passenger_id_number, passenger_type, version
                  FROM ticket WHERE booking_id = :b AND reference = :ref AND channel = 'ONLINE'
                """).param("b", bookingId).param("ref", reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT))
                .query((rs, n) -> new TicketRow(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                        rs.getObject("trip_id", UUID.class), rs.getString("status"), rs.getString("passenger_name"),
                        rs.getString("passenger_id_number"), rs.getString("passenger_type"), rs.getLong("version")))
                .optional().orElseThrow(() -> new TicketingRuleException("This ticket isn't part of your booking."));
    }

    private Instant changesUntil(TripDirectory.Trip trip) {
        return trip.departureAt().minus(Duration.ofMinutes(online.cutoffMinutes(trip.companyId())));
    }

    private static String codeHash(UUID bookingId, String code) {
        return OnlineBookingService.sha256(bookingId + ":" + code);
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
