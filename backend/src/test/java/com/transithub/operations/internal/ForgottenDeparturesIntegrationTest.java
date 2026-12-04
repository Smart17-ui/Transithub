package com.transithub.operations.internal;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** R2-13: a trip the conductor forgot to mark Departed is marked Departed two hours after its time. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class ForgottenDeparturesIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TripService trips;

    @Test
    void twoHoursAfterDepartureTheTripIsMarkedDepartedAndUnboardedPassengersAreNoShows() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post("/api/v1/ticketing/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        String forgotten = trip(net, 1);
        String late = trip(net, 2);
        String noCrew = trip(net, 3);
        crew(net, forgotten);
        crew(net, late);
        TestUsers.TestUser agent = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, net.company());
        call(agent, post("/api/v1/ticketing/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        String ticket = JsonPath.read(call(agent, post("/api/v1/ticketing/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":4,"passengerName":"Ruth",
                 "passengerPhone":"+260 977 000 004","passengerType":"ADULT","paymentMethod":"CASH"}""".formatted(forgotten))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");

        // One left three hours ago, the other an hour ago; nobody pressed Depart.
        TenantContext.runAs(TenantScope.company(net.company()), () -> {
            jdbc.sql("UPDATE trip SET departure_at = now() - interval '3 hours' WHERE id = :t").param("t", UUID.fromString(forgotten)).update();
            jdbc.sql("UPDATE trip SET departure_at = now() - interval '1 hour' WHERE id = :t").param("t", UUID.fromString(late)).update();
            jdbc.sql("UPDATE trip SET departure_at = now() - interval '3 hours' WHERE id = :t").param("t", UUID.fromString(noCrew)).update();
        });
        Integer marked = TenantContext.callAs(TenantScope.company(net.company()), () -> trips.departForgottenTrips(net.company(), 120));
        assertThat(marked).isEqualTo(1);

        String status = jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", UUID.fromString(forgotten)).query(String.class).single();
        assertThat(status).isEqualTo("DEPARTED");
        String ticketStatus = jdbc.sql("SELECT status FROM ticket WHERE id = :t").param("t", UUID.fromString(ticket)).query(String.class).single();
        assertThat(ticketStatus).isEqualTo("NO_SHOW");
        String stillScheduled = jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", UUID.fromString(late)).query(String.class).single();
        assertThat(stillScheduled).isEqualTo("SCHEDULED");   // within two hours the conductor can still board and depart
        String withoutCrew = jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", UUID.fromString(noCrew)).query(String.class).single();
        assertThat(withoutCrew).isEqualTo("SCHEDULED");      // no bus or driver: it can't have left (R4-2)

        // The manager sees which departures the conductor didn't record.
        String day = LocalDate.now(ZAMBIA).plusDays(1).toString();
        mockMvc.perform(get("/api/v1/trips").with(net.peter().token()).param("from", LocalDate.now(ZAMBIA).minusDays(1).toString()).param("to", day))
                .andExpect(jsonPath("$[?(@.id == '%s')].departureRecordedBySystem".formatted(forgotten)).value(true));
        Long audited = jdbc.sql("SELECT count(*) FROM audit_event WHERE entity_id = :t AND action = 'trip.departed-automatically'")
                .param("t", UUID.fromString(forgotten)).query(Long.class).single();
        assertThat(audited).isEqualTo(1);
    }

    /** A bus and a driver, so the trip may leave (R4-2). */
    private void crew(TestNetwork net, String trip) throws Exception {
        call(net.peter(), post("/api/v1/trips/" + trip + "/bus"), "{\"version\":0,\"busId\":\"%s\"}".formatted(net.bus()))
                .andExpect(status().isOk());
        net.driveWith(mockMvc, trip, 1);
    }

    private String trip(TestNetwork net, int daysAhead) throws Exception {
        return JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(daysAhead), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
