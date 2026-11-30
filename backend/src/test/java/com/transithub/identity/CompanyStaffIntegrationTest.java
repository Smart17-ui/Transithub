package com.transithub.identity;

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
import com.transithub.onboarding.TestCompanies;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 2 §5.1: a Company Administrator manages the company's own staff (AC-R2-STF-01..03). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class CompanyStaffIntegrationTest {

    private static final String BASE = "/api/v1/company/staff";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private FakeIdentityProviderAdmin identityProvider;

    @Test
    void theAdministratorAddsATicketAgentWhoCanThenSell() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser mutale = new TestUsers(jdbc).inCompany(Role.COMPANY_ADMINISTRATOR, company);
        String email = "joseph-" + UUID.randomUUID() + "@kafue.test";

        String body = add(mutale, email, "TICKET_AGENT")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID joseph = UUID.fromString(JsonPath.read(body, "$.userId"));

        String subject = jdbc.sql("SELECT identity_subject FROM user_account WHERE id = :id").param("id", joseph)
                .query(String.class).single();
        assertThat(identityProvider.setupEmailsSentTo).contains(subject);
        mockMvc.perform(get(BASE).with(mutale.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '%s')].roles[0]".formatted(joseph)).value("TICKET_AGENT"));
        Long audited = jdbc.sql("SELECT count(*) FROM audit_event WHERE entity_id = :id AND action = 'company.staff-added'"
                        + " AND company_id = :c").param("id", joseph).param("c", company).query(Long.class).single();
        assertThat(audited).isEqualTo(1);

        // Joseph's role works in his company from his next request.
        TestUsers.TestUser josephUser = new TestUsers.TestUser(joseph, subject, null);
        mockMvc.perform(get("/api/v1/me").with(josephUser.token()))
                .andExpect(jsonPath("$.roles[0]").value("TICKET_AGENT"))
                .andExpect(jsonPath("$.companyIds[0]").value(company.toString()));
    }

    @Test
    void platformRolesCannotBeGivenByACompany() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser admin = new TestUsers(jdbc).inCompany(Role.COMPANY_ADMINISTRATOR, company);

        add(admin, "x-" + UUID.randomUUID() + "@kafue.test", "PLATFORM_ADMINISTRATOR")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("staff-rule"));
    }

    @Test
    void aTicketAgentCannotManageStaff() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser agent = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, company);

        mockMvc.perform(get(BASE).with(agent.token())).andExpect(status().isForbidden());
        add(agent, "y-" + UUID.randomUUID() + "@kafue.test", "TICKET_AGENT").andExpect(status().isForbidden());
    }

    @Test
    void anotherCompanysStaffAreInvisibleAndUntouchable() throws Exception {
        UUID kafue = TestCompanies.create(jdbc);
        UUID other = TestCompanies.create(jdbc);
        TestUsers.TestUser kafueAdmin = new TestUsers(jdbc).inCompany(Role.COMPANY_ADMINISTRATOR, kafue);
        TestUsers.TestUser otherAgent = new TestUsers(jdbc).inCompany(Role.TICKET_AGENT, other);

        mockMvc.perform(get(BASE).with(kafueAdmin.token()))
                .andExpect(jsonPath("$[?(@.id == '%s')]".formatted(otherAgent.id())).isEmpty());
        mockMvc.perform(post(BASE + "/" + otherAgent.id() + "/removal").with(kafueAdmin.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"not ours\"}"))
                .andExpect(status().isUnprocessableContent());
        Long stillActive = jdbc.sql("SELECT count(*) FROM role_assignment WHERE user_id = :u AND revoked_at IS NULL")
                .param("u", otherAgent.id()).query(Long.class).single();
        assertThat(stillActive).isEqualTo(1);
    }

    @Test
    void theLastAdministratorKeepsTheRoleAndNobodyChangesTheirOwnAccess() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser mutale = users.inCompany(Role.COMPANY_ADMINISTRATOR, company);
        TestUsers.TestUser peter = users.inCompany(Role.OPERATIONS_MANAGER, company);

        mockMvc.perform(post(BASE + "/" + mutale.id() + "/removal").with(mutale.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"leaving\"}"))
                .andExpect(status().isUnprocessableContent());

        // Peter becomes a second administrator; then Mutale can be removed by him, but he can't remove himself.
        mockMvc.perform(post(BASE + "/" + peter.id() + "/roles").with(mutale.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"COMPANY_ADMINISTRATOR\"}"))
                .andExpect(status().isNoContent());
        mockMvc.perform(post(BASE + "/" + mutale.id() + "/removal").with(peter.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"left the company\"}"))
                .andExpect(status().isNoContent());
        mockMvc.perform(post(BASE + "/" + peter.id() + "/roles/COMPANY_ADMINISTRATOR/revocation").with(peter.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"oops\"}"))
                .andExpect(status().isUnprocessableContent());

        // Mutale's sign-in still exists (she may work elsewhere); she just has no role here.
        String status = jdbc.sql("SELECT status FROM user_account WHERE id = :id").param("id", mutale.id())
                .query(String.class).single();
        assertThat(status).isEqualTo("ACTIVE");
    }

    @Test
    void someoneWithAnExistingAccountIsReused() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers.TestUser admin = new TestUsers(jdbc).inCompany(Role.COMPANY_ADMINISTRATOR, company);
        // Grace already works for another company.
        UUID elsewhere = TestCompanies.create(jdbc);
        TestUsers.TestUser grace = new TestUsers(jdbc).inCompany(Role.TICKET_SUPERVISOR, elsewhere);
        String email = "grace-" + UUID.randomUUID() + "@kafue.test";
        identityProvider.existing(grace.subject(), email);
        jdbc.sql("UPDATE user_account SET email = :e WHERE id = :id").param("e", email).param("id", grace.id()).update();

        add(admin, email, "TICKET_SUPERVISOR")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").value(grace.id().toString()))
                .andExpect(jsonPath("$.reusedExistingAccount").value(true));
        Long companies = jdbc.sql("SELECT count(DISTINCT company_id) FROM role_assignment WHERE user_id = :u AND revoked_at IS NULL")
                .param("u", grace.id()).query(Long.class).single();
        assertThat(companies).isEqualTo(2);
    }

    @Test
    void theSetUpEmailGoesOnlyToCurrentStaffWhoHaveNotFinishedSettingUp() throws Exception {
        UUID company = TestCompanies.create(jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser admin = users.inCompany(Role.COMPANY_ADMINISTRATOR, company);
        // A new agent who hasn't chosen a password yet: the resend is allowed.
        UUID joseph = UUID.fromString(JsonPath.read(add(admin, "j-" + UUID.randomUUID() + "@kafue.test", "TICKET_AGENT")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.userId"));
        mockMvc.perform(post(BASE + "/" + joseph + "/setup-email").with(admin.token())).andExpect(status().isNoContent());

        // A former employee, now working (with a password) for another company: refused.
        TestUsers.TestUser chanda = users.inCompany(Role.TICKET_AGENT, company);
        identityProvider.existing(chanda.subject(), "c-" + UUID.randomUUID() + "@kafue.test");
        mockMvc.perform(post(BASE + "/" + chanda.id() + "/removal").with(admin.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"left\"}"))
                .andExpect(status().isNoContent());
        mockMvc.perform(post(BASE + "/" + chanda.id() + "/setup-email").with(admin.token()))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("staff-rule"));

        // A current member who has already set up their account: refused too.
        TestUsers.TestUser mwila = users.inCompany(Role.TICKET_AGENT, company);
        identityProvider.existing(mwila.subject(), "m-" + UUID.randomUUID() + "@kafue.test");
        mockMvc.perform(post(BASE + "/" + mwila.id() + "/setup-email").with(admin.token()))
                .andExpect(status().isUnprocessableContent());

        assertThat(identityProvider.setupEmailsSentTo).doesNotContain(chanda.subject(), mwila.subject());
    }

    private ResultActions add(TestUsers.TestUser as, String email, String role) throws Exception {
        return mockMvc.perform(post(BASE).with(as.token()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","firstName":"Joseph","lastName":"Phiri","roles":["%s"]}
                        """.formatted(email, role)));
    }
}
