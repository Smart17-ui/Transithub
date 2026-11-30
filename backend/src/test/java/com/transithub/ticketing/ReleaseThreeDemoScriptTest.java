package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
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
import com.transithub.shared.storage.SecretSealer;
import com.transithub.shared.tenancy.PlatformScopeExtension;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Release 3 demo script (spec §1), step by step, as the definition of done: a bus company
 * sells online to passengers without accounts, on the same seats as its ticket office, with
 * the money protections of §5.5a. Only the test payment provider stands in for real money.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class ReleaseThreeDemoScriptTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    private static final String T = "/api/v1/ticketing";
    private static final String BOOKINGS = "/api/v1/public/bookings";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TestMarketplace marketplace;

    @Autowired
    private SecretSealer sealer;

    @Test
    void releaseThreeDemo() throws Exception {
        // Kafue Express runs its ticket office on TransitHub (Release 2).
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        UUID kafue = net.company();
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser mutale = users.inCompany(Role.COMPANY_ADMINISTRATOR, kafue);
        TestUsers.TestUser joseph = users.inCompany(Role.TICKET_AGENT, kafue);
        TestUsers.TestUser grace = users.inCompany(Role.TICKET_SUPERVISOR, kafue);
        TestUsers.TestUser moses = users.inCompany(Role.CONDUCTOR, kafue);
        TestUsers.TestUser ruth = users.platform(Role.VERIFICATION_OFFICER);
        jdbc.sql("UPDATE companies SET contact_phone = '+260 211 250 000' WHERE id = :c").param("c", kafue).update();
        call(net.peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250,"child":120}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        call(net.peter(), put(T + "/refund-policy"), "{\"version\":-1,\"bands\":[{\"hoursBefore\":24,\"percent\":100},{\"hoursBefore\":0,\"percent\":50}]}")
                .andExpect(status().isOk());
        LocalDate tomorrow = LocalDate.now(ZAMBIA).plusDays(2);   // more than 24 hours away, so a full refund
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(), tomorrow, net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());

        // 1. Payout account: Mutale adds the company's MTN MoMo account; Ruth phones the company and verifies it.
        String account = JsonPath.read(call(mutale, post("/api/v1/company/online-sales/payout-account"), """
                {"method":"MTN_MOMO","accountNumber":"0966 250 000","holderKind":"COMPANY","holderName":"Kafue Express Coaches Ltd"}
                """).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        call(ruth, post("/api/v1/payout-accounts/" + account + "/decision"),
                "{\"version\":0,\"verify\":true,\"phoneConfirmedWith\":\"Mutale Phiri, director\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.account.status").value("VERIFIED"));

        // 2. Online sales on, 1 hour cut-off, 5% commission.
        call(mutale, put("/api/v1/company/online-sales"), "{\"version\":-1,\"enabled\":true,\"cutoffMinutes\":60}")
                .andExpect(jsonPath("$.listed").value(true)).andExpect(jsonPath("$.commissionRatePercent").value(5.0));

        // 3. Mary searches; a seat Joseph sold at the counter is already taken.
        sell(joseph, trip, 3).andExpect(status().isCreated());
        marketplace.publish();
        mockMvc.perform(get("/api/v1/public/trips").param("from", "Lusaka").param("to", "Livingstone").param("date", tomorrow.toString()))
                .andExpect(jsonPath("$[?(@.tripId == '%s')].freeSeats".formatted(trip)).value(59))
                .andExpect(jsonPath("$[?(@.tripId == '%s')].adultFare".formatted(trip)).value(250.0));

        // 4. Mary holds 14 (herself) and 15 (her son) for 10 minutes; Joseph now sees them taken.
        Held mary = hold(trip, "0966 123 456", new int[] {14, 15}, new String[] {"Mary Banda", "Chanda Banda"});
        mockMvc.perform(get(T + "/trips/" + trip + "/seats").with(joseph.token()).param("from", "0").param("to", "3"))
                .andExpect(jsonPath("$.taken").value(org.hamcrest.Matchers.hasItems(3, 14, 15)));

        // 5-6. She pays with MTN MoMo; the payment is confirmed; two online tickets, 5% of K370 = K18.50.
        pay(mary, "MTN_MOMO").andExpect(jsonPath("$.status").value("PAYING"));
        check(mary).andExpect(jsonPath("$.status").value("PAID")).andExpect(jsonPath("$.tickets.length()").value(2));
        Long commission = jdbc.sql("SELECT sum(commission_ngwee) FROM ticket WHERE booking_id = :b").param("b", mary.id())
                .query(Long.class).single();
        assertThat(commission).isEqualTo(1850L);
        assertThat(outbox("booking:" + mary.id(), "booking.paid")).isEqualTo(1);

        // 7. Peter's hold runs out while he pays; Joseph sells his seat; Peter still gets a seat and an SMS.
        Held peter = hold(trip, "0977 222 333", new int[] {20}, new String[] {"Peter Mwale"});
        pay(peter, "AIRTEL_MONEY").andExpect(status().isOk());
        TenantContext.runAs(TenantScope.company(kafue), () -> {
            jdbc.sql("UPDATE booking SET held_until = now() - interval '1 minute' WHERE id = :id").param("id", peter.id()).update();
            jdbc.sql("UPDATE seat_claim SET expires_at = now() - interval '1 minute' WHERE booking_passenger_id IN "
                    + "(SELECT id FROM booking_passenger WHERE booking_id = :id)").param("id", peter.id()).update();
        });
        sell(joseph, trip, 20).andExpect(status().isCreated());
        check(peter).andExpect(jsonPath("$.status").value("PAID"));
        Short peterSeat = jdbc.sql("SELECT seat_number FROM ticket WHERE booking_id = :b").param("b", peter.id()).query(Short.class).single();
        assertThat(peterSeat).isNotEqualTo((short) 20);
        assertThat(outbox("booking:" + peter.id(), "booking.seats-changed")).isEqualTo(1);

        // 8. Mary corrects her surname with an SMS code.
        String marySession = manageSession(mary, "0966 123 456");
        String maryTicket = jdbc.sql("SELECT reference FROM ticket WHERE booking_id = :b AND seat_number = 14").param("b", mary.id())
                .query(String.class).single();
        mockMvc.perform(post("/api/v1/public/manage/tickets/" + maryTicket + "/name").header("X-Manage-Token", marySession)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Mary Banda-Phiri\"}"))
                .andExpect(jsonPath("$.tickets[0].name").value("Mary Banda-Phiri"))
                .andExpect(jsonPath("$.tickets[0].seatNumber").value(14));

        // 9. Peter cancels online (more than 24 hours ahead: K250 back). Grace approves; Joseph pays it to Peter's Airtel number only.
        String peterSession = manageSession(peter, "0977 222 333");
        String peterTicket = jdbc.sql("SELECT reference FROM ticket WHERE booking_id = :b").param("b", peter.id()).query(String.class).single();
        mockMvc.perform(post("/api/v1/public/manage/tickets/" + peterTicket + "/cancellation").header("X-Manage-Token", peterSession))
                .andExpect(jsonPath("$.tickets[0].status").value("CANCELLED"));
        String refund = jdbc.sql("SELECT r.id::text FROM refund r JOIN ticket t ON t.id = r.ticket_id WHERE t.reference = :r")
                .param("r", peterTicket).query(String.class).single();
        call(grace, post(T + "/refunds/" + refund + "/decision"), "{\"version\":0,\"approve\":true}")
                .andExpect(jsonPath("$.amount").value(250.0)).andExpect(jsonPath("$.payToPhone").value("+260977222333"));
        call(joseph, post(T + "/refunds/" + refund + "/payment"), "{\"version\":1,\"method\":\"CASH\"}")
                .andExpect(status().isUnprocessableContent());
        call(joseph, post(T + "/refunds/" + refund + "/payment"), "{\"version\":1,\"method\":\"AIRTEL_MONEY\",\"reference\":\"AT55442\"}")
                .andExpect(status().isOk());

        // 10. Moses boards online passengers like any others; reports split the channels; the statement nets the reversal.
        List<String> onBoard = JsonPath.read(mockMvc.perform(get(T + "/trips/" + trip + "/tickets").with(moses.token()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$[*].passengerName");
        assertThat(onBoard).contains("Mary Banda-Phiri", "Chanda Banda");
        String today = LocalDate.now(ZAMBIA).toString();
        mockMvc.perform(get(T + "/reports").with(grace.token()).param("from", today).param("to", today))
                .andExpect(jsonPath("$.byChannel[?(@.channel == 'ONLINE')].tickets").value(3))
                .andExpect(jsonPath("$.byChannel[?(@.channel == 'COUNTER')].tickets").value(2));
        mockMvc.perform(get(T + "/commission-statement").with(grace.token()).param("month", today.substring(0, 7)))
                .andExpect(jsonPath("$.totals.commission").value(31.0))       // K18.50 (Mary) + K12.50 (Peter)
                .andExpect(jsonPath("$.totals.reversed").value(12.5))         // Peter's refund paid in full
                .andExpect(jsonPath("$.totals.netDue").value(18.5));
    }

    // --- helpers -----------------------------------------------------------------------------

    record Held(UUID id, String token) {
    }

    private Held hold(String trip, String phone, int[] seats, String[] names) throws Exception {
        StringBuilder passengers = new StringBuilder();
        for (int i = 0; i < seats.length; i++) {
            passengers.append(i == 0 ? "" : ",").append("{\"seatNumber\":%d,\"name\":\"%s\",\"type\":\"%s\"}"
                    .formatted(seats[i], names[i], i == 1 ? "CHILD" : "ADULT"));
        }
        String body = mockMvc.perform(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content("""
                        {"tripId":"%s","fromPosition":0,"toPosition":3,"phone":"%s","passengers":[%s]}
                        """.formatted(trip, phone, passengers)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.booking.status").value("HELD"))
                .andReturn().getResponse().getContentAsString();
        return new Held(UUID.fromString(JsonPath.read(body, "$.booking.id")), JsonPath.read(body, "$.accessToken"));
    }

    private ResultActions pay(Held h, String network) throws Exception {
        return mockMvc.perform(post(BOOKINGS + "/" + h.id() + "/payment").header("X-Booking-Token", h.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"network\":\"%s\"}".formatted(network)));
    }

    private ResultActions check(Held h) throws Exception {
        return mockMvc.perform(post(BOOKINGS + "/" + h.id() + "/check").header("X-Booking-Token", h.token()));
    }

    private String manageSession(Held h, String phone) throws Exception {
        String reference = jdbc.sql("SELECT reference FROM booking WHERE id = :id").param("id", h.id()).query(String.class).single();
        mockMvc.perform(post("/api/v1/public/manage/code").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reference\":\"%s\",\"phone\":\"%s\"}".formatted(reference, phone))).andExpect(status().isAccepted());
        String code = sealer.unseal(jdbc.sql("""
                SELECT parameters ->> 'sealedToken' FROM notification_outbox WHERE recipient_user_id = :r AND template = 'booking.code'
                """).param("r", "booking:" + h.id()).query(String.class).single());
        return JsonPath.read(mockMvc.perform(post("/api/v1/public/manage/session").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reference\":\"%s\",\"phone\":\"%s\",\"code\":\"%s\"}".formatted(reference, phone, code)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.token");
    }

    private ResultActions sell(TestUsers.TestUser agent, String trip, int seat) throws Exception {
        return call(agent, post(T + "/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":%d,"passengerName":"Counter %d",
                 "passengerPhone":"+260 977 000 001","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(trip, seat, seat));
    }

    private long outbox(String recipient, String template) {
        return jdbc.sql("SELECT count(*) FROM notification_outbox WHERE recipient_user_id = :r AND template = :t")
                .param("r", recipient).param("t", template).query(Long.class).single();
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
