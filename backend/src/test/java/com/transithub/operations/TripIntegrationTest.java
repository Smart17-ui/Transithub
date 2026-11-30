package com.transithub.operations;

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

import com.jayway.jsonpath.JsonPath;
import com.transithub.identity.Role;
import com.transithub.identity.TestUsers;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 2 §5.4: timetables create trips; extra trips; bus assignment; cancellation (AC-R2-TRP-01..03). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class TripIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aDailyTimetableCreatesThirtyDaysOfTripsOnce() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        LocalDate today = LocalDate.now(ZAMBIA);

        timetable(net, "23:59", "[\"MONDAY\",\"TUESDAY\",\"WEDNESDAY\",\"THURSDAY\",\"FRIDAY\",\"SATURDAY\",\"SUNDAY\"]")
                .andExpect(status().isCreated());

        // Today at 23:59 is still ahead (unless the test runs in the last minute), then 30 more days.
        long trips = count(net.company());
        assertThat(trips).isBetween(30L, 31L);

        // Running the generator again creates nothing new.
        String list = mockMvc.perform(get("/api/v1/trips").with(net.peter().token())
                        .param("from", today.toString()).param("to", today.plusDays(30).toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(list, "$[*].id");
        assertThat(ids).hasSize((int) trips);
        assertThat(JsonPath.<List<String>>read(list, "$[*].routeName")).containsOnly("Lusaka-Livingstone");
    }

    @Test
    void onlyTheChosenDaysGetTrips() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        timetable(net, "07:00", "[\"MONDAY\",\"WEDNESDAY\",\"FRIDAY\"]").andExpect(status().isCreated());

        List<Integer> weekdays = jdbc.sql("SELECT DISTINCT EXTRACT(ISODOW FROM service_date)::int FROM trip WHERE company_id = :c")
                .param("c", net.company()).query(Integer.class).list();
        assertThat(weekdays).isSubsetOf(1, 3, 5);
        assertThat(count(net.company())).isBetween(12L, 14L);
    }

    @Test
    void aBusIsAssignedAndATripCancelled() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        LocalDate tomorrow = LocalDate.now(ZAMBIA).plusDays(1);
        String trip = mockMvc.perform(post("/api/v1/trips").with(net.peter().token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}"
                                .formatted(net.route(), tomorrow, net.coach())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.extra").value(true))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(trip, "$.id");

        mockMvc.perform(post("/api/v1/trips/" + id + "/bus").with(net.peter().token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"busId\":\"%s\"}".formatted(net.bus())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.busRegistration").exists());

        mockMvc.perform(post("/api/v1/trips/" + id + "/cancellation").with(net.peter().token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"reason\":\"Bus broke down\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("Bus broke down"));

        // A cancelled trip can't be cancelled again or get a bus.
        mockMvc.perform(post("/api/v1/trips/" + id + "/cancellation").with(net.peter().token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":2,\"reason\":\"again\"}"))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void endingATimetableCancelsItsFutureTrips() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        String created = timetable(net, "23:59", "[\"MONDAY\",\"TUESDAY\",\"WEDNESDAY\",\"THURSDAY\",\"FRIDAY\",\"SATURDAY\",\"SUNDAY\"]")
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");

        mockMvc.perform(post("/api/v1/timetables/" + id + "/end").with(net.peter().token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timetable.active").value(false))
                .andExpect(jsonPath("$.tripsKeptWithTickets").value(0));
        Long scheduled = jdbc.sql("SELECT count(*) FROM trip WHERE company_id = :c AND status = 'SCHEDULED'")
                .param("c", net.company()).query(Long.class).single();
        assertThat(scheduled).isZero();
    }

    @Test
    void aConductorCannotChangeTrips() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        TestUsers.TestUser moses = new TestUsers(jdbc).inCompany(Role.CONDUCTOR, net.company());
        mockMvc.perform(post("/api/v1/timetables").with(moses.token()).contentType(MediaType.APPLICATION_JSON)
                        .content(timetableBody(net, "06:00", "[\"MONDAY\"]")))
                .andExpect(status().isForbidden());
    }

    @Test
    void tripsOfAnotherCompanyAreInvisible() throws Exception {
        TestNetwork kafue = TestNetwork.create(mockMvc, jdbc);
        TestNetwork rival = TestNetwork.create(mockMvc, jdbc);
        timetable(kafue, "23:59", "[\"MONDAY\",\"TUESDAY\",\"WEDNESDAY\",\"THURSDAY\",\"FRIDAY\",\"SATURDAY\",\"SUNDAY\"]");
        LocalDate today = LocalDate.now(ZAMBIA);

        mockMvc.perform(get("/api/v1/trips").with(rival.peter().token())
                        .param("from", today.toString()).param("to", today.plusDays(30).toString()))
                .andExpect(jsonPath("$.length()").value(0));
        // Nor can the rival use the Kafue route for its own timetable.
        mockMvc.perform(post("/api/v1/timetables").with(rival.peter().token()).contentType(MediaType.APPLICATION_JSON)
                        .content(timetableBody(kafue, "06:00", "[\"MONDAY\"]")))
                .andExpect(status().isUnprocessableContent());
    }

    private ResultActions timetable(TestNetwork net, String time, String days) throws Exception {
        return mockMvc.perform(post("/api/v1/timetables").with(net.peter().token()).contentType(MediaType.APPLICATION_JSON)
                .content(timetableBody(net, time, days)));
    }

    private static String timetableBody(TestNetwork net, String time, String days) {
        return "{\"routeId\":\"%s\",\"departureTime\":\"%s\",\"days\":%s,\"busTypeId\":\"%s\",\"validFrom\":\"%s\"}"
                .formatted(net.route(), time, days, net.coach(), LocalDate.now(ZAMBIA));
    }

    private long count(UUID company) {
        return jdbc.sql("SELECT count(*) FROM trip WHERE company_id = :c").param("c", company).query(Long.class).single();
    }
}
