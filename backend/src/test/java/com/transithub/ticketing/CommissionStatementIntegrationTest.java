package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.YearMonth;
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
import com.transithub.marketplace.internal.TestMarketplace;
import com.transithub.operations.TestNetwork;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 3 §5.5: commission per online ticket, reversed when its refund is paid; reports by channel (AC-R3-COM-01/02, AC-R3-RPT-01). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class CommissionStatementIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TestMarketplace marketplace;

    @Test
    void theMonthlyStatementShowsCommissionLessReversalsTheSameForTheCompanyAndTransitHub() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post("/api/v1/ticketing/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250,"child":120}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        call(net.peter(), put("/api/v1/ticketing/refund-policy"), "{\"version\":-1,\"bands\":[{\"hoursBefore\":0,\"percent\":100}]}")
                .andExpect(status().isOk());
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(2), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        marketplace.list(net.company());
        marketplace.publish();
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser agent = users.inCompany(Role.TICKET_AGENT, net.company());
        TestUsers.TestUser grace = users.inCompany(Role.TICKET_SUPERVISOR, net.company());
        TestUsers.TestUser admin = users.inCompany(Role.COMPANY_ADMINISTRATOR, net.company());
        TestUsers.TestUser platform = users.platform(Role.PLATFORM_ADMINISTRATOR);
        call(agent, post("/api/v1/ticketing/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());

        // Online: an adult (K250) and a child (K120) at 5%: K12.50 + K6.00 commission.
        String held = mockMvc.perform(post("/api/v1/public/bookings").contentType(MediaType.APPLICATION_JSON).content("""
                        {"tripId":"%s","fromPosition":0,"toPosition":3,"phone":"0966 800 900","passengers":[
                          {"seatNumber":1,"name":"Mary","type":"ADULT"},{"seatNumber":2,"name":"Joe","type":"CHILD"}]}
                        """.formatted(trip)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String booking = JsonPath.read(held, "$.booking.id");
        String token = JsonPath.read(held, "$.accessToken");
        mockMvc.perform(post("/api/v1/public/bookings/" + booking + "/payment").header("X-Booking-Token", token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"network\":\"MTN_MOMO\"}")).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/public/bookings/" + booking + "/check").header("X-Booking-Token", token))
                .andExpect(jsonPath("$.status").value("PAID"));
        // At the counter: no commission.
        call(agent, post("/api/v1/ticketing/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":10,"passengerName":"Counter",
                 "passengerPhone":"+260 977 000 001","passengerType":"ADULT","paymentMethod":"CASH"}""".formatted(trip))
                .andExpect(status().isCreated());

        // Mary's ticket is cancelled and refunded in full: its K12.50 commission is reversed once paid.
        UUID mary = jdbc.sql("SELECT id FROM ticket WHERE booking_id = :b AND seat_number = 1").param("b", UUID.fromString(booking))
                .query(UUID.class).single();
        String refund = JsonPath.read(call(agent, post("/api/v1/ticketing/tickets/" + mary + "/cancellation"),
                "{\"version\":0,\"reason\":\"Can't travel\"}").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.refund.id");
        call(grace, post("/api/v1/ticketing/refunds/" + refund + "/decision"), "{\"version\":0,\"approve\":true}").andExpect(status().isOk());
        String month = YearMonth.now(ZAMBIA).toString();
        mockMvc.perform(get("/api/v1/ticketing/commission-statement").with(grace.token()).param("month", month))
                .andExpect(jsonPath("$.totals.reversed").value(0.0));                       // not yet: refund not paid
        call(agent, post("/api/v1/ticketing/refunds/" + refund + "/payment"),
                "{\"version\":1,\"method\":\"MTN_MOMO\",\"reference\":\"MP998877\"}").andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/ticketing/commission-statement").with(grace.token()).param("month", month))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.onlineTickets").value(2))
                .andExpect(jsonPath("$.totals.onlineTakings").value(370.0))
                .andExpect(jsonPath("$.totals.commission").value(18.5))
                .andExpect(jsonPath("$.totals.refunds").value(1))
                .andExpect(jsonPath("$.totals.reversed").value(12.5))
                .andExpect(jsonPath("$.totals.netDue").value(6.0))
                .andExpect(jsonPath("$.lines.length()").value(3));
        // TransitHub sees the same figures.
        mockMvc.perform(get("/api/v1/commission-statements").with(platform.token()).param("month", month))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.companyId == '%s')].totals.netDue".formatted(net.company())).value(6.0));
        mockMvc.perform(get("/api/v1/commission-statements/" + net.company()).with(platform.token()).param("month", month))
                .andExpect(jsonPath("$.totals.netDue").value(6.0));

        // Reports split counter and online (AC-R3-RPT-01).
        String today = LocalDate.now(ZAMBIA).toString();
        mockMvc.perform(get("/api/v1/ticketing/reports").with(grace.token()).param("from", today).param("to", today))
                .andExpect(jsonPath("$.byChannel[?(@.channel == 'COUNTER')].tickets").value(1))
                .andExpect(jsonPath("$.byChannel[?(@.channel == 'ONLINE')].tickets").value(2))
                .andExpect(jsonPath("$.byChannel[?(@.channel == 'ONLINE')].commission").value(18.5));

        // Who may see what.
        mockMvc.perform(get("/api/v1/ticketing/commission-statement").with(agent.token()).param("month", month))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/commission-statements").with(admin.token()).param("month", month))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/ticketing/commission-statement").with(grace.token()).param("month", "November"))
                .andExpect(status().isUnprocessableContent());
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
