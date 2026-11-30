package com.transithub.marketplace;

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
import com.transithub.onboarding.TestCompanies;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 3 §5.1: what a company needs before selling online (AC-R3-SET-01..03, BP-03 K). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class OnlineSalesSetupIntegrationTest {

    private static final String SETTINGS = "/api/v1/company/online-sales";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aVerifiedPayoutAccountLetsTheCompanySwitchOnlineSalesOnAndANewAccountPausesThem() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser mutale = users.inCompany(Role.COMPANY_ADMINISTRATOR, company);
        TestUsers.TestUser ruth = users.platform(Role.VERIFICATION_OFFICER);

        // Nothing yet: off, default cut-off and commission.
        mockMvc.perform(get(SETTINGS).with(mutale.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.cutoffMinutes").value(60))
                .andExpect(jsonPath("$.commissionRatePercent").value(5.0))
                .andExpect(jsonPath("$.listed").value(false))
                .andExpect(jsonPath("$.version").value(-1));

        // An Airtel number for MTN is refused; the MTN number is stored in one form.
        call(mutale, post(SETTINGS + "/payout-account"), account("MTN_MOMO", "0977 123 456"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("online-sales-rule"));
        String first = id(call(mutale, post(SETTINGS + "/payout-account"), account("MTN_MOMO", "0966 123 456"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountNumber").value("+260966123456"))
                .andExpect(jsonPath("$.status").value("SUBMITTED")));

        // Not before it is verified.
        call(mutale, put(SETTINGS), "{\"version\":-1,\"enabled\":true,\"cutoffMinutes\":60}")
                .andExpect(status().isUnprocessableContent());

        // Ruth sees it with the company's record; a rejection needs a reason; she verifies it.
        mockMvc.perform(get("/api/v1/payout-accounts").with(ruth.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.account.id == '%s')].companyId".formatted(first)).value(company.toString()));
        call(ruth, post("/api/v1/payout-accounts/" + first + "/decision"), "{\"version\":0,\"verify\":false}")
                .andExpect(status().isUnprocessableContent());
        // R3-13: every administrator and the primary contact were alerted to the change.
        Long alerts = jdbc.sql("SELECT count(*) FROM notification_outbox WHERE template = 'payout.changed' AND company_id = :c"
                        + " AND recipient_user_id IN (:admin, :contact)")
                .param("c", company).param("admin", mutale.id().toString()).param("contact", "company-contact:" + company)
                .query(Long.class).single();
        assertThat(alerts).isEqualTo(2);
        // R3-13: no verification without phoning the company on the number from its application.
        jdbc.sql("UPDATE companies SET contact_phone = '+260 211 250 000' WHERE id = :c").param("c", company).update();
        call(ruth, post("/api/v1/payout-accounts/" + first + "/decision"), "{\"version\":0,\"verify\":true}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("online-sales-rule"));
        call(ruth, post("/api/v1/payout-accounts/" + first + "/decision"),
                "{\"version\":0,\"verify\":true,\"phoneConfirmedWith\":\"Mutale Phiri, director\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.account.status").value("VERIFIED"))
                .andExpect(jsonPath("$.companyPhone").value("+260 211 250 000"));
        String called = jdbc.sql("SELECT phone_check_number FROM company_payout_account WHERE id = :id")
                .param("id", UUID.fromString(first)).query(String.class).single();
        assertThat(called).isEqualTo("+260 211 250 000");
        Long told = jdbc.sql("SELECT count(*) FROM notification_outbox WHERE recipient_user_id = :u AND template = 'payout.verified'")
                .param("u", mutale.id().toString()).query(Long.class).single();
        assertThat(told).isEqualTo(1);

        // Switched on with a 90-minute cut-off: listed.
        call(mutale, put(SETTINGS), "{\"version\":-1,\"enabled\":true,\"cutoffMinutes\":90}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listed").value(true))
                .andExpect(jsonPath("$.cutoffMinutes").value(90));
        call(mutale, put(SETTINGS), "{\"version\":0,\"enabled\":true,\"cutoffMinutes\":20}")
                .andExpect(status().isUnprocessableContent());

        // A new account replaces the old one; online sales pause until it is verified.
        call(mutale, post(SETTINGS + "/payout-account"), """
                {"method":"BANK","accountNumber":"0123456789","bankName":"Zanaco","holderKind":"DIRECTOR","holderName":"Mutale Phiri"}
                """).andExpect(status().isCreated());
        mockMvc.perform(get(SETTINGS).with(mutale.token()))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.listed").value(false))
                .andExpect(jsonPath("$.payoutAccount.method").value("BANK"))
                .andExpect(jsonPath("$.notListedBecause").value("Paused until TransitHub verifies your new payout account."));
        String old = jdbc.sql("SELECT status FROM company_payout_account WHERE id = :id").param("id", UUID.fromString(first))
                .query(String.class).single();
        assertThat(old).isEqualTo("REPLACED");
    }

    @Test
    void onlySomeoneWhoMayDoesEachStep() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        UUID other = TestCompanies.create(jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser admin = users.inCompany(Role.COMPANY_ADMINISTRATOR, company);
        TestUsers.TestUser agent = users.inCompany(Role.TICKET_AGENT, company);
        TestUsers.TestUser otherAdmin = users.inCompany(Role.COMPANY_ADMINISTRATOR, other);
        String account = id(call(admin, post(SETTINGS + "/payout-account"), account("AIRTEL_MONEY", "+260 977 000 111"))
                .andExpect(status().isCreated()));

        mockMvc.perform(get(SETTINGS).with(agent.token())).andExpect(status().isForbidden());
        // A company cannot verify payout accounts, its own or another's.
        call(admin, post("/api/v1/payout-accounts/" + account + "/decision"), "{\"version\":0,\"verify\":true}")
                .andExpect(status().isForbidden());
        // Another company never sees this one's account.
        mockMvc.perform(get(SETTINGS).with(otherAdmin.token()))
                .andExpect(jsonPath("$.payoutAccount").doesNotExist());
        // Commission rates are TransitHub's to set.
        call(admin, put("/api/v1/commission-rates/" + company), "{\"ratePercent\":1}").andExpect(status().isForbidden());
    }

    @Test
    void transitHubSetsTheCommissionRateAndTheCompanySeesIt() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser admin = users.inCompany(Role.COMPANY_ADMINISTRATOR, company);
        TestUsers.TestUser platformAdmin = users.platform(Role.PLATFORM_ADMINISTRATOR);

        call(platformAdmin, put("/api/v1/commission-rates/" + company), "{\"ratePercent\":31}")
                .andExpect(status().isUnprocessableContent());
        call(platformAdmin, put("/api/v1/commission-rates/" + company), "{\"ratePercent\":7.5}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ratePercent").value(7.5))
                .andExpect(jsonPath("$.defaultRate").value(false));
        mockMvc.perform(get(SETTINGS).with(admin.token()))
                .andExpect(jsonPath("$.commissionRatePercent").value(7.5));
        mockMvc.perform(get("/api/v1/commission-rates").with(platformAdmin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.companyId == '%s')].ratePercent".formatted(company)).value(7.5));
    }

    private static String account(String method, String number) {
        return """
                {"method":"%s","accountNumber":"%s","holderKind":"COMPANY","holderName":"Kafue Express Coaches Ltd"}
                """.formatted(method, number);
    }

    private ResultActions call(TestUsers.TestUser as, MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.with(as.token()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String id(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
    }
}
