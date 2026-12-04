package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Integration: the less common paths at the ticket office (Release 2 §5.5-5.8, R-44). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class TicketOfficeEdgeCasesIntegrationTest {

    private static final String T = "/api/v1/ticketing";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    @Test
    void aRetriedSaleAfterANetworkDropSellsOnlyOnce() throws Exception {
        Office o = office();
        String key = UUID.randomUUID().toString();
        String first = mockMvc.perform(sale(o, 5).header("Idempotency-Key", key))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String retry = mockMvc.perform(sale(o, 5).header("Idempotency-Key", key))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<String>read(retry, "$.id")).isEqualTo(JsonPath.read(first, "$.id"));
        Long tickets = jdbc.sql("SELECT count(*) FROM ticket WHERE trip_id = :t").param("t", o.trip()).query(Long.class).single();
        assertThat(tickets).isEqualTo(1);
    }

    @Test
    void aRefusedRefundNeedsAReasonAndCannotThenBePaid() throws Exception {
        Office o = office();
        String ticket = id(mockMvc.perform(sale(o, 6)));
        String refund = JsonPath.read(call(o.joseph(), post(T + "/tickets/" + ticket + "/cancellation"),
                "{\"version\":0,\"reason\":\"Changed mind\"}").andReturn().getResponse().getContentAsString(), "$.refund.id");

        call(o.grace(), post(T + "/refunds/" + refund + "/decision"), "{\"version\":0,\"approve\":false}")
                .andExpect(status().isUnprocessableContent());
        call(o.grace(), post(T + "/refunds/" + refund + "/decision"), "{\"version\":0,\"approve\":false,\"note\":\"Ticket was used\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REFUSED"));
        call(o.joseph(), post(T + "/refunds/" + refund + "/payment"), "{\"version\":1,\"method\":\"CASH\"}")
                .andExpect(status().isUnprocessableContent());
        // A cancelled ticket can't be cancelled again.
        call(o.joseph(), post(T + "/tickets/" + ticket + "/cancellation"), "{\"version\":1,\"reason\":\"again\"}")
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void manualReceiptsAreEnteredOnceAndCountedOnTheShift() throws Exception {
        Office o = office();
        String body = """
                {"sale":{"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":8,"passengerName":"Offline Olive",
                 "passengerPhone":"+260 977 000 200","passengerType":"ADULT","paymentMethod":"CASH"},
                 "manualReceiptNumber":"mr-0042"}""".formatted(o.trip());
        call(o.joseph(), post(T + "/sales/back-capture"), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.manualReceiptNumber").value("MR-0042"));
        call(o.joseph(), post(T + "/sales/back-capture"), body.replace("\"seatNumber\":8", "\"seatNumber\":9"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("manual-receipt-used"));
        // A seat sold while the office was offline is never double-sold.
        call(o.joseph(), post(T + "/sales/back-capture"), body.replace("mr-0042", "mr-0043"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("seat-taken"));

        call(o.joseph(), post(T + "/shifts/current/closing"), "{\"declaredCash\":250}")
                .andExpect(jsonPath("$.manualReceipts").value(1))
                .andExpect(jsonPath("$.expectedCash").value(250.00));
    }

    @Test
    void aClosedShiftCannotSellAndAnOpenOneCannotBeConfirmed() throws Exception {
        Office o = office();
        String shifts = mockMvc.perform(get(T + "/shifts").with(o.grace().token()).param("status", "OPEN"))
                .andReturn().getResponse().getContentAsString();
        String open = JsonPath.read(shifts, "$[0].id");
        call(o.grace(), post(T + "/shifts/" + open + "/confirmation"), "{\"version\":0}")
                .andExpect(status().isUnprocessableContent());

        call(o.joseph(), post(T + "/shifts/current/closing"), "{\"declaredCash\":0}").andExpect(status().isOk());
        mockMvc.perform(sale(o, 1)).andExpect(status().isUnprocessableContent());
        // Nor can Joseph start another shift until his cash is checked.
        call(o.joseph(), post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(o.net().intercity()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("shift-already-open"));
    }

    @Test
    void passengersOfACancelledTripCannotBoardAndAPassengerIdIsRequiredWhereTheCompanySaysSo() throws Exception {
        Office o = office();
        TestUsers.TestUser moses = new TestUsers(jdbc).inCompany(Role.CONDUCTOR, o.net().company());
        String ticket = id(mockMvc.perform(sale(o, 2)));
        call(o.net().peter(), post("/api/v1/trips/" + o.trip() + "/cancellation"), "{\"version\":0,\"reason\":\"Flooded road\"}")
                .andExpect(status().isOk());
        call(moses, post(T + "/tickets/" + ticket + "/boarding"), "").andExpect(status().isUnprocessableContent());

        // Cross-border style rule: this route now needs an NRC or passport.
        String routes = mockMvc.perform(get("/api/v1/network/routes").with(o.net().peter().token()))
                .andReturn().getResponse().getContentAsString();
        int version = JsonPath.read(routes, "$[0].version");
        call(o.net().peter(), put("/api/v1/network/routes/" + o.net().route() + "/passenger-id"),
                "{\"version\":%d,\"required\":true}".formatted(version)).andExpect(status().isOk());
        String other = JsonPath.read(call(o.net().peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT08:00\",\"busTypeId\":\"%s\"}".formatted(o.net().route(),
                        LocalDate.now(ZoneId.of("Africa/Lusaka")).plusDays(3), o.net().coach()))
                .andReturn().getResponse().getContentAsString(), "$.id");
        String withoutId = """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":1,"passengerName":"No Id",
                 "passengerPhone":"+260 977 000 300","passengerType":"ADULT","paymentMethod":"CASH"}""".formatted(other);
        call(o.joseph(), post(T + "/sales"), withoutId).andExpect(status().isUnprocessableContent());
        call(o.joseph(), post(T + "/sales"), withoutId.replace("\"passengerType\"", "\"passengerIdNumber\":\"123456/10/1\",\"passengerType\""))
                .andExpect(status().isCreated());
    }

    @Test
    void faresCannotStartInThePastAndTheLatestStartedPriceApplies() throws Exception {
        Office o = office();
        LocalDate today = LocalDate.now(ZoneId.of("Africa/Lusaka"));
        call(o.net().peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":300}]}
                """.formatted(o.net().route(), today.minusDays(1))).andExpect(status().isUnprocessableContent());
        call(o.net().peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":300}]}
                """.formatted(o.net().route(), today.plusDays(7))).andExpect(status().isCreated());
        // The future price is listed but today's sale still costs K250.
        mockMvc.perform(sale(o, 3)).andExpect(status().isCreated()).andExpect(jsonPath("$.price").value(250.00));
    }

    @Test
    void theOverviewShowsTheDayAndHidesMoneyFromThoseWhoMayNotSeeSales() throws Exception {
        Office o = office();
        mockMvc.perform(sale(o, 4)).andExpect(status().isCreated());

        mockMvc.perform(get(T + "/overview").with(o.net().peter().token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companyCode").exists())
                .andExpect(jsonPath("$.ticketsSoldToday").value(1))
                .andExpect(jsonPath("$.cashToday").value(250.00))
                .andExpect(jsonPath("$.shiftsOpen").value(1))
                .andExpect(jsonPath("$.nextDepartures[0].sold").value(1))
                .andExpect(jsonPath("$.nextDepartures[0].busRegistration").doesNotExist())
                .andExpect(jsonPath("$.nextDepartures[0].driverName").doesNotExist())
                .andExpect(jsonPath("$.tripsWithoutBus").value(1))
                .andExpect(jsonPath("$.tripsWithoutDriver").value(1))
                .andExpect(jsonPath("$.driversPapersExpiring").value(0))
                .andExpect(jsonPath("$.paymentsUnresolved").value(0))
                .andExpect(jsonPath("$.channelsToday.counterCashTickets").value(1))
                .andExpect(jsonPath("$.channelsToday.counterCash").value(250.00))
                .andExpect(jsonPath("$.channelsToday.onlineTickets").value(0))
                .andExpect(jsonPath("$.lastSevenDays.length()").value(7))
                .andExpect(jsonPath("$.lastSevenDays[6].counterTickets").value(1))
                .andExpect(jsonPath("$.lastSevenDays[6].onlineTickets").value(0))
                .andExpect(jsonPath("$.routesToday").isArray())   // the trip is in two days
                .andExpect(jsonPath("$.yesterdaySoFar.tickets").value(0))
                .andExpect(jsonPath("$.yesterdaySoFar.takings").value(0));

        // With a driver on the trip, it no longer needs one; a driver whose PSV permit runs out soon is counted.
        o.net().driveWith(mockMvc, o.trip(), 0);
        call(o.net().peter(), post("/api/v1/drivers"), """
                {"employeeNumber":"D-SOON","fullName":"Mwila Banda","phone":"0966 000111","licenceNumber":"L-SOON",
                 "licenceClass":"C1","licenceExpiresOn":"2099-12-31","psvExpiresOn":"%s"}
                """.formatted(LocalDate.now(ZoneId.of("Africa/Lusaka")).plusDays(10))).andExpect(status().isCreated());
        mockMvc.perform(get(T + "/overview").with(o.net().peter().token()))
                .andExpect(jsonPath("$.nextDepartures[0].driverName").value("Daniel Phiri"))
                .andExpect(jsonPath("$.tripsWithoutDriver").value(0))
                .andExpect(jsonPath("$.driversPapersExpiring").value(1));

        // A ticket agent sees the day, but not the company's takings.
        mockMvc.perform(get(T + "/overview").with(o.joseph().token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketsSoldToday").value(1))
                .andExpect(jsonPath("$.cashToday").doesNotExist())
                .andExpect(jsonPath("$.channelsToday").doesNotExist())
                .andExpect(jsonPath("$.lastSevenDays[6].takings").doesNotExist());
        // Trip lists carry the seats sold.
        mockMvc.perform(get("/api/v1/trips").with(o.joseph().token())
                        .param("from", LocalDate.now(ZoneId.of("Africa/Lusaka")).toString())
                        .param("to", LocalDate.now(ZoneId.of("Africa/Lusaka")).plusDays(3).toString()))
                .andExpect(jsonPath("$[?(@.id == '%s')].ticketsSold".formatted(o.trip())).value(1));
    }

    @Test
    void reportsAddUpAndOnlySalesViewersSeeThem() throws Exception {
        Office o = office();
        mockMvc.perform(sale(o, 1)).andExpect(status().isCreated());
        mockMvc.perform(sale(o, 2)).andExpect(status().isCreated());
        String today = LocalDate.now(ZoneId.of("Africa/Lusaka")).toString();

        mockMvc.perform(get(T + "/reports").with(o.net().peter().token()).param("from", today).param("to", today))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.tickets").value(2))
                .andExpect(jsonPath("$.totals.takings").value(500.00))
                .andExpect(jsonPath("$.totals.cash").value(500.00))
                .andExpect(jsonPath("$.totals.averageFare").value(250.00))
                .andExpect(jsonPath("$.byDay[0].tickets").value(2))
                .andExpect(jsonPath("$.byOffice[0].name").value("Intercity"))
                .andExpect(jsonPath("$.byAgent[0].tickets").value(2))
                .andExpect(jsonPath("$.byPayment[0].name").value("CASH"))
                .andExpect(jsonPath("$.topJourneys[0].from").value("Lusaka Intercity"));
        mockMvc.perform(get(T + "/reports").with(o.joseph().token()).param("from", today).param("to", today))
                .andExpect(status().isForbidden());
    }

    @Test
    void theNotificationsCentreShowsTheCompanysActivityAndMessagesOnly() throws Exception {
        Office o = office();
        String ticket = id(mockMvc.perform(sale(o, 1)));
        Office rival = office();

        String feed = mockMvc.perform(get("/api/v1/activity").with(o.grace().token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events[?(@.action == 'ticket.sold')]").isNotEmpty())
                .andExpect(jsonPath("$.messages[0].template").value("ticket.issued"))
                .andExpect(jsonPath("$.messages[0].channel").value("SMS"))
                .andExpect(jsonPath("$.messages[0].recipient").value("Passenger 1"))
                .andReturn().getResponse().getContentAsString();
        assertThat(feed).contains(ticket);
        // The rival company's feed never contains this company's sale.
        String rivalFeed = mockMvc.perform(get("/api/v1/activity").with(rival.grace().token()))
                .andReturn().getResponse().getContentAsString();
        assertThat(rivalFeed).doesNotContain(ticket);
    }

    @Test
    void aTripChangeWaitsForASaleInFlightAndClosingAShiftWaitsForASaleOnIt() throws Exception {
        Office o = office();
        UUID shift = jdbc.sql("SELECT id FROM sales_shift WHERE agent_user_id = :a").param("a", o.joseph().id())
                .query(UUID.class).single();

        // A sale in flight holds a shared lock on its trip and its shift until it commits.
        long waited = whileASaleHoldsTheLocksOn(o.net().company(), o.trip(), shift, () ->
                call(o.net().peter(), post("/api/v1/trips/" + o.trip() + "/cancellation"),
                        "{\"version\":0,\"reason\":\"Bus broke down\"}").andExpect(status().isOk()));
        assertThat(waited).isGreaterThanOrEqualTo(700);

        waited = whileASaleHoldsTheLocksOn(o.net().company(), o.trip(), shift, () ->
                call(o.joseph(), post(T + "/shifts/current/closing"), "{\"declaredCash\":0}").andExpect(status().isOk()));
        assertThat(waited).isGreaterThanOrEqualTo(700);
    }

    @Test
    void routeRowsAddUpToTheTotalEvenForTicketsSoldTodayForALaterTrip() throws Exception {
        Office o = office();                       // its trip leaves in two days
        mockMvc.perform(sale(o, 1)).andExpect(status().isCreated());
        mockMvc.perform(sale(o, 2)).andExpect(status().isCreated());
        String today = LocalDate.now(ZoneId.of("Africa/Lusaka")).toString();

        mockMvc.perform(get(T + "/reports").with(o.grace().token()).param("from", today).param("to", today))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.tickets").value(2))
                .andExpect(jsonPath("$.totals.takings").value(500.0))
                .andExpect(jsonPath("$.byRoute.length()").value(1))
                .andExpect(jsonPath("$.byRoute[0].tickets").value(2))
                .andExpect(jsonPath("$.byRoute[0].takings").value(500.0))
                .andExpect(jsonPath("$.byRoute[0].trips").value(0));   // no trip departs today
    }

    @Test
    void aBusCannotBecomeASmallerTypeWhileItsTripsHaveSeatsSoldBeyondIt() throws Exception {
        Office o = office();
        TestNetwork net = o.net();
        call(net.peter(), post("/api/v1/trips/" + o.trip() + "/bus"), "{\"version\":0,\"busId\":\"%s\"}".formatted(net.bus()))
                .andExpect(status().isOk());
        id(mockMvc.perform(sale(o, 50)));

        // 40 seats: seat 50 would not exist. Refused, and the trip keeps its 60-seat layout.
        UUID forty = net.smallBusType(mockMvc, 10);
        call(net.peter(), put("/api/v1/network/buses/" + net.bus()),
                "{\"version\":0,\"busTypeId\":\"%s\",\"active\":true}".formatted(forty))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("network-rule"));
        UUID tripType = jdbc.sql("SELECT bus_type_id FROM trip WHERE id = :t").param("t", o.trip()).query(UUID.class).single();
        assertThat(tripType).isEqualTo(net.coach());

        // 52 seats: seat 50 still exists, so the change goes through and the trip takes the new layout.
        UUID fiftyTwo = net.smallBusType(mockMvc, 13);
        call(net.peter(), put("/api/v1/network/buses/" + net.bus()),
                "{\"version\":0,\"busTypeId\":\"%s\",\"active\":true}".formatted(fiftyTwo))
                .andExpect(status().isOk());
        tripType = jdbc.sql("SELECT bus_type_id FROM trip WHERE id = :t").param("t", o.trip()).query(UUID.class).single();
        assertThat(tripType).isEqualTo(fiftyTwo);
    }

    @Test
    void aTicketCannotBeCancelledOnceTheBusIsDueToHaveLeftEvenIfNobodyPressedDepart() throws Exception {
        Office o = office();
        String ticket = id(mockMvc.perform(sale(o, 1)));
        // Departure time passes; the conductor never marks the trip DEPARTED.
        int moved = TenantContext.callAs(TenantScope.company(o.net().company()), () ->
                jdbc.sql("UPDATE trip SET departure_at = now() - interval '3 hours' WHERE id = :t").param("t", o.trip()).update());
        assertThat(moved).isEqualTo(1);

        call(o.joseph(), post(T + "/tickets/" + ticket + "/cancellation"), "{\"version\":0,\"reason\":\"Changed plans\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("ticketing-rule"));
        String status = jdbc.sql("SELECT status FROM ticket WHERE id = :id").param("id", UUID.fromString(ticket))
                .query(String.class).single();
        assertThat(status).isEqualTo("ISSUED");
    }

    @Test
    void theActivityFeedIsOnlyForPeopleWhoMayReadTheAuditTrail() throws Exception {
        Office o = office();
        TestUsers users = new TestUsers(jdbc);
        // Agents and conductors would see staff-removal reasons, cash differences and passenger names.
        mockMvc.perform(get("/api/v1/activity").with(o.joseph().token())).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/activity").with(users.inCompany(Role.CONDUCTOR, o.net().company()).token()))
                .andExpect(status().isForbidden());
        // TransitHub staff need the audit permission, not just any role.
        mockMvc.perform(get("/api/v1/activity").with(users.platform(Role.VERIFICATION_OFFICER).token()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/activity").with(users.platform(Role.PLATFORM_ADMINISTRATOR).token()))
                .andExpect(status().isOk());
    }

    @Test
    void ticketListsShowWhoSoldWhatAndAgentsSeeOnlyTheirOwn() throws Exception {
        Office o = office();
        TestUsers.TestUser natasha = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, o.net().company());
        call(natasha, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(o.net().intercity())).andExpect(status().isCreated());
        mockMvc.perform(sale(o, 1)).andExpect(status().isCreated());                       // by Joseph
        call(natasha, post(T + "/sales"), """
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":2,"passengerName":"Chipo Mwale",
                 "passengerPhone":"+260 966 123 456","passengerType":"ADULT","paymentMethod":"CASH"}""".formatted(o.trip()))
                .andExpect(status().isCreated());
        String today = LocalDate.now(ZoneId.of("Africa/Lusaka")).toString();

        // The supervisor sees both sales, each with who sold it and where.
        mockMvc.perform(get(T + "/tickets").with(o.grace().token()).param("from", today).param("to", today))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.passengerName == 'Chipo Mwale')].soldById").value(natasha.id().toString()))
                .andExpect(jsonPath("$[?(@.passengerName == 'Chipo Mwale')].officeName").value("Intercity"));
        mockMvc.perform(get(T + "/tickets").with(o.grace().token()).param("from", today).param("to", today)
                        .param("soldBy", o.joseph().id().toString()))
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(get(T + "/tickets").with(o.grace().token()).param("from", today).param("to", today).param("q", "966123"))
                .andExpect(jsonPath("$[0].passengerName").value("Chipo Mwale"));
        // An agent sees only their own sales, even when asking for someone else's.
        mockMvc.perform(get(T + "/tickets").with(natasha.token()).param("from", today).param("to", today)
                        .param("soldBy", o.joseph().id().toString()))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].passengerName").value("Chipo Mwale"));
    }

    // --- fixture ----------------------------------------------------------------

    record Office(TestNetwork net, UUID trip, TestUsers.TestUser joseph, TestUsers.TestUser grace) {
    }

    @FunctionalInterface
    interface Step {
        void run() throws Exception;
    }

    /** Runs the step while another transaction holds a sale's shared locks for one second; returns how long it waited (ms). */
    private long whileASaleHoldsTheLocksOn(UUID company, UUID trip, UUID shift, Step step) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        // In the company's scope, as a real sale: row-level security lets only the company lock its rows.
        Thread sale = new Thread(() -> TenantContext.runAs(TenantScope.company(company), () ->
                new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    jdbc.sql("SELECT id FROM trip WHERE id = :id FOR SHARE").param("id", trip).query(UUID.class).single();
                    jdbc.sql("SELECT id FROM sales_shift WHERE id = :id FOR SHARE").param("id", shift).query(UUID.class).single();
                    locked.countDown();
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        sale.start();
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        long start = System.nanoTime();
        step.run();
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        sale.join();
        return waited;
    }

    private Office office() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        LocalDate today = LocalDate.now(ZoneId.of("Africa/Lusaka"));
        call(net.peter(), post(T + "/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250}]}
                """.formatted(net.route(), today)).andExpect(status().isCreated());
        call(net.peter(), put(T + "/refund-policy"), "{\"version\":-1,\"bands\":[{\"hoursBefore\":0,\"percent\":100}]}")
                .andExpect(status().isOk());
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(), today.plusDays(2), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser joseph = users.inCompany(Role.TICKET_AGENT, net.company());
        TestUsers.TestUser grace = users.inCompany(Role.TICKET_SUPERVISOR, net.company());
        call(joseph, post(T + "/shifts"), "{\"officeId\":\"%s\"}".formatted(net.intercity())).andExpect(status().isCreated());
        return new Office(net, UUID.fromString(trip), joseph, grace);
    }

    private MockHttpServletRequestBuilder sale(Office o, int seat) {
        return post(T + "/sales").with(o.joseph().token()).contentType(MediaType.APPLICATION_JSON).content("""
                {"tripId":"%s","fromPosition":0,"toPosition":3,"seatNumber":%d,"passengerName":"Passenger %d",
                 "passengerPhone":"+260 977 000 0%02d","passengerType":"ADULT","paymentMethod":"CASH"}
                """.formatted(o.trip(), seat, seat, seat));
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String id(ResultActions result) throws Exception {
        return JsonPath.read(result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }
}
