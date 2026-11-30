package com.transithub.operations;

import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.transithub.identity.Role;
import com.transithub.identity.TestUsers;
import com.transithub.onboarding.TestCompanies;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Release 2 demo network for tests: a new company with an Operations Manager (Peter),
 * the stops Lusaka Intercity → Mazabuka → Choma → Livingstone, that route, a 2+2 coach type
 * with 60 seats (15 rows), the bus ABC nnnn, and the Intercity ticket office.
 */
public record TestNetwork(UUID company, TestUsers.TestUser peter, UUID lusaka, UUID mazabuka, UUID choma,
                          UUID livingstone, UUID route, UUID coach, UUID bus, UUID intercity) {

    public static TestNetwork create(MockMvc mockMvc, JdbcClient jdbc) throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser peter = new TestUsers(jdbc).inCompany(Role.OPERATIONS_MANAGER, company);
        UUID lusaka = id(mockMvc, peter, "/api/v1/network/stops", "{\"name\":\"Lusaka Intercity\",\"town\":\"Lusaka\"}");
        UUID mazabuka = id(mockMvc, peter, "/api/v1/network/stops", "{\"name\":\"Mazabuka\",\"town\":\"Mazabuka\"}");
        UUID choma = id(mockMvc, peter, "/api/v1/network/stops", "{\"name\":\"Choma\",\"town\":\"Choma\"}");
        UUID livingstone = id(mockMvc, peter, "/api/v1/network/stops", "{\"name\":\"Livingstone\",\"town\":\"Livingstone\"}");
        UUID route = id(mockMvc, peter, "/api/v1/network/routes", """
                {"name":"Lusaka-Livingstone","stops":[
                  {"stopId":"%s","minutesFromStart":0},{"stopId":"%s","minutesFromStart":90},
                  {"stopId":"%s","minutesFromStart":240},{"stopId":"%s","minutesFromStart":420}]}
                """.formatted(lusaka, mazabuka, choma, livingstone));
        UUID coach = id(mockMvc, peter, "/api/v1/network/bus-types",
                "{\"name\":\"Coach 2+2\",\"seatRows\":15,\"seatColumns\":\"AB-CD\"}");
        UUID bus = id(mockMvc, peter, "/api/v1/network/buses",
                "{\"registrationNumber\":\"ABC %s\",\"busTypeId\":\"%s\"}".formatted(
                        UUID.randomUUID().toString().substring(0, 4), coach));
        UUID intercity = id(mockMvc, peter, "/api/v1/network/offices",
                "{\"name\":\"Intercity\",\"stopId\":\"%s\"}".formatted(lusaka));
        return new TestNetwork(company, peter, lusaka, mazabuka, choma, livingstone, route, coach, bus, intercity);
    }

    /** A bus type with only {@code rows} rows of 2+2. */
    public UUID smallBusType(MockMvc mockMvc, int rows) throws Exception {
        return id(mockMvc, peter, "/api/v1/network/bus-types",
                "{\"name\":\"Mini %s\",\"seatRows\":%d,\"seatColumns\":\"AB-CD\"}".formatted(UUID.randomUUID(), rows));
    }

    public UUID busOfType(MockMvc mockMvc, UUID busType) throws Exception {
        return id(mockMvc, peter, "/api/v1/network/buses", "{\"registrationNumber\":\"MIN %s\",\"busTypeId\":\"%s\"}"
                .formatted(UUID.randomUUID().toString().substring(0, 4), busType));
    }

    static UUID id(MockMvc mockMvc, TestUsers.TestUser as, String path, String body) throws Exception {
        String response = mockMvc.perform(post(path).with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(response, "$.id"));
    }
}
