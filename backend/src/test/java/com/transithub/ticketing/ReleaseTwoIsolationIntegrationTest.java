package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.transithub.identity.Role;
import com.transithub.identity.TestUsers;
import com.transithub.operations.TestNetwork;
import com.transithub.shared.tenancy.PlatformScopeExtension;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration, database layer (ADR-0003, AC-R2-STF-03): every Release 2 table is filtered
 * by PostgreSQL row-level security, even for SQL that "forgets" to filter by company.
 * Company B has data in every table; company A must see none of it and change none of it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class ReleaseTwoIsolationIntegrationTest {

    private static final List<String> TABLES = List.of("stop", "route", "route_stop", "bus_type", "bus", "ticket_office",
            "timetable", "trip", "fare", "refund_policy", "sales_shift", "ticket", "refund");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void companyAseesAndChangesNothingOfCompanyB() throws Exception {
        TestNetwork a = TestNetwork.create(mockMvc, jdbc);
        TestNetwork b = companyWithDataInEveryTable();

        for (String table : TABLES) {
            long inPlatform = count(TenantScope.platform(), table, b.company());
            long seenByA = count(TenantScope.company(a.company()), table, b.company());
            assertThat(inPlatform).as("company B has rows in %s", table).isPositive();
            assertThat(seenByA).as("company A sees company B's %s", table).isZero();
        }

        for (String table : TABLES) {
            if (table.equals("fare")) {
                // Fares are never updated at all (no UPDATE grant): prices change by new rows only.
                assertThatThrownBy(() -> update(a.company(), table, b.company())).isInstanceOf(DataAccessException.class);
            } else {
                assertThat(update(a.company(), table, b.company())).as("A changed B's %s", table).isZero();
            }
        }
    }

    @Test
    void companyAcannotWriteRowsIntoCompanyB() throws Exception {
        TestNetwork a = TestNetwork.create(mockMvc, jdbc);
        TestNetwork b = TestNetwork.create(mockMvc, jdbc);

        assertThatThrownBy(() -> TenantContext.runAs(TenantScope.company(a.company()), () ->
                jdbc.sql("""
                        INSERT INTO stop (id, company_id, name, town, created_at, updated_at)
                        VALUES (:id, :c, 'Planted', 'Nowhere', now(), now())
                        """).param("id", UUID.randomUUID()).param("c", b.company()).update()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> TenantContext.runAs(TenantScope.company(a.company()), () ->
                jdbc.sql("""
                        INSERT INTO fare (id, company_id, route_id, from_position, to_position, passenger_type, amount_ngwee,
                                          valid_from, created_at, created_by)
                        VALUES (:id, :c, :route, 0, 3, 'ADULT', 1, current_date, now(), 'intruder')
                        """).param("id", UUID.randomUUID()).param("c", b.company()).param("route", b.route()).update()))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void nothingCanBeDeleted() throws Exception {
        TestNetwork b = companyWithDataInEveryTable();
        for (String table : TABLES) {
            assertThatThrownBy(() -> TenantContext.runAs(TenantScope.company(b.company()), () ->
                    jdbc.sql("DELETE FROM " + table + " WHERE company_id = :c").param("c", b.company()).update()))
                    .as("DELETE on %s", table).isInstanceOf(DataAccessException.class);
        }
    }

    // --- helpers ----------------------------------------------------------------

    private long count(TenantScope scope, String table, UUID company) {
        return TenantContext.callAs(scope, () ->
                jdbc.sql("SELECT count(*) FROM " + table + " WHERE company_id = :c").param("c", company)
                        .query(Long.class).single());
    }

    private int update(UUID as, String table, UUID victim) {
        return TenantContext.callAs(TenantScope.company(as), () ->
                jdbc.sql("UPDATE " + table + " SET company_id = company_id WHERE company_id = :c").param("c", victim).update());
    }

    /** A company with rows in every Release 2 table: timetable, fare, policy, shift, ticket, refund. */
    private TestNetwork companyWithDataInEveryTable() throws Exception {
        TestNetwork b = TestNetwork.create(mockMvc, jdbc);
        LocalDate today = LocalDate.now(ZoneId.of("Africa/Lusaka"));
        call(b.peter(), "/api/v1/timetables", """
                {"routeId":"%s","departureTime":"23:59","days":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY"],
                 "busTypeId":"%s","validFrom":"%s"}""".formatted(b.route(), b.coach(), today));
        call(b.peter(), "/api/v1/ticketing/fares", """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250}]}
                """.formatted(b.route(), today));
        mockMvc.perform(put("/api/v1/ticketing/refund-policy").with(b.peter().token()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":-1,\"bands\":[{\"hoursBefore\":0,\"percent\":100}]}")).andExpect(status().isOk());
        String trip = call(b.peter(), "/api/v1/trips", "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}"
                .formatted(b.route(), today.plusDays(3), b.coach()));
        TestUsers.TestUser agent = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, b.company());
        call(agent, "/api/v1/ticketing/shifts", "{\"officeId\":\"%s\"}".formatted(b.intercity()));
        String tripId = JsonPath.read(trip, "$.id");
        String ticket = call(agent, "/api/v1/ticketing/sales", """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":1,"passengerName":"B Passenger",
                 "passengerPhone":"+260 977 000 100","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(tripId));
        mockMvc.perform(post("/api/v1/ticketing/tickets/" + JsonPath.read(ticket, "$.id") + "/cancellation")
                        .with(agent.token()).contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"reason\":\"test\"}"))
                .andExpect(status().isOk());
        return b;
    }

    private String call(TestUsers.TestUser as, String path, String body) throws Exception {
        return mockMvc.perform(post(path).with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }
}
