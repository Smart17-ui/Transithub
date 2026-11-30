package com.transithub.ticketing;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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

/** Release 3 §5.2: online holds and the counter share one set of seats (AC-R3-SRC-02, AC-R3-HLD-01/02). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class OnlineHoldIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    private static final String BOOKINGS = "/api/v1/public/bookings";
    private static final String TOKEN = "X-Booking-Token";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TestMarketplace marketplace;

    @Test
    void aSeatHeldOnlineCannotBeSoldAtTheCounterAndACounterSaleCannotBeHeld() throws Exception {
        Fixture f = fixture();
        sell(f, 5).andExpect(status().isCreated());

        // The passenger sees seat 5 taken, live, and can't hold it.
        mockMvc.perform(get("/api/v1/public/trips/" + f.trip() + "/seats").param("from", "0").param("to", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taken[0]").value(5))
                .andExpect(jsonPath("$.adultFare").value(250.0))
                .andExpect(jsonPath("$.holdMinutes").value(10));
        hold(f, "0966 123 456", 5).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("seat-taken"));

        // Mary holds 14 (adult) and 15 (child) for 10 minutes.
        String held = hold(f, "0966 123 456", 14, 15)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.booking.status").value("HELD"))
                .andExpect(jsonPath("$.booking.reference").value(org.hamcrest.Matchers.startsWith("BK")))
                .andExpect(jsonPath("$.booking.total").value(370.0))
                .andExpect(jsonPath("$.booking.contactPhone").value("+260966123456"))
                .andReturn().getResponse().getContentAsString();
        Instant until = Instant.parse(JsonPath.read(held, "$.booking.heldUntil"));
        assertThat(until).isBetween(Instant.now().plus(9, ChronoUnit.MINUTES), Instant.now().plus(11, ChronoUnit.MINUTES));

        // The counter can't sell seat 14, and its seat map shows 14 and 15 taken.
        sell(f, 14).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("seat-taken"));
        mockMvc.perform(get("/api/v1/ticketing/trips/" + f.trip() + "/seats").with(f.agent().token()).param("from", "0").param("to", "3"))
                .andExpect(jsonPath("$.taken").value(org.hamcrest.Matchers.hasItems(5, 14, 15)));

        // The booking opens only with its token; anything else looks like no booking at all.
        String id = JsonPath.read(held, "$.booking.id");
        String token = JsonPath.read(held, "$.accessToken");
        mockMvc.perform(get(BOOKINGS + "/" + id).header(TOKEN, token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.seats.length()").value(2));
        mockMvc.perform(get(BOOKINGS + "/" + id)).andExpect(status().isNotFound());
        mockMvc.perform(get(BOOKINGS + "/" + id).header(TOKEN, "guess")).andExpect(status().isNotFound());
    }

    @Test
    void anExpiredHoldNoLongerBlocksTheSeatAndAReleasedOneFreesItAtOnce() throws Exception {
        Fixture f = fixture();
        String held = hold(f, "0977 111 222", 20).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(held, "$.booking.id");
        // Ten minutes pass.
        TenantContext.runAs(TenantScope.company(f.net().company()), () -> {
            jdbc.sql("UPDATE booking SET held_until = now() - interval '1 minute' WHERE id = :id")
                    .param("id", UUID.fromString(id)).update();
            jdbc.sql("UPDATE seat_claim SET expires_at = now() - interval '1 minute' WHERE trip_id = :t AND expires_at IS NOT NULL")
                    .param("t", UUID.fromString(f.trip())).update();
        });
        sell(f, 20).andExpect(status().isCreated());
        mockMvc.perform(get(BOOKINGS + "/" + id).header(TOKEN, (String) JsonPath.read(held, "$.accessToken")))
                .andExpect(jsonPath("$.status").value("EXPIRED"));

        // Peter changes his mind and lets seat 21 go; the counter can sell it straight away.
        String peter = hold(f, "0977 333 444", 21).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mockMvc.perform(post(BOOKINGS + "/" + JsonPath.read(peter, "$.booking.id") + "/release")
                        .header(TOKEN, (String) JsonPath.read(peter, "$.accessToken")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"));
        sell(f, 21).andExpect(status().isCreated());
    }

    @Test
    void holdsFollowTheRules() throws Exception {
        Fixture f = fixture();
        // One seat per passenger, a Zambian mobile number, at most two unpaid bookings per phone.
        hold(f, "0966 555 000", 30, 30).andExpect(status().isUnprocessableContent());
        hold(f, "12345", 31).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("ticketing-rule"));
        hold(f, "0966 555 000", 32).andExpect(status().isCreated());
        hold(f, "0966 555 000", 33).andExpect(status().isCreated());
        hold(f, "+260 966 555 000", 34).andExpect(status().isUnprocessableContent());

        // A company that isn't listed has no trips on sale online.
        TestNetwork other = TestNetwork.create(mockMvc, jdbc);
        String unlisted = trip(other);
        mockMvc.perform(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content(body(unlisted, "0966 555 111", 1)))
                .andExpect(status().isUnprocessableContent());
    }

    // --- set-up ----------------------------------------------------------------------------

    record Fixture(TestNetwork net, String trip, TestUsers.TestUser agent) {
    }

    private Fixture fixture() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post("/api/v1/ticketing/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250,"child":120}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        String trip = trip(net);
        marketplace.list(net.company());
        marketplace.publish();
        TestUsers.TestUser agent = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, net.company());
        call(agent, post("/api/v1/ticketing/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        return new Fixture(net, trip, agent);
    }

    private String trip(TestNetwork net) throws Exception {
        return JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(2), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private ResultActions hold(Fixture f, String phone, int... seats) throws Exception {
        return mockMvc.perform(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content(body(f.trip(), phone, seats)));
    }

    private static String body(String trip, String phone, int... seats) {
        StringBuilder passengers = new StringBuilder();
        for (int i = 0; i < seats.length; i++) {
            passengers.append(i == 0 ? "" : ",").append("""
                    {"seatNumber":%d,"name":"Passenger %d","type":"%s"}""".formatted(seats[i], seats[i], i == 1 ? "CHILD" : "ADULT"));
        }
        return """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"phone":"%s","passengers":[%s]}
                """.formatted(trip, phone, passengers);
    }

    private ResultActions sell(Fixture f, int seat) throws Exception {
        return call(f.agent(), post("/api/v1/ticketing/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":%d,"passengerName":"Counter %d",
                 "passengerPhone":"+260 977 000 001","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(f.trip(), seat, seat));
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
