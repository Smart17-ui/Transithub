package com.transithub.ticketing.internal;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.transithub.operations.TripTickets;
import com.transithub.shared.notification.NotificationOutbox;
import com.transithub.shared.notification.RecipientDirectory;

/**
 * Ticketing's answers to other modules: sold seats for trip changes (A5, AC-R2-TRP-03),
 * passengers to notify when the company cancels a trip (R2-12), and how to reach a
 * passenger by SMS ({@code ticket:<id>}). The outbox stores only that reference.
 */
@Component
class TicketingHooks implements TripTickets, RecipientDirectory {

    private final JdbcClient jdbc;
    private final NotificationOutbox outbox;

    TicketingHooks(JdbcClient jdbc, NotificationOutbox outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    @Override
    public int highestSeatInUse(UUID tripId) {
        // Tickets and online holds alike (seat_claim): a bus can't shrink under a passenger who is paying.
        return jdbc.sql("""
                SELECT coalesce(max(seat_number), 0) FROM seat_claim
                 WHERE trip_id = :trip AND active AND (expires_at IS NULL OR expires_at > clock_timestamp())
                """).param("trip", tripId).query(Integer.class).single();
    }

    /** Every passenger with a phone is told; their tickets appear on the "to be resolved" list (2e). */
    @Override
    public void tripCancelled(UUID tripId, String reason) {
        record Passenger(UUID ticketId, UUID companyId, String reference) {
        }
        List<Passenger> passengers = jdbc.sql("""
                SELECT id, company_id, reference FROM ticket
                 WHERE trip_id = :trip AND status = 'ISSUED' AND passenger_phone IS NOT NULL
                """).param("trip", tripId)
                .query((rs, n) -> new Passenger(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                        rs.getString("reference")))
                .list();
        for (Passenger p : passengers) {
            outbox.enqueue("ticket:" + p.ticketId(), "ticket.trip-cancelled",
                    Map.of("reference", p.reference(), "reason", reason), p.companyId());
        }
    }

    @Override
    public void tripDeparted(UUID tripId) {
        jdbc.sql("UPDATE ticket SET status = 'NO_SHOW', version = version + 1 WHERE trip_id = :trip AND status = 'ISSUED'")
                .param("trip", tripId).update();
    }

    @Override
    public java.util.Map<UUID, Integer> liveTicketCounts(java.util.Collection<UUID> tripIds) {
        if (tripIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<UUID, Integer> counts = new java.util.HashMap<>();
        jdbc.sql("""
                SELECT trip_id, count(*) AS n FROM ticket
                 WHERE trip_id IN (:trips) AND status IN ('ISSUED', 'BOARDED') GROUP BY trip_id
                """).param("trips", tripIds)
                .query((rs, n) -> counts.put(rs.getObject("trip_id", UUID.class), rs.getInt("n")))
                .list();
        return counts;
    }

    @Override
    public Optional<Contact> find(String recipient) {
        if (recipient.startsWith("booking:")) {
            return booking(recipient.substring("booking:".length()));
        }
        if (!recipient.startsWith("ticket:")) {
            return Optional.empty();
        }
        UUID id;
        try {
            id = UUID.fromString(recipient.substring("ticket:".length()));
        } catch (IllegalArgumentException notATicket) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT passenger_name, passenger_phone FROM ticket WHERE id = :id").param("id", id)
                .query((rs, n) -> new Contact(rs.getString("passenger_name"), null, rs.getString("passenger_phone")))
                .optional()
                .filter(c -> c.phone() != null);
    }

    /** An online booking's contact: the one phone given for the booking (R3-4). */
    private Optional<Contact> booking(String id) {
        UUID bookingId;
        try {
            bookingId = UUID.fromString(id);
        } catch (IllegalArgumentException notABooking) {
            return Optional.empty();
        }
        return jdbc.sql("""
                SELECT b.contact_phone, (SELECT p.passenger_name FROM booking_passenger p WHERE p.booking_id = b.id
                                          ORDER BY p.seat_number LIMIT 1) AS name
                  FROM booking b WHERE b.id = :id
                """).param("id", bookingId)
                .query((rs, n) -> new Contact(rs.getString("name"), null, rs.getString("contact_phone")))
                .optional();
    }
}
