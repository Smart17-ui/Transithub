package com.transithub.operations;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.transithub.identity.Role;
import com.transithub.identity.TestUsers;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Release 4 step 3: a photo of each driver and conductor. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class CrewPhotoIntegrationTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3, 4};
    private static final byte[] PDF = {'%', 'P', 'D', 'F', '-', '1', '.', '4'};

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void aManagerGivesTheCrewPhotosAndTheCompanySeesThem() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser moses = users.inCompany(Role.CONDUCTOR, net.company());
        TestUsers.TestUser agent = users.inCompany(Role.TICKET_AGENT, net.company());

        upload(net.peter(), net.driver(), PNG).andExpect(status().isOk()).andExpect(jsonPath("$.personId").value(net.driver().toString()));
        upload(net.peter(), moses.id(), PNG).andExpect(status().isOk());

        // Anyone in the company who sees trips sees the photos, as pictures that are never run.
        mockMvc.perform(get("/api/v1/crew/photos").with(agent.token()))
                .andExpect(jsonPath("$[*].personId", hasItem(net.driver().toString())))
                .andExpect(jsonPath("$[*].personId", hasItem(moses.id().toString())));
        mockMvc.perform(get("/api/v1/crew/" + net.driver() + "/photo").with(agent.token()))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(PNG));

        // Removed: no photo any more.
        mockMvc.perform(delete("/api/v1/crew/" + net.driver() + "/photo").with(net.peter().token())).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/crew/" + net.driver() + "/photo").with(agent.token())).andExpect(status().isNotFound());
    }

    @Test
    void onlyPicturesOfTheCompanysOwnCrewAreTaken() throws Exception {
        TestNetwork net = TestNetwork.create(mockMvc, jdbc);
        TestUsers users = new TestUsers(jdbc);
        TestUsers.TestUser agent = users.inCompany(Role.TICKET_AGENT, net.company());

        upload(net.peter(), net.driver(), PDF).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value("A photo must be a JPEG or PNG picture."));
        upload(net.peter(), agent.id(), PNG).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.detail").value("This person is not one of your drivers or conductors."));
        upload(agent, net.driver(), PNG).andExpect(status().isForbidden());

        // Another company can't touch or see this company's crew.
        TestNetwork other = TestNetwork.create(mockMvc, jdbc);
        upload(other.peter(), net.driver(), PNG).andExpect(status().isUnprocessableContent());
        upload(net.peter(), net.driver(), PNG).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/crew/" + net.driver() + "/photo").with(other.peter().token())).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/crew/photos").with(other.peter().token()))
                .andExpect(jsonPath("$[*].personId", not(hasItem(net.driver().toString()))));
    }

    private ResultActions upload(TestUsers.TestUser who, UUID personId, byte[] bytes) throws Exception {
        return mockMvc.perform(multipart("/api/v1/crew/" + personId + "/photo")
                .file(new MockMultipartFile("file", "photo.png", "image/png", bytes))
                .with(r -> { r.setMethod("PUT"); return r; })
                .with(who.token()));
    }
}
