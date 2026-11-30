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
import com.transithub.operations.TestNetwork;
import com.transithub.shared.tenancy.PlatformScopeExtension;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** R2-14: a shift left open never mixes two days, shows as overdue, and can be closed for an absent agent. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class ForgottenShiftIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    private static final String T = "/api/v1/ticketing";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void yesterdaysOpenShiftBlocksSellingIsOverdueAndCanBeClosedByASupervisorThenConfirmedBySomeoneElse() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(2), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser joseph = users.inCompany(Role.TICKET_AGENT, net.company());
        TestUsers.TestUser grace = users.inCompany(Role.TICKET_SUPERVISOR, net.company());
        TestUsers.TestUser admin = users.inCompany(Role.COMPANY_ADMINISTRATOR, net.company());
        String shift = JsonPath.read(call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        sell(joseph, trip, 1).andExpect(status().isCreated());                       // K250 cash on Monday

        // Joseph forgot to close Monday's shift; it is now Tuesday.
        TenantContext.runAs(TenantScope.company(net.company()), () ->
                jdbc.sql("UPDATE sales_shift SET opened_at = now() - interval '1 day' WHERE id = :id")
                        .param("id", UUID.fromString(shift)).update());
        sell(joseph, trip, 2).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("is still open")));

        // It shows as overdue to the supervisor.
        mockMvc.perform(get(T + "/shifts").with(grace.token()).param("status", "OVERDUE"))
                .andExpect(jsonPath("$[?(@.id == '%s')].overdue".formatted(shift)).value(true));

        // Joseph is absent: Grace counts the drawer and closes it for him, with a reason.
        call(grace, post(T + "/shifts/" + shift + "/closing-on-behalf"), "{\"version\":0,\"declaredCash\":250}")
                .andExpect(status().isBadRequest());                                          // a reason is required
        call(grace, post(T + "/shifts/" + shift + "/closing-on-behalf"),
                "{\"version\":0,\"declaredCash\":250,\"reason\":\"Joseph is off sick; drawer counted with the office manager\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSING"))
                .andExpect(jsonPath("$.closedOnBehalfBy").isNotEmpty());

        // Grace counted it, so she can't confirm it; the Company Administrator can.
        call(grace, post(T + "/shifts/" + shift + "/confirmation"), "{\"version\":1}").andExpect(status().isForbidden());
        call(admin, post(T + "/shifts/" + shift + "/confirmation"), "{\"version\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));

        // Joseph starts Tuesday's shift and sells again.
        call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        sell(joseph, trip, 2).andExpect(status().isCreated());
    }

    @Test
    void theAdministratorConfirmsOnlyShiftsASupervisorClosedForAnAgent() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser joseph = users.inCompany(Role.TICKET_AGENT, net.company());
        TestUsers.TestUser admin = users.inCompany(Role.COMPANY_ADMINISTRATOR, net.company());
        String shift = JsonPath.read(call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        call(joseph, post(T + "/shifts/current/closing"), "{\"declaredCash\":0}").andExpect(status().isOk());
        call(admin, post(T + "/shifts/" + shift + "/confirmation"), "{\"version\":1}").andExpect(status().isForbidden());
    }

    private ResultActions sell(TestUsers.TestUser agent, String trip, int seat) throws Exception {
        return call(agent, post(T + "/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":%d,"passengerName":"Passenger %d",
                 "passengerPhone":"+260 977 000 0%02d","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(trip, seat, seat, seat));
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
