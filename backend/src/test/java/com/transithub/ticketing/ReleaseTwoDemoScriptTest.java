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

import com.jayway.jsonpath.JsonPath;
import com.transithub.identity.Role;
import com.transithub.identity.TestUsers;
import com.transithub.operations.TestNetwork;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Release 2 demo script (spec §1), steps 3 to 10, end to end through the API:
 * fares and refund policy, a sale by MoMo, segment selling, a refund approved by a
 * supervisor, boarding and no-shows, cash-up, and a trip the company cancels.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class ReleaseTwoDemoScriptTest {

    private static final String T = "/api/v1/ticketing";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void theTicketOfficeDemo() throws Exception {
        // Steps 1-2: Kafue Express's people and network (Peter is the Operations Manager).
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser joseph = users.inCompany(Role.TICKET_AGENT, net.company());
        TestUsers.TestUser grace = users.inCompany(Role.TICKET_SUPERVISOR, net.company());
        TestUsers.TestUser moses = users.inCompany(Role.CONDUCTOR, net.company());
        LocalDate today = LocalDate.now(ZoneId.of("Africa/Lusaka"));

        // Step 3: fares and the refund policy.
        call(net.peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[
                  {"fromPosition":0,"toPosition":3,"adult":250,"child":125},
                  {"fromPosition":0,"toPosition":1,"adult":120},
                  {"fromPosition":1,"toPosition":3,"adult":150},
                  {"fromPosition":0,"toPosition":2,"adult":200}]}
                """.formatted(net.route(), today)).andExpect(status().isCreated());
        call(net.peter(), put(T + "/refund-policy"), """
                {"version":-1,"bands":[{"hoursBefore":2,"percent":50},{"hoursBefore":24,"percent":100}]}
                """).andExpect(status().isOk()).andExpect(jsonPath("$.bands[0].hoursBefore").value(24));

        // Step 4: two trips, the day after tomorrow at 06:00 and 14:00; ABC and its driver on the 06:00 (it can't leave without both, R4-2).
        String early = trip(net, today.plusDays(2) + "T06:00");
        String late = trip(net, today.plusDays(2) + "T14:00");
        call(net.peter(), post("/api/v1/trips/" + early + "/bus"), "{\"version\":0,\"busId\":\"%s\"}".formatted(net.bus()))
                .andExpect(status().isOk());
        net.driveWith(mockMvc, early, 1);

        // Step 5: Joseph opens his shift; Mary buys seat 3 by MTN MoMo.
        call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        String mary = id(sell(joseph, early, 3, 0, 3, "Mary Banda", "MTN_MOMO", "\"MP1128.0612.A1\""));

        // Step 6: seat 7 to John (Lusaka-Mazabuka) and to Ruth (Mazabuka-Livingstone), both cash.
        String john = id(sell(joseph, early, 7, 0, 1, "John Phiri", "CASH", null));
        String ruth = id(sell(joseph, early, 7, 1, 3, "Ruth Zulu", "CASH", null));
        sell(joseph, early, 3, 0, 2, "Too Late", "CASH", null).andExpect(status().isConflict());

        // Step 7: John cancels more than 24 h ahead: K120 back, approved by Grace, paid in cash.
        mockMvc.perform(get(T + "/tickets/" + john + "/refund-quote").with(joseph.token()))
                .andExpect(jsonPath("$.amount").value(120.00));
        String refund = JsonPath.read(call(joseph, post(T + "/tickets/" + john + "/cancellation"),
                        "{\"version\":0,\"reason\":\"Plans changed\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refund.amount").value(120.00))
                .andReturn().getResponse().getContentAsString(), "$.refund.id");
        call(joseph, post(T + "/refunds/" + refund + "/decision"), "{\"version\":0,\"approve\":true}")
                .andExpect(status().isForbidden());                       // agents don't approve refunds
        call(grace, post(T + "/refunds/" + refund + "/decision"), "{\"version\":0,\"approve\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        call(joseph, post(T + "/refunds/" + refund + "/payment"), "{\"version\":1,\"method\":\"CASH\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
        // The seat is on sale again for John's stretch.
        mockMvc.perform(get(T + "/trips/" + early + "/seats").with(joseph.token()).param("from", "0").param("to", "1"))
                .andExpect(jsonPath("$.taken[?(@ == 7)]").isEmpty());

        // Step 8: Moses boards Mary and Ruth (twice is harmless); the cancelled ticket can't board.
        call(moses, post(T + "/tickets/" + mary + "/boarding"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BOARDED"));
        call(moses, post(T + "/tickets/" + mary + "/boarding"), "").andExpect(status().isOk());
        call(moses, post(T + "/tickets/" + ruth + "/boarding"), "").andExpect(status().isOk());
        call(moses, post(T + "/tickets/" + john + "/boarding"), "").andExpect(status().isUnprocessableContent());
        mockMvc.perform(get(T + "/trips/" + early + "/tickets").with(moses.token())).andExpect(jsonPath("$", hasSize(3)));

        // Step 9: cash-up. Cash in K270 - K120 paid out = K150; one MoMo payment of K250.
        call(joseph, post(T + "/shifts/current/closing"), "{\"declaredCash\":150}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expectedCash").value(150.00))
                .andExpect(jsonPath("$.difference").value(0.00))
                .andExpect(jsonPath("$.mobilePayments", hasSize(1)))
                .andExpect(jsonPath("$.mobilePayments[0].reference").value("MP1128.0612.A1"));
        String shift = JsonPath.read(mockMvc.perform(get(T + "/shifts").with(grace.token()).param("status", "CLOSING"))
                .andReturn().getResponse().getContentAsString(), "$[0].id");
        call(grace, post(T + "/shifts/" + shift + "/confirmation"), "{\"version\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));

        // Step 10: the 14:00 is cancelled; its passengers are listed; one moves free, one gets everything back.
        call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        String anna = id(sell(joseph, late, 10, 0, 3, "Anna Mwale", "CASH", null));
        String ben = id(sell(joseph, late, 11, 0, 3, "Ben Tembo", "CASH", null));
        call(net.peter(), post("/api/v1/trips/" + late + "/cancellation"), "{\"version\":0,\"reason\":\"Bus broke down\"}")
                .andExpect(status().isOk());
        mockMvc.perform(get(T + "/to-resolve").with(joseph.token())).andExpect(jsonPath("$", hasSize(2)));
        call(joseph, post(T + "/tickets/" + anna + "/move"), "{\"version\":0,\"tripId\":\"%s\",\"seatNumber\":12}".formatted(early))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentMethod").value("MOVED"))
                .andExpect(jsonPath("$.price").value(250.00));
        call(joseph, post(T + "/tickets/" + ben + "/cancellation"), "{\"version\":0,\"reason\":\"Trip cancelled\"}")
                .andExpect(jsonPath("$.refund.amount").value(250.00))
                .andExpect(jsonPath("$.refund.basis").value("TRIP_CANCELLED"));
        mockMvc.perform(get(T + "/to-resolve").with(joseph.token())).andExpect(jsonPath("$", hasSize(0)));

        // The 06:00 departs: nobody else is waiting, so no no-shows besides the moved passenger, who hasn't boarded.
        call(moses, post("/api/v1/trips/" + early + "/departure"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEPARTED"));
        Long noShows = jdbc.sql("SELECT count(*) FROM ticket WHERE trip_id = :t AND status = 'NO_SHOW'")
                .param("t", UUID.fromString(early)).query(Long.class).single();
        org.assertj.core.api.Assertions.assertThat(noShows).isEqualTo(1);
    }

    @Test
    void nobodyApprovesTheirOwnRefundOrChecksTheirOwnCash() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser both = users.inCompany(Role.TICKET_AGENT, net.company());
        users.addRole(both, Role.TICKET_SUPERVISOR, net.company());
        LocalDate today = LocalDate.now(ZoneId.of("Africa/Lusaka"));
        call(net.peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250}]}
                """.formatted(net.route(), today)).andExpect(status().isCreated());
        call(net.peter(), put(T + "/refund-policy"), "{\"version\":-1,\"bands\":[{\"hoursBefore\":0,\"percent\":100}]}");
        String trip = trip(net, today.plusDays(2) + "T06:00");
        call(both, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        String ticket = id(sell(both, trip, 1, 0, 3, "Self Dealer", "CASH", null));
        String refund = JsonPath.read(call(both, post(T + "/tickets/" + ticket + "/cancellation"),
                "{\"version\":0,\"reason\":\"test\"}").andReturn().getResponse().getContentAsString(), "$.refund.id");

        call(both, post(T + "/refunds/" + refund + "/decision"), "{\"version\":0,\"approve\":true}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("separation-of-duties"));

        call(both, post(T + "/shifts/current/closing"), "{\"declaredCash\":240}")
                .andExpect(jsonPath("$.difference").value(-10.00));
        String shift = JsonPath.read(mockMvc.perform(get(T + "/shifts").with(both.token()).param("status", "CLOSING"))
                .andReturn().getResponse().getContentAsString(), "$[0].id");
        call(both, post(T + "/shifts/" + shift + "/confirmation"), "{\"version\":1,\"differenceReason\":\"Miscounted\"}")
                .andExpect(status().isForbidden());
    }

    private String trip(TestNetwork net, String departure) throws Exception {
        return id(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%s\",\"busTypeId\":\"%s\"}".formatted(net.route(), departure, net.coach()))
                .andExpect(status().isCreated()));
    }

    private ResultActions sell(TestUsers.TestUser agent, String trip, int seat, int from, int to, String name, String method,
                               String reference) throws Exception {
        return call(agent, post(T + "/sales"), """
                {"tripId":"%s","fromPosition":%d,"toPosition":%d,"seatNumber":%d,"passengerName":"%s",
                 "passengerPhone":"+260 977 555 010","passengerType":"ADULT","paymentMethod":"%s","paymentReference":%s}
                """.formatted(trip, from, to, seat, name, method, reference == null ? "null" : reference));
    }

    private ResultActions call(TestUsers.TestUser as,
                               org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                               String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String id(ResultActions result) throws Exception {
        return JsonPath.read(result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }
}
