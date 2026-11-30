package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 2 §5.3 and §5.5: fares, shifts, the seat map, counter sales and segment selling. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class SalesIntegrationTest {

    private static final String T = "/api/v1/ticketing";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void josephSellsSeatsForStretchesOfTheJourney() throws Exception {
        Office office = office();

        // Demo step 5: Mary, seat 3, Lusaka -> Livingstone, K250 by MTN MoMo.
        String mary = sell(office, 3, 0, 3, "Mary Banda", "ADULT", "MTN_MOMO", "\"mp241128.1043.c12345\"")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reference").value(matchesPattern("TKT-\\d{4}-\\d{6}")))
                .andExpect(jsonPath("$.price").value(250.00))
                .andExpect(jsonPath("$.fromStop").value("Lusaka Intercity"))
                .andExpect(jsonPath("$.toStop").value("Livingstone"))
                .andExpect(jsonPath("$.paymentReference").value("MP241128.1043.C12345"))
                .andExpect(jsonPath("$.officeName").value("Intercity"))
                .andReturn().getResponse().getContentAsString();
        String maryId = JsonPath.read(mary, "$.id");
        Long sms = jdbc.sql("SELECT count(*) FROM notification_outbox WHERE recipient_user_id = :r AND template = 'ticket.issued'")
                .param("r", "ticket:" + maryId).query(Long.class).single();
        assertThat(sms).isEqualTo(1);

        // Demo step 6: seat 7 is sold twice, for stretches that don't overlap.
        sell(office, 7, 0, 1, "John Phiri", "ADULT", "CASH", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.price").value(120.00));
        sell(office, 7, 1, 3, "Ruth Zulu", "ADULT", "CASH", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.price").value(150.00));
        // ... but seat 3 can't be sold Lusaka -> Choma: Mary has it.
        sell(office, 3, 0, 2, "Late Comer", "ADULT", "CASH", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("seat-taken"));

        mockMvc.perform(get(T + "/trips/" + office.trip() + "/seats").with(office.joseph().token())
                        .param("from", "1").param("to", "2"))
                .andExpect(jsonPath("$.taken", containsInAnyOrder(3, 7)))
                .andExpect(jsonPath("$.seatCount").value(60));
        mockMvc.perform(get(T + "/trips/" + office.trip() + "/seats").with(office.joseph().token())
                        .param("from", "0").param("to", "1"))
                .andExpect(jsonPath("$.taken", containsInAnyOrder(3, 7)))
                .andExpect(jsonPath("$.adultFare").value(120.00));

        // A child travelling with an adult needs only a name, and pays the child fare.
        sell(office, 4, 0, 3, "Chipo Banda", "CHILD", "CASH", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.price").value(125.00));

        mockMvc.perform(get(T + "/shifts/current").with(office.joseph().token()))
                .andExpect(jsonPath("$.ticketsSold").value(4))
                .andExpect(jsonPath("$.cashIn").value(395.00))
                .andExpect(jsonPath("$.mobileMoney").value(250.00));
    }

    @Test
    void theCounterRulesAreChecked() throws Exception {
        Office office = office();
        // No phone for an adult.
        sale(office, 10, 0, 3, "No Phone", null, "ADULT", "CASH", null).andExpect(status().isUnprocessableContent());
        // Mobile money needs the transaction ID, and each ID is used once.
        sell(office, 11, 0, 3, "Ann", "ADULT", "AIRTEL_MONEY", null).andExpect(status().isUnprocessableContent());
        sell(office, 11, 0, 3, "Ann", "ADULT", "AIRTEL_MONEY", "\"PP1234\"").andExpect(status().isCreated());
        sell(office, 12, 0, 3, "Ben", "ADULT", "AIRTEL_MONEY", "\"pp1234\"")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("payment-reference-used"));
        // No fare set for Mazabuka -> Choma.
        sell(office, 13, 1, 2, "Cleo", "ADULT", "CASH", null)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("No adult fare")));
        // Seat 61 doesn't exist on a 60-seat coach.
        sell(office, 61, 0, 3, "Dan", "ADULT", "CASH", null).andExpect(status().isUnprocessableContent());
    }

    @Test
    void noShiftNoSale() throws Exception {
        Office office = office();
        TestUsers.TestUser other = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, office.net().company());
        mockMvc.perform(post(T + "/sales").with(other.token()).contentType(MediaType.APPLICATION_JSON)
                        .content(body(office.trip(), 20, 0, 3, "Eve", "+260 977 000 001", "ADULT", "CASH", null)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value("Open your shift before selling."));
    }

    @Test
    void twoAgentsSellingTheSameSeatAtOnceNeverBothSucceed() throws Exception {
        Office office = office();
        TestUsers.TestUser grace = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, office.net().company());
        mockMvc.perform(post(T + "/shifts").with(grace.token()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"officeId\":\"%s\"}".formatted(office.net().intercity()))).andExpect(status().isCreated());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Integer>> both = new ArrayList<>();
            for (TestUsers.TestUser agent : List.of(office.joseph(), grace)) {
                both.add(() -> mockMvc.perform(post(T + "/sales").with(agent.token()).contentType(MediaType.APPLICATION_JSON)
                                .content(body(office.trip(), 30, 0, 3, "Same Seat", "+260 977 000 002", "ADULT", "CASH", null)))
                        .andReturn().getResponse().getStatus());
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(both)) {
                statuses.add(f.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void aSmallerBusCantReplaceOneWithSoldSeatsAndCancellingATripTellsPassengers() throws Exception {
        Office office = office();
        String sold = sell(office, 50, 0, 3, "Seat Fifty", "ADULT", "CASH", null).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        UUID mini = office.net().smallBusType(mockMvc, 10);   // 40 seats
        UUID miniBus = office.net().busOfType(mockMvc, mini);
        mockMvc.perform(post("/api/v1/trips/" + office.trip() + "/bus").with(office.net().peter().token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"busId\":\"%s\"}".formatted(miniBus)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Seat 50 is already sold")));

        mockMvc.perform(post("/api/v1/trips/" + office.trip() + "/cancellation").with(office.net().peter().token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"reason\":\"Bus broke down\"}"))
                .andExpect(status().isOk());
        Long told = jdbc.sql("SELECT count(*) FROM notification_outbox WHERE recipient_user_id = :r AND template = 'ticket.trip-cancelled'")
                .param("r", "ticket:" + JsonPath.read(sold, "$.id")).query(Long.class).single();
        assertThat(told).isEqualTo(1);
        sell(office, 51, 0, 3, "Too Late", "ADULT", "CASH", null).andExpect(status().isUnprocessableContent());
    }

    @Test
    void anotherCompanyCannotSeeOrSellOnThisTrip() throws Exception {
        Office office = office();
        String sold = sell(office, 1, 0, 3, "Private Person", "ADULT", "CASH", null)
                .andReturn().getResponse().getContentAsString();
        Office rival = office();

        mockMvc.perform(get(T + "/tickets/" + JsonPath.read(sold, "$.id")).with(rival.joseph().token()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(T + "/sales").with(rival.joseph().token()).contentType(MediaType.APPLICATION_JSON)
                        .content(body(office.trip(), 2, 0, 3, "Intruder", "+260 977 000 003", "ADULT", "CASH", null)))
                .andExpect(status().isUnprocessableContent());
    }

    // --- fixture ----------------------------------------------------------------

    /** A network, fares (adult 250/120/150, child 125 for the full trip), a refund policy, a trip tomorrow 06:00, Joseph's open shift. */
    record Office(TestNetwork net, UUID trip, TestUsers.TestUser joseph) {
    }

    private Office office() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        LocalDate today = LocalDate.now(ZoneId.of("Africa/Lusaka"));
        mockMvc.perform(post(T + "/fares").with(net.peter().token()).contentType(MediaType.APPLICATION_JSON).content("""
                {"routeId":"%s","validFrom":"%s","prices":[
                  {"fromPosition":0,"toPosition":3,"adult":250,"child":125},
                  {"fromPosition":0,"toPosition":1,"adult":120},
                  {"fromPosition":1,"toPosition":3,"adult":150},
                  {"fromPosition":0,"toPosition":2,"adult":200}]}
                """.formatted(net.route(), today))).andExpect(status().isCreated());
        String trip = mockMvc.perform(post("/api/v1/trips").with(net.peter().token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}"
                                .formatted(net.route(), today.plusDays(1), net.coach())))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        TestUsers.TestUser joseph = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, net.company());
        mockMvc.perform(post(T + "/shifts").with(joseph.token()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"officeId\":\"%s\"}".formatted(net.intercity()))).andExpect(status().isCreated());
        return new Office(net, UUID.fromString(JsonPath.read(trip, "$.id")), joseph);
    }

    private ResultActions sell(Office o, int seat, int from, int to, String name, String type, String method,
                               String reference) throws Exception {
        return sale(o, seat, from, to, name, "+260 977 123 456", type, method, reference);
    }

    private ResultActions sale(Office o, int seat, int from, int to, String name, String phone, String type, String method,
                               String reference) throws Exception {
        return mockMvc.perform(post(T + "/sales").with(o.joseph().token()).contentType(MediaType.APPLICATION_JSON)
                .content(body(o.trip(), seat, from, to, name, phone, type, method, reference)));
    }

    private static String body(UUID trip, int seat, int from, int to, String name, String phone, String type, String method,
                               String reference) {
        return """
                {"tripId":"%s","fromPosition":%d,"toPosition":%d,"seatNumber":%d,"passengerName":"%s",
                 "passengerPhone":%s,"passengerType":"%s","paymentMethod":"%s","paymentReference":%s}
                """.formatted(trip, from, to, seat, name, phone == null ? "null" : "\"" + phone + "\"", type, method,
                reference == null ? "null" : reference);
    }
}
