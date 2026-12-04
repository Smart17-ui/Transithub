package com.transithub.operations;

import java.time.LocalDate;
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
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 4 step 1 (R4-1..R4-4): the driver list, a driver on each trip, clashes and papers. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class DriverIntegrationTest {

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Africa/Lusaka"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aManagerKeepsTheDriverListAndOthersCannotSeeIt() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        String mwila = id(call(net, post("/api/v1/drivers"), driver("D-200", "Mwila Banda", "2099-12-31", TODAY.plusDays(10).toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.papersWarning").value(containsString("PSV permit expires on"))));

        // The same employee number twice is refused in plain words.
        call(net, post("/api/v1/drivers"), driver("d-200", "Someone Else", "2099-12-31", "2099-12-31"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("You already have a driver with this employee number."));

        // New papers: the warning goes.
        call(net, put("/api/v1/drivers/" + mwila), update(0, "2099-12-31", "2099-12-31", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.papersWarning").doesNotExist());
        mockMvc.perform(get("/api/v1/drivers").with(net.peter().token()))
                .andExpect(jsonPath("$[*].fullName", hasItem("Mwila Banda")));

        // A ticket agent doesn't manage drivers; another company doesn't see them.
        TestUsers.TestUser agent = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, net.company());
        mockMvc.perform(get("/api/v1/drivers").with(agent.token())).andExpect(status().isForbidden());
        TestNetwork other = TestNetwork.create(mockMvc, jdbc);
        mockMvc.perform(get("/api/v1/drivers").with(other.peter().token()))
                .andExpect(jsonPath("$[?(@.fullName == 'Mwila Banda')]").isEmpty());
    }

    @Test
    void aTripLeavesOnlyWithABusAndADriverWhosePapersCoverIt() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        String trip = trip(net, TODAY.plusDays(3) + "T06:00");
        tripOf(net).andExpect(jsonPath(of(trip, "notReady[*]"), hasItem("needs a bus and a driver")));

        // A driver whose PSV permit runs out before the trip arrives can't take it.
        String lapsing = id(call(net, post("/api/v1/drivers"), driver("D-300", "Joseph Tembo", "2099-12-31", TODAY.plusDays(2).toString())));
        call(net, post("/api/v1/trips/" + trip + "/driver"), assignment(0, lapsing))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value(containsString("PSV permit expires on")));

        call(net, post("/api/v1/trips/" + trip + "/bus"), "{\"version\":0,\"busId\":\"%s\"}".formatted(net.bus())).andExpect(status().isOk());
        tripOf(net).andExpect(jsonPath(of(trip, "notReady[*]"), hasItem("needs a driver")));
        net.driveWith(mockMvc, trip, 1);
        tripOf(net)
                .andExpect(jsonPath(of(trip, "driverName"), hasItem("Daniel Phiri")))
                .andExpect(jsonPath(of(trip, "notReady[*]")).isEmpty());
    }

    @Test
    void aDriverCannotBeOnTwoTripsAtOnceNorLeaveWhileOnTripsToCome() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        String early = trip(net, TODAY.plusDays(4) + "T06:00");
        String overlapping = trip(net, TODAY.plusDays(4) + "T09:00");   // the 06:00 is still on the road (7 hours)
        net.driveWith(mockMvc, early, 0);
        call(net, post("/api/v1/trips/" + overlapping + "/driver"), assignment(0, net.driver().toString()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value(containsString("Daniel Phiri is driving")));

        // Still on a trip to come: can't be taken off the list.
        call(net, put("/api/v1/drivers/" + net.driver()), update(0, "2099-12-31", "2099-12-31", false))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value(containsString("Put another driver on it first")));

        // Another company's driver is unknown here.
        TestNetwork other = TestNetwork.create(mockMvc, jdbc);
        call(net, post("/api/v1/trips/" + overlapping + "/driver"), assignment(0, other.driver().toString()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value("Unknown driver."));
    }

    @Test
    void aConductorJoinsTheDriverAsTheTripsCrew() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser moses = users.inCompany(Role.CONDUCTOR, net.company());
        TestUsers.TestUser agent = users.inCompany(Role.TICKET_AGENT, net.company());
        String early = trip(net, TODAY.plusDays(5) + "T06:00");
        String overlapping = trip(net, TODAY.plusDays(5) + "T10:00");

        // The company's conductors are listed for the manager; a ticket agent isn't one of them.
        mockMvc.perform(get("/api/v1/conductors").with(net.peter().token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(moses.id().toString())))
                .andExpect(jsonPath("$[?(@.id == '%s')]".formatted(agent.id())).isEmpty());
        call(net, post("/api/v1/trips/" + early + "/conductor"), assignment(0, agent.id().toString()).replace("driverId", "conductorId"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value(containsString("not one of your conductors")));

        // Driver and conductor: the crew, with the driver's phone.
        net.driveWith(mockMvc, early, 0);
        call(net, post("/api/v1/trips/" + early + "/conductor"), "{\"version\":1,\"conductorId\":\"%s\"}".formatted(moses.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conductorId").value(moses.id().toString()))
                .andExpect(jsonPath("$.driverPhone").value("0977 123456"));
        tripOf(net).andExpect(jsonPath(of(early, "conductorName")).isNotEmpty());

        // Not on two trips on the road at once; a conductor isn't needed for the trip to leave.
        call(net, post("/api/v1/trips/" + overlapping + "/conductor"), "{\"version\":0,\"conductorId\":\"%s\"}".formatted(moses.id()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value(containsString("is working")));
        mockMvc.perform(get("/api/v1/conductors").with(net.peter().token()))
                .andExpect(jsonPath("$[?(@.id == '%s')].upcomingTrips".formatted(moses.id()), hasItem(1)));
    }

    /** The trips list, to check one trip with {@link #of}. */
    private ResultActions tripOf(TestNetwork net) throws Exception {
        return mockMvc.perform(get("/api/v1/trips").with(net.peter().token())
                .param("from", TODAY.toString()).param("to", TODAY.plusDays(10).toString())).andExpect(status().isOk());
    }

    /** A field of one trip in the list, e.g. of(trip, "notReady[*]"). */
    private static String of(String trip, String field) {
        return "$[?(@.id == '%s')].%s".formatted(trip, field);
    }

    private String trip(TestNetwork net, String departure) throws Exception {
        return id(call(net, post("/api/v1/trips"), "{\"routeId\":\"%s\",\"departure\":\"%s\",\"busTypeId\":\"%s\"}"
                .formatted(net.route(), departure, net.coach())).andExpect(status().isCreated()));
    }

    private static String driver(String number, String name, String licence, String psv) {
        return """
                {"employeeNumber":"%s","fullName":"%s","phone":"0977 555000","licenceNumber":"L-%s","licenceClass":"C1",
                 "licenceExpiresOn":"%s","psvExpiresOn":"%s"}""".formatted(number, name, number, licence, psv);
    }

    private static String update(long version, String licence, String psv, boolean active) {
        return """
                {"version":%d,"fullName":"Mwila Banda","phone":"0977 555000","licenceNumber":"L-D-200","licenceClass":"C1",
                 "licenceExpiresOn":"%s","psvExpiresOn":"%s","active":%s}""".formatted(version, licence, psv, active);
    }

    private static String assignment(long version, String driverId) {
        return "{\"version\":%d,\"driverId\":\"%s\"}".formatted(version, driverId);
    }

    private ResultActions call(TestNetwork net, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(net.peter().token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String id(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
    }
}
