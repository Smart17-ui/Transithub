package com.transithub.marketplace;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 3 §5.2: anyone can find listed companies' trips, with fares and free seats (AC-R3-SRC-01/02). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class MarketplaceSearchIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TestMarketplace marketplace;

    @Test
    void aPassengerFindsAListedCompanysTripWithItsFareAndTheSeatsFreeForTheirStretch() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        LocalDate day = LocalDate.now(ZAMBIA).plusDays(2);
        fares(net);
        String trip = trip(net, day.atTime(6, 0));
        marketplace.list(net.company());
        // At the counter: seat 1 Lusaka→Mazabuka (overlaps Lusaka→Choma), seat 2 Choma→Livingstone (does not).
        TestUsers.TestUser agent = agent(net);
        sell(agent, trip, 0, 1, 1, "Chipo Mwale");
        sell(agent, trip, 2, 3, 2, "Bwalya Zulu");
        marketplace.publish();

        String body = mockMvc.perform(get("/api/v1/public/trips")          // no sign-in
                        .param("from", "lusaka").param("to", "Choma").param("date", day.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.tripId == '%s')].fromStop".formatted(trip)).value("Lusaka Intercity"))
                .andExpect(jsonPath("$[?(@.tripId == '%s')].toTown".formatted(trip)).value("Choma"))
                .andExpect(jsonPath("$[?(@.tripId == '%s')].adultFare".formatted(trip)).value(200.0))
                .andExpect(jsonPath("$[?(@.tripId == '%s')].childFare".formatted(trip)).value(100.0))
                .andExpect(jsonPath("$[?(@.tripId == '%s')].freeSeats".formatted(trip)).value(59))
                .andExpect(jsonPath("$[?(@.tripId == '%s')].seatCount".formatted(trip)).value(60))
                .andReturn().getResponse().getContentAsString();
        // Arrival at Choma is 240 minutes after leaving Lusaka.
        assertThat(JsonPath.<java.util.List<String>>read(body, "$[?(@.tripId == '%s')].arrivesAt".formatted(trip)).getFirst())
                .startsWith(day + "T08:00");
        // Nothing about passengers is public.
        assertThat(body).doesNotContain("Chipo").doesNotContain("Bwalya");

        mockMvc.perform(get("/api/v1/public/towns"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@ == 'Livingstone')]").isNotEmpty());
    }

    @Test
    void unlistedCompaniesClosedTripsAndUnpricedStretchesAreNotShown() throws Exception {
        LocalDate day = LocalDate.now(ZAMBIA).plusDays(3);
        // Not listed: no verified payout account.
        TestNetwork hidden = TestNetwork.create(mockMvc, jdbc);
        fares(hidden);
        String hiddenTrip = trip(hidden, day.atTime(7, 0));
        // Listed, but one trip leaves within the cut-off and the Mazabuka→Choma stretch has no fare.
        TestNetwork shown = TestNetwork.create(mockMvc, jdbc);
        fares(shown);
        String closing = trip(shown, LocalDateTime.now(ZAMBIA).plusMinutes(30).withSecond(0).withNano(0));
        marketplace.list(shown.company());
        marketplace.publish();

        String lusakaChoma = mockMvc.perform(get("/api/v1/public/trips").param("from", "Lusaka").param("to", "Choma")
                .param("date", day.toString())).andReturn().getResponse().getContentAsString();
        assertThat(lusakaChoma).doesNotContain(hiddenTrip);
        String today = mockMvc.perform(get("/api/v1/public/trips").param("from", "Lusaka").param("to", "Choma")
                .param("date", LocalDate.now(ZAMBIA).toString())).andReturn().getResponse().getContentAsString();
        assertThat(today).doesNotContain(closing);
        String shownTrip = trip(shown, day.atTime(9, 0));
        marketplace.publish();
        mockMvc.perform(get("/api/v1/public/trips").param("from", "Mazabuka").param("to", "Choma").param("date", day.toString()))
                .andExpect(jsonPath("$[?(@.tripId == '%s')]".formatted(shownTrip)).isEmpty());
    }

    @Test
    void searchesMustMakeSense() throws Exception {
        String today = LocalDate.now(ZAMBIA).toString();
        mockMvc.perform(get("/api/v1/public/trips").param("from", "Lusaka").param("to", "lusaka").param("date", today))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("search-rule"));
        mockMvc.perform(get("/api/v1/public/trips").param("from", "Lusaka").param("to", "Choma")
                        .param("date", LocalDate.now(ZAMBIA).minusDays(1).toString()))
                .andExpect(status().isUnprocessableContent());
    }

    // --- set-up ----------------------------------------------------------------------

    /** Lusaka(0) Mazabuka(1) Choma(2) Livingstone(3); no fare for Mazabuka→Choma. */
    private void fares(TestNetwork net) throws Exception {
        call(net.peter(), post("/api/v1/ticketing/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[
                  {"fromPosition":0,"toPosition":1,"adult":120},
                  {"fromPosition":0,"toPosition":2,"adult":200,"child":100},
                  {"fromPosition":0,"toPosition":3,"adult":250},
                  {"fromPosition":2,"toPosition":3,"adult":90}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
    }

    private String trip(TestNetwork net, LocalDateTime departure) throws Exception {
        return JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%s\",\"busTypeId\":\"%s\"}".formatted(net.route(), departure, net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private TestUsers.TestUser agent(TestNetwork net) throws Exception {
        TestUsers.TestUser agent = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, net.company());
        call(agent, post("/api/v1/ticketing/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity()))
                .andExpect(status().isCreated());
        return agent;
    }

    private void sell(TestUsers.TestUser agent, String trip, int from, int to, int seat, String name) throws Exception {
        call(agent, post("/api/v1/ticketing/sales"), """
                {"tripId":"%s","fromPosition":%d,"toPosition":%d,"seatNumber":%d,"passengerName":"%s",
                 "passengerPhone":"+260 977 000 001","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(trip, from, to, seat, name)).andExpect(status().isCreated());
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
