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
import com.transithub.identity.FakeIdentityProviderAdmin;
import com.transithub.identity.Role;
import com.transithub.identity.TestUsers;
import com.transithub.operations.TestNetwork;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** WS-1..3: each person's notifications inbox, profile and settings, and email alerts. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class PersonalWorkspaceIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    private static final String T = "/api/v1/ticketing";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private FakeIdentityProviderAdmin identityProvider;

    @Test
    void eachPersonReadsDeletesAndFiltersTheirOwnNotificationsWithoutTouchingTheAuditTrail() throws Exception {
        Office o = office();
        String ticket = sell(o, 1);

        // Grace sees Joseph's sale, unread; Joseph's own actions aren't in Joseph's list.
        String feed = feed(o.grace()).andExpect(jsonPath("$.unread").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                .andReturn().getResponse().getContentAsString();
        String sold = JsonPath.<java.util.List<String>>read(feed, "$.events[?(@.action == 'ticket.sold')].id").getFirst();
        assertThat(JsonPath.<java.util.List<Boolean>>read(feed, "$.events[?(@.action == 'ticket.sold')].read").getFirst()).isFalse();
        assertThat(JsonPath.<java.util.List<String>>read(feed, "$.events[?(@.action == 'ticket.sold')].category").getFirst())
                .isEqualTo("sales");

        // Mark one as read, then all; delete one from her list only.
        mockMvc.perform(post("/api/v1/activity/" + sold + "/read").with(o.grace().token())).andExpect(status().isNoContent());
        feed(o.grace()).andExpect(jsonPath("$.events[?(@.id == '%s')].read".formatted(sold)).value(true));
        mockMvc.perform(post("/api/v1/activity/read-all").with(o.grace().token())).andExpect(status().isNoContent());
        feed(o.grace()).andExpect(jsonPath("$.unread").value(0));
        mockMvc.perform(post("/api/v1/activity/" + sold + "/dismissal").with(o.grace().token())).andExpect(status().isNoContent());
        feed(o.grace()).andExpect(jsonPath("$.events[?(@.id == '%s')]".formatted(sold)).isEmpty());
        feed(o.admin()).andExpect(jsonPath("$.events[?(@.id == '%s')]".formatted(sold)).isNotEmpty());   // others still see it
        Long kept = jdbc.sql("SELECT count(*) FROM audit_event WHERE id = :id").param("id", UUID.fromString(sold)).query(Long.class).single();
        assertThat(kept).isEqualTo(1);                                                                     // the audit trail keeps it
        mockMvc.perform(post("/api/v1/activity/" + UUID.randomUUID() + "/read").with(o.grace().token())).andExpect(status().isNotFound());

        // Settings: the administrator hides sales notifications.
        mockMvc.perform(put("/api/v1/me/settings").with(o.admin().token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hiddenCategories\":[\"sales\"],\"emailAlerts\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hiddenCategories[0]").value("sales"));
        feed(o.admin()).andExpect(jsonPath("$.events[?(@.category == 'sales')]").isEmpty());
        mockMvc.perform(put("/api/v1/me/settings").with(o.admin().token()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hiddenCategories\":[\"weather\"],\"emailAlerts\":false}")).andExpect(status().isUnprocessableContent());
        assertThat(ticket).isNotBlank();
    }

    @Test
    void peopleChangeTheirOwnNameAndPhoneSeeTheirRolesAndCanSignOutEverywhere() throws Exception {
        Office o = office();
        mockMvc.perform(get("/api/v1/me/profile").with(o.joseph().token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0].role").value("TICKET_AGENT"))
                .andExpect(jsonPath("$.roles[0].companyName").isNotEmpty());
        mockMvc.perform(put("/api/v1/me/profile").with(o.joseph().token()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Joseph  Phiri\",\"phone\":\"0977 444 555\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Joseph Phiri"))
                .andExpect(jsonPath("$.phone").value("+260977444555"));
        mockMvc.perform(put("/api/v1/me/profile").with(o.joseph().token()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"Joseph\",\"phone\":\"call me\"}")).andExpect(status().isUnprocessableContent());

        mockMvc.perform(post("/api/v1/me/sign-out-everywhere").with(o.joseph().token())).andExpect(status().isNoContent());
        assertThat(identityProvider.signedOutEverywhere).contains(o.joseph().subject());
    }

    @Test
    void supervisorsWhoWantEmailAlertsHearOfARefundWaitingForThem() throws Exception {
        Office o = office();
        TestUsers.TestUser quiet = new TestUsers(jdbc).inCompany(Role.TICKET_SUPERVISOR, o.net().company());
        mockMvc.perform(put("/api/v1/me/settings").with(o.grace().token()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hiddenCategories\":[],\"emailAlerts\":true}")).andExpect(status().isOk());
        String ticket = sell(o, 2);
        call(o.joseph(), post(T + "/tickets/" + ticket + "/cancellation"), "{\"version\":0,\"reason\":\"Changed plans\"}")
                .andExpect(status().isOk());

        assertThat(alerts(o.grace())).isEqualTo(1);
        assertThat(alerts(quiet)).isZero();
    }

    // --- set-up ----------------------------------------------------------------------------

    record Office(TestNetwork net, String trip, TestUsers.TestUser joseph, TestUsers.TestUser grace, TestUsers.TestUser admin) {
    }

    private Office office() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        call(net.peter(), put(T + "/refund-policy"), "{\"version\":-1,\"bands\":[{\"hoursBefore\":0,\"percent\":100}]}")
                .andExpect(status().isOk());
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(2), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser joseph = users.inCompany(Role.TICKET_AGENT, net.company());
        call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        return new Office(net, trip, joseph, users.inCompany(Role.TICKET_SUPERVISOR, net.company()),
                users.inCompany(Role.COMPANY_ADMINISTRATOR, net.company()));
    }

    private String sell(Office o, int seat) throws Exception {
        return JsonPath.read(call(o.joseph(), post(T + "/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":%d,"passengerName":"Passenger %d",
                 "passengerPhone":"+260 977 000 0%02d","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(o.trip(), seat, seat, seat)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private ResultActions feed(TestUsers.TestUser as) throws Exception {
        return mockMvc.perform(get("/api/v1/activity").with(as.token())).andExpect(status().isOk());
    }

    private long alerts(TestUsers.TestUser user) {
        return jdbc.sql("SELECT count(*) FROM notification_outbox WHERE recipient_user_id = :u AND template = 'alert.refund-to-approve'")
                .param("u", user.id().toString()).query(Long.class).single();
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
