package com.transithub.shared.notification;

import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit: what passengers receive (R2-3, R2-12) and the unused-account warning (SS-16). */
class TicketMessagesTest {

    private static final String APP = "https://transithub.example/";

    @Test
    void theSmsTicketHasEverythingNeededToBoardAndFitsOneMessageWhenShort() {
        NotificationMessages.Message m = NotificationMessages.render("ticket.issued", Map.of(
                "reference", "TKT-2026-000001", "company", "Kafue Express", "from", "Lusaka", "to", "Livingstone",
                "departsAt", "2026-12-01T04:00:00Z", "seat", 3, "price", "250.00"), "Mary Banda", APP, null);

        assertThat(m.sms())
                .contains("TKT-2026-000001", "Lusaka-Livingstone", "seat 3", "K250.00", "Tue 1 Dec, 06:00")
                .doesNotContain("T04:00");                       // Zambia time, not UTC
        assertThat(m.sms().length()).isLessThanOrEqualTo(160);
        assertThat(m.body()).startsWith("Hello Mary Banda,");
    }

    @Test
    void aCancelledTripTellsThePassengerTheirChoices() {
        NotificationMessages.Message m = NotificationMessages.render("ticket.trip-cancelled",
                Map.of("reference", "TKT-2026-000002", "reason", "Bus broke down"), "John", APP, null);
        assertThat(m.sms()).contains("TKT-2026-000002", "Bus broke down", "free", "full refund");
    }

    @Test
    void theUnusedAccountWarningGivesTheClosingDateInPlainWords() {
        NotificationMessages.Message m = NotificationMessages.render("account.unused-warning",
                Map.of("closesOn", "2027-02-14T08:00:00Z"), "Mutale", APP, null);
        assertThat(m.subject()).contains("14 February 2027");
        assertThat(m.body()).contains("start your application").contains(APP.replaceAll("/+$", ""));
    }

    @Test
    void anUnknownTemplateStillSendsSomethingSensible() {
        NotificationMessages.Message m = NotificationMessages.render("something.new", Map.of(), "Ruth", APP, null);
        assertThat(m.subject()).isEqualTo("Update from TransitHub");
    }
}
