package com.transithub.operations.internal;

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
import org.springframework.transaction.support.TransactionTemplate;

import com.transithub.operations.TestNetwork;
import com.transithub.shared.tenancy.PlatformScopeExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Integration: the nightly job keeps every company's trips 30 days ahead (AC-R2-TRP-01). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(PlatformScopeExtension.class)
class TripGenerationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private TripService trips;

    @Test
    void theNightlyJobFillsMissingTripsForEveryCompanyAndNeverDuplicates() throws Exception {
        TestNetwork kafue = TestNetwork.create(mockMvc, jdbc);
        TestNetwork mazhandu = TestNetwork.create(mockMvc, jdbc);
        for (TestNetwork net : new TestNetwork[] {kafue, mazhandu}) {
            mockMvc.perform(post("/api/v1/timetables").with(net.peter().token()).contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"routeId":"%s","departureTime":"23:59","days":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY"],
                                     "busTypeId":"%s","validFrom":"%s"}""".formatted(net.route(), net.coach(),
                                    LocalDate.now(ZoneId.of("Africa/Lusaka")))))
                    .andExpect(status().isCreated());
        }
        long kafueBefore = count(kafue.company());
        // Lose a week of Kafue's trips, as if the horizon had moved on (trips aren't deleted in real use).
        jdbc.sql("UPDATE trip SET timetable_id = NULL, status = 'CANCELLED', cancelled_at = now() WHERE company_id = :c AND service_date > current_date + 23")
                .param("c", kafue.company()).update();

        new TripGeneration(jdbc, transactions, trips).run();
        new TripGeneration(jdbc, transactions, trips).run();

        long scheduled = jdbc.sql("SELECT count(*) FROM trip WHERE company_id = :c AND status = 'SCHEDULED'")
                .param("c", kafue.company()).query(Long.class).single();
        assertThat(scheduled).isEqualTo(kafueBefore);                 // refilled, once
        assertThat(count(mazhandu.company())).isBetween(30L, 31L);    // untouched, not doubled
    }

    private long count(UUID company) {
        return jdbc.sql("SELECT count(*) FROM trip WHERE company_id = :c AND timetable_id IS NOT NULL")
                .param("c", company).query(Long.class).single();
    }
}
