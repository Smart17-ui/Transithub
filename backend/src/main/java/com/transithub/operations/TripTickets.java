package com.transithub.operations;

import java.util.UUID;

/**
 * What the ticketing module says about a trip's tickets, so trip changes respect sold
 * seats (Release 2 A5, AC-R2-TRP-03) and a cancelled trip reaches its passengers
 * (R2-12). Implemented by ticketing; called inside the trip change's transaction.
 */
public interface TripTickets {

    /** Highest seat number held by a live (issued or boarded) ticket or an online hold; 0 when none. */
    int highestSeatInUse(UUID tripId);

    /** Whether any live ticket exists on the trip. */
    default boolean hasLiveTickets(UUID tripId) {
        return highestSeatInUse(tripId) > 0;
    }

    /** The company cancelled the trip: notify its passengers and list their tickets to be resolved. */
    void tripCancelled(UUID tripId, String reason);

    /** The bus has left: tickets not boarded become no-shows (AC-R2-BRD-02). */
    void tripDeparted(UUID tripId);

    /** Live tickets (issued or boarded) per trip, for trip lists; trips without tickets are absent. */
    default java.util.Map<UUID, Integer> liveTicketCounts(java.util.Collection<UUID> tripIds) {
        return java.util.Map.of();
    }
}
