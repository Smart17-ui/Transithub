package com.transithub.ticketing;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.transithub.identity.TestUsers;
import com.transithub.marketplace.internal.TestMarketplace;
import com.transithub.operations.TestNetwork;
import com.transithub.shared.payment.MobileMoneyCollections;
import com.transithub.shared.payment.MobileMoneyCollections.State;
import com.transithub.shared.payment.MobileMoneyCollections.Status;
import com.transithub.shared.tenancy.PlatformScopeExtension;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;
import com.transithub.ticketing.internal.TestPayments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The money-path review fixes (V33, R3-3, R3-13, R3-14): money that reaches a company's
 * account always ends in a ticket or in a refund staff can see, whatever the provider does
 * and whenever it answers. A scripted provider stands in for mobile money, so each test
 * decides exactly what the provider says, and when.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class PaymentSafetyIntegrationTest {

    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");
    private static final String BOOKINGS = "/api/v1/public/bookings";
    private static final String TOKEN = "X-Booking-Token";
    private static final long FARE = 25000L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TestMarketplace marketplace;

    @Autowired
    private ScriptedMobileMoney provider;

    @Autowired
    private TestPayments background;

    @Test
    void aPaymentWeStoppedWaitingForStillCountsAndASecondPaymentForTheSameBookingIsRefunded() throws Exception {
        Fixture f = fixture();
        Held mary = hold(f, "0966 410 001", 7);
        pay(mary).andExpect(status().isOk());
        UUID first = payments(mary).get(0);

        // Half an hour without an answer: we stop waiting and the passenger may try again.
        age(f, first);
        check(mary).andExpect(jsonPath("$.status").value("HELD"));
        assertThat(paymentStatus(first)).isEqualTo("TIMED_OUT");

        pay(mary).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAYING"));
        UUID second = payments(mary).get(1);
        provider.confirm(second, FARE);
        check(mary).andExpect(jsonPath("$.status").value("PAID"));

        // Then the first prompt is approved after all: the booking is already paid, so that
        // money goes back in full to the number that paid, and no second ticket is issued.
        provider.confirm(first, FARE);
        check(mary).andExpect(jsonPath("$.status").value("PAID"));
        assertThat(paymentStatus(first)).isEqualTo("UNMATCHED");
        assertThat(tickets(mary)).isEqualTo(1);
        assertThat(refundFor(first)).containsEntry("amount_ngwee", FARE).containsEntry("basis", "UNMATCHED_PAYMENT")
                .containsEntry("status", "REQUESTED");

        // Asking again changes nothing: one refund per payment.
        check(mary).andExpect(jsonPath("$.status").value("PAID"));
        Long refunds = jdbc.sql("SELECT count(*) FROM refund WHERE payment_id = :p").param("p", first).query(Long.class).single();
        assertThat(refunds).isOne();
    }

    @Test
    void aPaymentConfirmedAfterTheHoldLapsedStillGetsTheSeat() throws Exception {
        Fixture f = fixture();
        Held john = hold(f, "0966 410 002", 8);
        pay(john).andExpect(status().isOk());
        UUID payment = payments(john).get(0);

        // No answer for half an hour, and the 10-minute hold is over too: the booking fails.
        age(f, payment);
        lapse(f, john);
        check(john).andExpect(jsonPath("$.status").value("FAILED"));

        // A day later the provider says it was paid: the seat is still free, so it is his (R3-3).
        provider.confirm(payment, FARE);
        check(john).andExpect(jsonPath("$.status").value("PAID"));
        assertThat(paymentStatus(payment)).isEqualTo("CONFIRMED");
        assertThat(tickets(john)).isEqualTo(1);
    }

    @Test
    void aWrongAmountIsNeverTakenAsPaymentButIsRefundedInFull() throws Exception {
        Fixture f = fixture();
        Held ann = hold(f, "0966 410 003", 9);
        pay(ann).andExpect(status().isOk());
        UUID payment = payments(ann).get(0);

        provider.confirm(payment, 10000L);
        check(ann).andExpect(jsonPath("$.status").value("HELD"));      // she may pay again while the seat is held
        assertThat(paymentStatus(payment)).isEqualTo("UNMATCHED");
        assertThat(tickets(ann)).isZero();
        assertThat(refundFor(payment)).containsEntry("amount_ngwee", 10000L).containsEntry("basis", "UNMATCHED_PAYMENT");

        pay(ann).andExpect(status().isOk());
        UUID retry = payments(ann).get(1);
        provider.confirm(retry, FARE);
        check(ann).andExpect(jsonPath("$.status").value("PAID"));
    }

    @Test
    void aConfirmationWithoutATransactionIdIsNotBelieved() throws Exception {
        Fixture f = fixture();
        Held tom = hold(f, "0966 410 004", 10);
        pay(tom).andExpect(status().isOk());
        UUID payment = payments(tom).get(0);

        provider.answer(payment, new Status(State.CONFIRMED, FARE, null, null));
        check(tom).andExpect(jsonPath("$.status").value("PAYING"));
        assertThat(paymentStatus(payment)).isEqualTo("REQUESTED");
        assertThat(tickets(tom)).isZero();
    }

    @Test
    void whenTheProviderCallFailsWeAskWhetherItArrivedBeforeSayingNothingWasCharged() throws Exception {
        Fixture f = fixture();

        // The request never reached the provider: nothing charged, and the passenger may try again.
        Held lost = hold(f, "0966 410 005", 11);
        provider.failNextRequest(false);
        pay(lost).andExpect(status().isUnprocessableContent());
        UUID notSent = payments(lost).get(0);
        assertThat(paymentStatus(notSent)).isEqualTo("TIMED_OUT");
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(BOOKINGS + "/" + lost.id())
                        .header(TOKEN, lost.token()))
                .andExpect(jsonPath("$.status").value("HELD"));
        pay(lost).andExpect(status().isOk());

        // The call failed but the request did arrive: the prompt is on the phone, so we wait for it.
        Held arrived = hold(f, "0966 410 006", 12);
        provider.failNextRequest(true);
        pay(arrived).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAYING"));
        UUID sent = payments(arrived).get(0);
        assertThat(providerReference(sent)).isEqualTo(ScriptedMobileMoney.referenceFor(sent));
        provider.confirm(sent, FARE);
        check(arrived).andExpect(jsonPath("$.status").value("PAID"));

        // The provider's answer was never saved (a crash after asking): the payment is found by our reference.
        Held unsaved = hold(f, "0966 410 007", 13);
        pay(unsaved).andExpect(status().isOk());
        UUID payment = payments(unsaved).get(0);
        TenantContext.runAs(TenantScope.company(f.net().company()), () ->
                jdbc.sql("UPDATE payment SET provider_reference = NULL WHERE id = :id").param("id", payment).update());
        provider.confirm(payment, FARE);
        check(unsaved).andExpect(jsonPath("$.status").value("PAID"));
        assertThat(providerReference(payment)).isEqualTo(ScriptedMobileMoney.referenceFor(payment));
    }

    @Test
    void whenTheProviderCantSayWhetherARequestArrivedWeNeverTellThePassengerNothingWasCharged() throws Exception {
        Fixture f = fixture();
        provider.lookupsFail(true);
        try {
            // The request did arrive, but neither the call nor the lookup got an answer: we wait for it.
            Held arrived = hold(f, "0966 410 021", 21);
            provider.failNextRequest(true);
            pay(arrived).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAYING"));
            UUID sent = payments(arrived).get(0);
            assertThat(paymentStatus(sent)).isEqualTo("REQUESTED");
            assertThat(providerReference(sent)).isNull();

            // The request never arrived, and the provider can't say so yet: also waiting, not "nothing charged".
            Held lost = hold(f, "0966 410 022", 22);
            provider.failNextRequest(false);
            pay(lost).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAYING"));
            UUID notSent = payments(lost).get(0);
            assertThat(paymentStatus(notSent)).isEqualTo("REQUESTED");

            // The provider is back. The first was approved on the phone: tickets.
            provider.lookupsFail(false);
            provider.confirm(sent, FARE);
            check(arrived).andExpect(jsonPath("$.status").value("PAID"));
            assertThat(tickets(arrived)).isOne();

            // The second never reached it: after a short grace the passenger may try again.
            check(lost).andExpect(jsonPath("$.status").value("PAYING"));
            ageBy(f, notSent, "3 minutes");
            check(lost).andExpect(jsonPath("$.status").value("HELD"));
            assertThat(paymentStatus(notSent)).isEqualTo("TIMED_OUT");
            pay(lost).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAYING"));
        } finally {
            provider.lookupsFail(false);
        }
    }

    @Test
    void aPaymentWithNoFinalAnswerAfterTwoDaysGoesToStaffAndIsNeverDroppedSilently() throws Exception {
        Fixture f = fixture();
        UUID company = f.net().company();

        // The provider got the request but never gives a final answer.
        Held silent = hold(f, "0966 410 023", 23);
        pay(silent).andExpect(status().isOk());
        UUID payment = payments(silent).get(0);
        ageBy(f, payment, "31 minutes");
        background.backgroundCheck(company, payment);
        assertThat(paymentStatus(payment)).isEqualTo("TIMED_OUT");
        assertThat(background.isDue(payment)).isFalse();     // just checked: asked again in a minute
        clearLastChecked(f, payment);
        assertThat(background.isDue(payment)).isTrue();

        // Still watched within the two days...
        ageBy(f, payment, "1 day");
        background.backgroundCheck(company, payment);
        assertThat(paymentStatus(payment)).isEqualTo("TIMED_OUT");

        // ...then handed to staff, on the booking's activity, and no longer asked about.
        ageBy(f, payment, "1 day");
        background.backgroundCheck(company, payment);
        assertThat(paymentStatus(payment)).isEqualTo("UNRESOLVED");
        assertThat(audited("payment.unresolved", silent)).isOne();
        assertThat(background.isDue(payment)).isFalse();     // no longer asked about
        provider.confirm(payment, FARE);
        background.backgroundCheck(company, payment);
        check(silent);
        assertThat(paymentStatus(payment)).isEqualTo("UNRESOLVED");
        assertThat(audited("payment.unresolved", silent)).isOne();

        // A request the provider never got is closed quietly at the end of the watch: no money moved.
        Held lost = hold(f, "0966 410 024", 24);
        provider.failNextRequest(false);
        pay(lost).andExpect(status().isUnprocessableContent());
        UUID notSent = payments(lost).get(0);
        ageBy(f, notSent, "2 days 1 minute");
        background.backgroundCheck(company, notSent);
        assertThat(paymentStatus(notSent)).isEqualTo("NOT_SENT");
        assertThat(audited("payment.unresolved", lost)).isZero();
    }

    @Test
    void onlyTransitHubVerifiesAPayoutAccount() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        UUID company = net.company();
        // A company can't add an account that is already verified...
        assertThatThrownBy(() -> TenantContext.runAs(TenantScope.company(company), () -> jdbc.sql("""
                INSERT INTO company_payout_account (id, company_id, method, account_number, holder_kind, holder_name,
                                                    status, submitted_by, submitted_at, decided_by, decided_at)
                VALUES (:id, :c, 'MTN_MOMO', '+260966000001', 'COMPANY', 'Self Verified Ltd', 'VERIFIED', :by, now(), :by, now())
                """).param("id", UUID.randomUUID()).param("c", company).param("by", UUID.randomUUID()).update()))
                .isInstanceOf(DataAccessException.class);

        // ...nor verify the one it submitted; it may only retire its own.
        UUID account = UUID.randomUUID();
        TenantContext.runAs(TenantScope.company(company), () -> jdbc.sql("""
                INSERT INTO company_payout_account (id, company_id, method, account_number, holder_kind, holder_name,
                                                    status, submitted_by, submitted_at)
                VALUES (:id, :c, 'MTN_MOMO', '+260966000001', 'COMPANY', 'Honest Coaches Ltd', 'SUBMITTED', :by, now())
                """).param("id", account).param("c", company).param("by", UUID.randomUUID()).update());
        assertThatThrownBy(() -> TenantContext.runAs(TenantScope.company(company), () -> jdbc.sql("""
                UPDATE company_payout_account SET status = 'VERIFIED', decided_by = :by, decided_at = now() WHERE id = :id
                """).param("id", account).param("by", UUID.randomUUID()).update()))
                .isInstanceOf(DataAccessException.class);
        TenantContext.runAs(TenantScope.company(company), () -> jdbc.sql("""
                UPDATE company_payout_account SET status = 'REPLACED' WHERE id = :id
                """).param("id", account).update());
        String status = jdbc.sql("SELECT status FROM company_payout_account WHERE id = :id").param("id", account)
                .query(String.class).single();
        assertThat(status).isEqualTo("REPLACED");
    }

    // --- the scripted provider ---------------------------------------------------------------

    /**
     * Mobile money whose every answer the test chooses: PENDING until told otherwise. Named
     * like the test provider so payments recorded by it are checked by it.
     */
    static class ScriptedMobileMoney implements MobileMoneyCollections {

        private final Map<String, Status> answers = new ConcurrentHashMap<>();
        private final Map<String, String> received = new ConcurrentHashMap<>();
        private volatile @Nullable Boolean failNext;
        private volatile boolean lookupsFail;

        static String referenceFor(UUID paymentId) {
            return "SCRIPTED-" + paymentId;
        }

        void answer(UUID paymentId, Status status) {
            answers.put(referenceFor(paymentId), status);
        }

        void confirm(UUID paymentId, long amountNgwee) {
            answer(paymentId, new Status(State.CONFIRMED, amountNgwee, "TX-" + paymentId, null));
        }

        /** The next request fails at our end; {@code arrived} says whether the provider got it anyway. */
        void failNextRequest(boolean arrived) {
            failNext = arrived;
        }

        /** While on, the provider can't be asked whether it got a request. */
        void lookupsFail(boolean fail) {
            lookupsFail = fail;
        }

        @Override
        public String name() {
            return "SIMULATED";
        }

        @Override
        public String requestCollection(Network network, String payerPhone, long amountNgwee, String ourReference, Payee payee) {
            String reference = "SCRIPTED-" + ourReference;
            Boolean fail = failNext;
            failNext = null;
            if (fail != null) {
                if (fail) {
                    received.put(ourReference, reference);
                }
                throw new IllegalStateException("The provider did not answer in time");
            }
            received.put(ourReference, reference);
            return reference;
        }

        @Override
        public Optional<String> findRequest(String ourReference) {
            if (lookupsFail) {
                throw new IllegalStateException("The provider is not answering");
            }
            return Optional.ofNullable(received.get(ourReference));
        }

        @Override
        public Status status(String providerReference) {
            return answers.getOrDefault(providerReference, new Status(State.PENDING, 0, null, null));
        }
    }

    @TestConfiguration
    static class ScriptedProviderConfiguration {

        @Bean
        @Primary
        ScriptedMobileMoney scriptedMobileMoney() {
            return new ScriptedMobileMoney();
        }
    }

    // --- set-up ----------------------------------------------------------------------------

    record Fixture(TestNetwork net, String trip) {
    }

    record Held(UUID id, String token) {
    }

    private Fixture fixture() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        call(net.peter(), post("/api/v1/ticketing/fares"), """
                {"routeId":"%s","validFrom":"%s","prices":[{"fromPosition":0,"toPosition":3,"adult":250,"child":120}]}
                """.formatted(net.route(), LocalDate.now(ZAMBIA))).andExpect(status().isCreated());
        String trip = JsonPath.read(call(net.peter(), post("/api/v1/trips"),
                "{\"routeId\":\"%s\",\"departure\":\"%sT06:00\",\"busTypeId\":\"%s\"}".formatted(net.route(),
                        LocalDate.now(ZAMBIA).plusDays(2), net.coach()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        marketplace.list(net.company());
        marketplace.publish();
        return new Fixture(net, trip);
    }

    private Held hold(Fixture f, String phone, int seat) throws Exception {
        String body = mockMvc.perform(post(BOOKINGS).contentType(MediaType.APPLICATION_JSON).content("""
                        {"tripId":"%s","fromPosition":0,"toPosition":3,"phone":"%s",
                         "passengers":[{"seatNumber":%d,"name":"Passenger %d","type":"ADULT"}]}
                        """.formatted(f.trip(), phone, seat, seat)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return new Held(UUID.fromString(JsonPath.read(body, "$.booking.id")), JsonPath.read(body, "$.accessToken"));
    }

    private ResultActions pay(Held h) throws Exception {
        return mockMvc.perform(post(BOOKINGS + "/" + h.id() + "/payment").header(TOKEN, h.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"network\":\"MTN_MOMO\"}"));
    }

    private ResultActions check(Held h) throws Exception {
        return mockMvc.perform(post(BOOKINGS + "/" + h.id() + "/check").header(TOKEN, h.token()));
    }

    /** The booking's payments, oldest first. */
    private List<UUID> payments(Held h) {
        return jdbc.sql("SELECT id FROM payment WHERE booking_id = :b ORDER BY requested_at, id").param("b", h.id())
                .query(UUID.class).list();
    }

    private String paymentStatus(UUID payment) {
        return jdbc.sql("SELECT status FROM payment WHERE id = :id").param("id", payment).query(String.class).single();
    }

    private @Nullable String providerReference(UUID payment) {
        return (String) jdbc.sql("SELECT provider_reference FROM payment WHERE id = :id").param("id", payment).query()
                .singleRow().get("provider_reference");
    }

    private long tickets(Held h) {
        return jdbc.sql("SELECT count(*) FROM ticket WHERE booking_id = :b").param("b", h.id()).query(Long.class).single();
    }

    private Map<String, Object> refundFor(UUID payment) {
        return jdbc.sql("SELECT amount_ngwee, basis, status FROM refund WHERE payment_id = :p").param("p", payment)
                .query().singleRow();
    }

    /** Half an hour passes with no answer from the payer's phone. */
    private void age(Fixture f, UUID payment) {
        TenantContext.runAs(TenantScope.company(f.net().company()), () -> jdbc.sql("""
                UPDATE payment SET requested_at = requested_at - interval '31 minutes' WHERE id = :id
                """).param("id", payment).update());
    }

    /** Time passes since the payment was requested. */
    private void ageBy(Fixture f, UUID payment, String interval) {
        TenantContext.runAs(TenantScope.company(f.net().company()), () -> jdbc.sql(
                "UPDATE payment SET requested_at = requested_at - cast(:i AS interval) WHERE id = :id")
                .param("i", interval).param("id", payment).update());
    }

    private void clearLastChecked(Fixture f, UUID payment) {
        TenantContext.runAs(TenantScope.company(f.net().company()), () -> jdbc.sql(
                "UPDATE payment SET last_checked_at = NULL WHERE id = :id").param("id", payment).update());
    }

    private long audited(String action, Held h) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = :a AND entity_id = :b")
                .param("a", action).param("b", h.id()).query(Long.class).single();
    }

    /** The 10-minute hold runs out. */
    private void lapse(Fixture f, Held h) {
        TenantContext.runAs(TenantScope.company(f.net().company()), () -> {
            jdbc.sql("UPDATE booking SET held_until = now() - interval '1 minute' WHERE id = :id").param("id", h.id()).update();
            jdbc.sql("""
                    UPDATE seat_claim SET expires_at = now() - interval '1 minute'
                     WHERE booking_passenger_id IN (SELECT id FROM booking_passenger WHERE booking_id = :id)
                    """).param("id", h.id()).update();
        });
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
