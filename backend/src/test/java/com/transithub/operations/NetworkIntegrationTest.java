package com.transithub.operations;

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
import com.transithub.onboarding.TestCompanies;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 2 §5.2: stops, routes, bus types, buses and ticket offices (AC-R2-NET-01..03). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class NetworkIntegrationTest {

    private static final String BASE = "/api/v1/network";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void peterSetsUpTheLusakaLivingstoneRoute() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser peter = new TestUsers(jdbc).inCompany(Role.OPERATIONS_MANAGER, company);

        String lusaka = stop(peter, "Lusaka Intercity", "Lusaka");
        String mazabuka = stop(peter, "Mazabuka", "Mazabuka");
        String choma = stop(peter, "Choma", "Choma");
        String livingstone = stop(peter, "Livingstone", "Livingstone");

        call(peter, post(BASE + "/routes"), """
                {"name":"Lusaka–Livingstone","stops":[
                  {"stopId":"%s","minutesFromStart":0},{"stopId":"%s","minutesFromStart":90},
                  {"stopId":"%s","minutesFromStart":240},{"stopId":"%s","minutesFromStart":420}]}
                """.formatted(lusaka, mazabuka, choma, livingstone))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stops", hasSize(4)))
                .andExpect(jsonPath("$.stops[3].stopName").value("Livingstone"));

        String type = id(call(peter, post(BASE + "/bus-types"), """
                {"name":"Coach 2+2","seatRows":15,"seatColumns":"ab-cd"}
                """).andExpect(status().isCreated()).andExpect(jsonPath("$.seatCount").value(60)));

        call(peter, post(BASE + "/buses"), "{\"registrationNumber\":\"abc 1234\",\"busTypeId\":\"%s\"}".formatted(type))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.registrationNumber").value("ABC 1234"))
                .andExpect(jsonPath("$.seatCount").value(60));
        call(peter, post(BASE + "/buses"), "{\"registrationNumber\":\"ABC  1234\",\"busTypeId\":\"%s\"}".formatted(type))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-exists"));

        call(peter, post(BASE + "/offices"), "{\"name\":\"Intercity\",\"stopId\":\"%s\"}".formatted(lusaka))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stopName").value("Lusaka Intercity"));

        // A stop on an active route can't be retired.
        mockMvc.perform(get(BASE + "/stops").with(peter.token())).andExpect(jsonPath("$", hasSize(4)));
        call(peter, put(BASE + "/stops/" + choma), "{\"version\":0,\"name\":\"Choma\",\"town\":\"Choma\",\"active\":false}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("network-rule"));
    }

    @Test
    void routeRulesAreChecked() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser peter = new TestUsers(jdbc).inCompany(Role.OPERATIONS_MANAGER, company);
        String a = stop(peter, "Chipata", "Chipata");
        String b = stop(peter, "Katete", "Katete");

        route(peter, "One stop", "{\"stopId\":\"%s\",\"minutesFromStart\":0}".formatted(a))
                .andExpect(status().isUnprocessableContent());
        route(peter, "Backwards", "{\"stopId\":\"%s\",\"minutesFromStart\":0},{\"stopId\":\"%s\",\"minutesFromStart\":0}"
                .formatted(a, b)).andExpect(status().isUnprocessableContent());
        route(peter, "Late start", "{\"stopId\":\"%s\",\"minutesFromStart\":10},{\"stopId\":\"%s\",\"minutesFromStart\":60}"
                .formatted(a, b)).andExpect(status().isUnprocessableContent());
        route(peter, "Twice", "{\"stopId\":\"%s\",\"minutesFromStart\":0},{\"stopId\":\"%s\",\"minutesFromStart\":60}"
                .formatted(a, a)).andExpect(status().isUnprocessableContent());
    }

    @Test
    void aTicketAgentCanLookButNotChange() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser joseph = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, company);

        mockMvc.perform(get(BASE + "/stops").with(joseph.token())).andExpect(status().isOk());
        call(joseph, post(BASE + "/stops"), "{\"name\":\"Kafue\",\"town\":\"Kafue\"}").andExpect(status().isForbidden());
    }

    @Test
    void oneCompanyNeverSeesOrUsesAnothersNetwork() throws Exception {
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser kafue = users.inCompany(Role.OPERATIONS_MANAGER, TestCompanies.create(jdbc));
        TestUsers.TestUser rival = users.inCompany(Role.OPERATIONS_MANAGER, TestCompanies.create(jdbc));
        String kafueStop = stop(kafue, "Kafue Town", "Kafue");

        mockMvc.perform(get(BASE + "/stops").with(rival.token())).andExpect(jsonPath("$", hasSize(0)));
        call(rival, post(BASE + "/offices"), "{\"name\":\"Borrowed\",\"stopId\":\"%s\"}".formatted(kafueStop))
                .andExpect(status().isUnprocessableContent());
        call(rival, put(BASE + "/stops/" + kafueStop), "{\"version\":0,\"name\":\"Taken\",\"town\":\"Kafue\",\"active\":true}")
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void platformStaffDoNotManageACompanysNetwork() throws Exception {
        TestUsers.TestUser admin = new TestUsers(jdbc).platform(Role.PLATFORM_ADMINISTRATOR);
        mockMvc.perform(get(BASE + "/stops").with(admin.token())).andExpect(status().isForbidden());
    }

    private String stop(TestUsers.TestUser as, String name, String town) throws Exception {
        return id(call(as, post(BASE + "/stops"), "{\"name\":\"%s\",\"town\":\"%s\"}".formatted(name, town))
                .andExpect(status().isCreated()));
    }

    private ResultActions route(TestUsers.TestUser as, String name, String stops) throws Exception {
        return call(as, post(BASE + "/routes"), "{\"name\":\"%s\",\"stops\":[%s]}".formatted(name, stops));
    }

    private ResultActions call(TestUsers.TestUser as,
                               org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                               String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String id(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
    }
}
