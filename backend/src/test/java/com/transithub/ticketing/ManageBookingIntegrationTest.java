package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.ZoneId;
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

/** Release 3 §5.4: a passenger manages their booking with an SMS code (AC-R3-MNG-01..03; R3-6, R3-12). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class ManageBookingIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    private static final String MANAGE = "/api/v1/public/manage";
    private static final String SESSION = "X-Manage-Token";
    private static final String ONLINE_SELLER = "00000000-0000-7000-8000-000000000001";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TestMarketplace marketplace;

    @Autowired
    private SecretSealer sealer;

    @Test
    void theRightCodeOpensTheBookingToCancelATicketOrChangeAName() throws Exception {
        Paid mary = paidBooking("0966 700 800", 7, 8);

        // A wrong phone gets the same answer, and no SMS.
        code(mary.reference(), "0977 000 000").andExpect(status().isAccepted());
        assertThat(codesSent(mary)).isZero();
        code(mary.reference(), "0966 700 800").andExpect(status().isAccepted());
        assertThat(codesSent(mary)).isEqualTo(1);
        String code = sealer.unseal(jdbc.sql("""
                SELECT parameters ->> 'sealedToken' FROM notification_outbox WHERE recipient_user_id = :r AND template = 'booking.code'
                """).param("r", "booking:" + mary.id()).query(String.class).single());

        // A wrong code uses up a try; the right one opens a session.
        session(mary.reference(), "0966 700 800", code.equals("000000") ? "111111" : "000000")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("wrong-code"));
        Integer tries = jdbc.sql("SELECT attempts FROM booking_access_code WHERE booking_id = :b").param("b", mary.id())
                .query(Integer.class).single();
        assertThat(tries).isEqualTo(1);
        String token = JsonPath.read(session(mary.reference(), "0966 700 800", code)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.token");

        String view = mockMvc.perform(get(MANAGE + "/booking").header(SESSION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tickets.length()").value(2))
                .andExpect(jsonPath("$.tickets[0].canCancel").value(true))
                .andExpect(jsonPath("$.tickets[0].canChangeName").value(true))
                .andExpect(jsonPath("$.tickets[0].refundIfCancelled").value(250.0))
                .andReturn().getResponse().getContentAsString();
        String first = JsonPath.read(view, "$.tickets[0].reference");
        String second = JsonPath.read(view, "$.tickets[1].reference");

        // R3-12: a name change keeps the seat, and the old name stays in the history.
        mockMvc.perform(post(MANAGE + "/tickets/" + first + "/name").header(SESSION, token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Mary  Banda-Phiri\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tickets[0].name").value("Mary Banda-Phiri"))
                .andExpect(jsonPath("$.tickets[0].seatNumber").value(7));
        Long history = jdbc.sql("SELECT count(*) FROM ticket_name_change c JOIN ticket t ON t.id = c.ticket_id WHERE t.reference = :r")
                .param("r", first).query(Long.class).single();
        assertThat(history).isEqualTo(1);

        // R3-6: cancelling shows the policy refund, which waits for a supervisor.
        mockMvc.perform(post(MANAGE + "/tickets/" + second + "/cancellation").header(SESSION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tickets[1].status").value("CANCELLED"))
                .andExpect(jsonPath("$.tickets[1].refundStatus").value("REQUESTED"));
        String requestedBy = jdbc.sql("""
                SELECT r.requested_by::text FROM refund r JOIN ticket t ON t.id = r.ticket_id WHERE t.reference = :r
                """).param("r", second).query(String.class).single();
        assertThat(requestedBy).isEqualTo(ONLINE_SELLER);

        // Without the session, or for a ticket that isn't in this booking: no.
        mockMvc.perform(get(MANAGE + "/booking")).andExpect(status().isUnauthorized());
        Paid other = paidBooking("0966 700 900", 9);
        String otherTicket = jdbc.sql("SELECT reference FROM ticket WHERE booking_id = :b").param("b", other.id())
                .query(String.class).single();
        mockMvc.perform(post(MANAGE + "/tickets/" + otherTicket + "/cancellation").header(SESSION, token))
                .andExpect(status().isUnprocessableContent());

        // Names close with online sales.
        TenantContext.runAs(TenantScope.company(mary.company()), () ->
                jdbc.sql("UPDATE trip SET departure_at = now() + interval '30 minutes' WHERE id = :t")
                        .param("t", mary.trip()).update());
        mockMvc.perform(post(MANAGE + "/tickets/" + first + "/name").header(SESSION, token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Someone Else\"}"))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void afterFiveWrongTriesEvenTheRightCodeIsRefused() throws Exception {
        Paid peter = paidBooking("0966 710 810", 3);
        code(peter.reference(), "0966 710 810").andExpect(status().isAccepted());
        String code = sealer.unseal(jdbc.sql("""
                SELECT parameters ->> 'sealedToken' FROM notification_outbox WHERE recipient_user_id = :r AND template = 'booking.code'
                """).param("r", "booking:" + peter.id()).query(String.class).single());
        String wrong = code.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            session(peter.reference(), "0966 710 810", wrong).andExpect(status().isUnprocessableContent());
        }
        session(peter.reference(), "0966 710 810", code).andExpect(status().isUnprocessableContent());
        // An unknown reference looks the same as a wrong code.
        session("BKNOTREAL1", "0966 710 810", code).andExpect(jsonPath("$.code").value("wrong-code"));
    }

    // --- set-up ----------------------------------------------------------------------------

    record Paid(UUID id, String reference, UUID company, UUID trip) {
    }

    private Paid paidBooking(String phone, int... seats) throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post("/api/v1/ticketing/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250,"child":120}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        call(net.peter(), put("/api/v1/ticketing/refund-policy"), "{\"version\":-1,\"bands\":[{\"hoursBefore\":0,\"percent\":100}]}")
                .andExpect(status().isOk());
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(2), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        marketplace.list(net.company());
        marketplace.publish();
        new TestUsers(jdbc).inCompany(Role.TICKET_SUPERVISOR, net.company());
        StringBuilder passengers = new StringBuilder();
        for (int i = 0; i < seats.length; i++) {
            passengers.append(i == 0 ? "" : ",").append("{\"seatNumber\":%d,\"name\":\"Passenger %d\",\"type\":\"ADULT\"}"
                    .formatted(seats[i], seats[i]));
        }
        String held = mockMvc.perform(post("/api/v1/public/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                        {"tripId":"%s","fromPosition":0,"toPosition":3,"phone":"%s","passengers":[%s]}
                        """.formatted(trip, phone, passengers)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(held, "$.booking.id");
        String token = JsonPath.read(held, "$.accessToken");
        mockMvc.perform(post("/api/v1/public/bookings/" + id + "/payment").header("X-Booking-Token", token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"network\":\"MTN_MOMO\"}")).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/public/bookings/" + id + "/check").header("X-Booking-Token", token))
                .andExpect(jsonPath("$.status").value("PAID"));
        return new Paid(UUID.fromString(id), JsonPath.read(held, "$.booking.reference"), net.company(), UUID.fromString(trip));
    }

    private ResultActions code(String reference, String phone) throws Exception {
        return mockMvc.perform(post(MANAGE + "/code").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reference\":\"%s\",\"phone\":\"%s\"}".formatted(reference, phone)));
    }

    private ResultActions session(String reference, String phone, String code) throws Exception {
        return mockMvc.perform(post(MANAGE + "/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reference\":\"%s\",\"phone\":\"%s\",\"code\":\"%s\"}".formatted(reference, phone, code)));
    }

    private long codesSent(Paid p) {
        return jdbc.sql("SELECT count(*) FROM notification_outbox WHERE recipient_user_id = :r AND template = 'booking.code'")
                .param("r", "booking:" + p.id()).query(Long.class).single();
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
