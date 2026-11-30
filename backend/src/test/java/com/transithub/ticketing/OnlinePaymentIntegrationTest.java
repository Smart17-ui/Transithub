package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.transithub.identity.Role;
import com.transithub.identity.TestUsers;
import com.transithub.marketplace.internal.TestMarketplace;
import com.transithub.operations.TestNetwork;
import com.transithub.shared.tenancy.PlatformScopeExtension;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Release 3 §5.3 and §5.5a: paying online, and the rules that protect the money
 * (AC-R3-PAY-01..03, AC-R3-SEC-01..04). Uses the test provider: a payer number ending
 * in 8 is declined, in 9 never answers, anything else is confirmed at once (tests).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class OnlinePaymentIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    private static final String BOOKINGS = "/api/v1/public/bookings";
    private static final String TOKEN = "X-Booking-Token";
    private static final UUID ONLINE_SELLER = UUID.fromString("00000000-0000-7000-8000-000000000001");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TestMarketplace marketplace;

    @Autowired
    private com.transithub.shared.storage.SecretSealer sealer;

    @Test
    void aConfirmedPaymentIssuesOnlineTicketsOnceToTheVerifiedAccountWithCommission() throws Exception {
        Fixture f = fixture(null);
        Held mary = hold(f, "0966 123 456", 14, 15);

        // The browser names only the network; the amount and the destination come from our records.
        pay(mary, "MTN_MOMO", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAYING"));
        Map<String, Object> payment = jdbc.sql("""
                SELECT p.amount_ngwee, p.payout_account_id, a.status AS account_status, a.company_id
                  FROM payment p JOIN company_payout_account a ON a.id = p.payout_account_id WHERE p.booking_id = :b
                """).param("b", mary.id()).query().singleRow();
        assertThat(payment.get("amount_ngwee")).isEqualTo(37000L);
        assertThat(payment.get("account_status")).isEqualTo("VERIFIED");
        assertThat(payment.get("company_id")).isEqualTo(f.net().company());

        check(mary).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        check(mary).andExpect(jsonPath("$.status").value("PAID"));            // a second check changes nothing
        List<Map<String, Object>> tickets = jdbc.sql("""
                SELECT seat_number, channel, sold_by, payment_method, price_ngwee, commission_ngwee, shift_id FROM ticket
                 WHERE booking_id = :b ORDER BY seat_number
                """).param("b", mary.id()).query().listOfRows();
        assertThat(tickets).hasSize(2);
        assertThat(((Number) tickets.get(0).get("seat_number")).intValue()).isEqualTo(14);
        assertThat(tickets.get(0)).containsEntry("channel", "ONLINE")
                .containsEntry("sold_by", ONLINE_SELLER).containsEntry("payment_method", "MTN_MOMO")
                .containsEntry("price_ngwee", 25000L).containsEntry("commission_ngwee", 1250L);
        assertThat(tickets.get(1)).containsEntry("price_ngwee", 12000L).containsEntry("commission_ngwee", 600L);
        assertThat(tickets.get(0).get("shift_id")).isNull();
        // The seats are the tickets' now: the counter still can't sell them.
        sell(f, 14).andExpect(status().isConflict());

        // 3e: one SMS for the booking, not one per ticket, with a sealed link that only shows the tickets.
        assertThat(outbox("booking:" + mary.id(), "booking.paid")).isEqualTo(1);
        Long perTicket = jdbc.sql("""
                SELECT count(*) FROM notification_outbox o JOIN ticket t ON o.recipient_user_id = 'ticket:' || t.id
                 WHERE t.booking_id = :b AND o.template = 'ticket.issued'
                """).param("b", mary.id()).query(Long.class).single();
        assertThat(perTicket).isZero();
        String sealed = jdbc.sql("""
                SELECT parameters ->> 'sealedToken' FROM notification_outbox
                 WHERE recipient_user_id = :r AND template = 'booking.paid'
                """).param("r", "booking:" + mary.id()).query(String.class).single();
        String link = sealer.unseal(sealed);
        assertThat(sealed).doesNotContain(link);
        String ticketPage = mockMvc.perform(get("/api/v1/public/tickets/" + link))         // no sign-in, no booking token
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tickets.length()").value(2))
                .andExpect(jsonPath("$.tickets[0].seatNumber").value(14))
                .andExpect(jsonPath("$.tickets[0].reference").value(org.hamcrest.Matchers.startsWith("TKT-")))
                .andReturn().getResponse().getContentAsString();
        assertThat(ticketPage).doesNotContain("+260966123456");                              // no phone on the page
        mockMvc.perform(get("/api/v1/public/tickets/" + link + "x")).andExpect(status().isNotFound());
        // The passenger's own page shows the tickets too.
        mockMvc.perform(get(BOOKINGS + "/" + mary.id()).header(TOKEN, mary.token()))
                .andExpect(jsonPath("$.tickets.length()").value(2));

        // AC-R3-DUP-01: booking the same trip again with the same phone warns before paying.
        Held again = hold(f, "0966 123 456", 20);
        mockMvc.perform(get(BOOKINGS + "/" + again.id()).header(TOKEN, again.token()))
                .andExpect(jsonPath("$.paidBookingOnSameTrip").isNotEmpty());
    }

    @Test
    void aNumberOnAnotherNetworkIsRefusedAndADeclinedPaymentCanBeTriedAgain() throws Exception {
        Fixture f = fixture(null);
        Held peter = hold(f, "0977 200 300", 3);
        pay(peter, "MTN_MOMO", null).andExpect(status().isUnprocessableContent());          // 097 is Airtel
        pay(peter, "AIRTEL_MONEY", null).andExpect(status().isOk());
        pay(peter, "AIRTEL_MONEY", null).andExpect(status().isUnprocessableContent());      // one payment at a time
        check(peter).andExpect(jsonPath("$.status").value("PAID"));

        Held ruth = hold(f, "0955 100 200", 4);
        pay(ruth, "ZAMTEL_MONEY", "0955 100 208").andExpect(status().isOk());                // R3-15; declined
        check(ruth).andExpect(jsonPath("$.status").value("HELD"));
        pay(ruth, "MTN_MOMO", "0966 100 201").andExpect(status().isOk());                    // a relative pays
        check(ruth).andExpect(jsonPath("$.status").value("PAID"));

        Held quiet = hold(f, "0966 300 400", 5);
        pay(quiet, "MTN_MOMO", "0966 300 409").andExpect(status().isOk());                   // never answers
        check(quiet).andExpect(jsonPath("$.status").value("PAYING"));
        Long issued = jdbc.sql("SELECT count(*) FROM ticket WHERE booking_id = :b").param("b", quiet.id()).query(Long.class).single();
        assertThat(issued).isZero();                                                         // pending is never paid

        mockMvc.perform(post(BOOKINGS + "/" + quiet.id() + "/payment").header(TOKEN, "guess")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"network\":\"MTN_MOMO\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aLatePaymentGetsAnotherSeatOrAFullRefundToTheNumberThatPaidOnly() throws Exception {
        // A small bus: 4 seats.
        Fixture f = fixture(1);
        Held late = hold(f, "0966 555 111", 2);
        pay(late, "MTN_MOMO", null).andExpect(status().isOk());
        lapse(f, late);
        sell(f, 2).andExpect(status().isCreated());                     // the counter sold seat 2 meanwhile
        check(late).andExpect(jsonPath("$.status").value("PAID"));
        Short given = jdbc.sql("SELECT seat_number FROM ticket WHERE booking_id = :b").param("b", late.id()).query(Short.class).single();
        assertThat(given).isEqualTo((short) 1);
        assertThat(outbox("booking:" + late.id(), "booking.seats-changed")).isEqualTo(1);

        Held tooLate = hold(f, "0966 555 222", 3);
        pay(tooLate, "MTN_MOMO", null).andExpect(status().isOk());
        lapse(f, tooLate);
        sell(f, 3).andExpect(status().isCreated());
        sell(f, 4).andExpect(status().isCreated());                     // now the bus is full
        check(tooLate).andExpect(jsonPath("$.status").value("REFUND_DUE"));
        assertThat(outbox("booking:" + tooLate.id(), "booking.refund-due")).isEqualTo(1);
        Map<String, Object> refund = jdbc.sql("SELECT id, amount_ngwee, basis FROM refund WHERE booking_id = :b")
                .param("b", tooLate.id()).query().singleRow();
        assertThat(refund).containsEntry("amount_ngwee", 25000L).containsEntry("basis", "LATE_PAYMENT");

        // R3-14: the refund goes back only to the MTN number that paid.
        String refundId = refund.get("id").toString();
        call(f.supervisor(), post("/api/v1/ticketing/refunds/" + refundId + "/decision"), "{\"version\":0,\"approve\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payToPhone").value("+260966555222"));
        call(f.agent(), post("/api/v1/ticketing/refunds/" + refundId + "/payment"), "{\"version\":1,\"method\":\"CASH\"}")
                .andExpect(status().isUnprocessableContent());
        call(f.agent(), post("/api/v1/ticketing/refunds/" + refundId + "/payment"),
                "{\"version\":1,\"method\":\"AIRTEL_MONEY\",\"reference\":\"AT123\"}")
                .andExpect(status().isUnprocessableContent());
        call(f.agent(), post("/api/v1/ticketing/refunds/" + refundId + "/payment"),
                "{\"version\":1,\"method\":\"MTN_MOMO\",\"reference\":\"MP123456\"}")
                .andExpect(status().isOk());
        String paidTo = jdbc.sql("SELECT paid_to FROM refund WHERE id = :id").param("id", UUID.fromString(refundId))
                .query(String.class).single();
        assertThat(paidTo).isEqualTo("+260966555222");
    }

    // --- set-up ----------------------------------------------------------------------------

    record Fixture(TestNetwork net, String trip, TestUsers.TestUser agent, TestUsers.TestUser supervisor) {
    }

    record Held(UUID id, String token) {
    }

    /** A listed company with a trip on sale; {@code rows} gives a small 2+2 bus instead of the 60-seat coach. */
    private Fixture fixture(Integer rows) throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post("/api/v1/ticketing/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250,"child":120}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        call(net.peter(), org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/ticketing/refund-policy"),
                "{\"version\":-1,\"bands\":[{\"hoursBefore\":0,\"percent\":100}]}").andExpect(status().isOk());
        UUID busType = rows == null ? net.coach() : net.smallBusType(mockMvc, rows);
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(2), busType))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        marketplace.list(net.company());
        marketplace.publish();
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser agent = users.inCompany(Role.TICKET_AGENT, net.company());
        call(agent, post("/api/v1/ticketing/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        return new Fixture(net, trip, agent, users.inCompany(Role.TICKET_SUPERVISOR, net.company()));
    }

    private Held hold(Fixture f, String phone, int... seats) throws Exception {
        StringBuilder passengers = new StringBuilder();
        for (int i = 0; i < seats.length; i++) {
            passengers.append(i == 0 ? "" : ",").append("""
                    {"seatNumber":%d,"name":"Passenger %d","type":"%s"}""".formatted(seats[i], seats[i], i == 1 ? "CHILD" : "ADULT"));
        }
        String body = mockMvc.perform(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content("""
                        {"tripId":"%s","fromPosition":0,"toPosition":3,"phone":"%s","passengers":[%s]}
                        """.formatted(f.trip(), phone, passengers)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return new Held(UUID.fromString(JsonPath.read(body, "$.booking.id")), JsonPath.read(body, "$.accessToken"));
    }

    private ResultActions pay(Held h, String network, String payerPhone) throws Exception {
        return mockMvc.perform(post(BOOKINGS + "/" + h.id() + "/payment").header(TOKEN, h.token()).contentType(MediaType.APPLICATION_JSON)
                .content(payerPhone == null ? "{\"network\":\"%s\"}".formatted(network)
                        : "{\"network\":\"%s\",\"payerPhone\":\"%s\"}".formatted(network, payerPhone)));
    }

    private ResultActions check(Held h) throws Exception {
        return mockMvc.perform(post(BOOKINGS + "/" + h.id() + "/check").header(TOKEN, h.token()));
    }

    /** The 10 minutes pass while the payment prompt waits on the phone. */
    private void lapse(Fixture f, Held h) {
        TenantContext.runAs(TenantScope.company(f.net().company()), () -> {
            jdbc.sql("UPDATE booking SET held_until = now() - interval '1 minute' WHERE id = :id").param("id", h.id()).update();
            jdbc.sql("""
                    UPDATE seat_claim SET expires_at = now() - interval '1 minute'
                     WHERE booking_passenger_id IN (SELECT id FROM booking_passenger WHERE booking_id = :id)
                    """).param("id", h.id()).update();
        });
    }

    private ResultActions sell(Fixture f, int seat) throws Exception {
        return call(f.agent(), post("/api/v1/ticketing/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":%d,"passengerName":"Counter %d",
                 "passengerPhone":"+260 977 000 001","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(f.trip(), seat, seat));
    }

    private long outbox(String recipient, String template) {
        return jdbc.sql("SELECT count(*) FROM notification_outbox WHERE recipient_user_id = :r AND template = :t")
                .param("r", recipient).param("t", template).query(Long.class).single();
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
