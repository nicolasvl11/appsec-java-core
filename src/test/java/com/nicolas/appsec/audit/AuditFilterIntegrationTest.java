package com.nicolas.appsec.audit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Runs the filters on a real PostgreSQL: the query depends on how it handles missing filters. */
@SpringBootTest
@AutoConfigureMockMvc
@WithMockUser(username = "auditor", roles = "ADMIN")
@Testcontainers(disabledWithoutDocker = true)
class AuditFilterIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void pgProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired AuditEventRepository repo;

    @BeforeEach
    void setUp() {
        repo.deleteAll();
        save("alice", "test_login", "/door/front");
        save("bob", "test_login", "/door/back");
        save("bob", "test_logout", null);
    }

    @Test
    void filters_by_actor_ignoring_case() throws Exception {
        expectActors("actor", "ALI", "alice");
    }

    @Test
    void filters_by_action() throws Exception {
        expectActors("action", "test_logout", "bob");
    }

    @Test
    void filters_by_target() throws Exception {
        expectActors("target", "front", "alice");
    }

    @Test
    void combines_filters() throws Exception {
        mvc.perform(get("/api/v1/audit-events/recent")
                        .param("actor", "bob").param("action", "test_login"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].target", contains("/door/back")));
    }

    private void expectActors(String filter, String value, String... actors) throws Exception {
        mvc.perform(get("/api/v1/audit-events/recent").param(filter, value))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].actor", contains(actors)));
    }

    private void save(String actor, String action, String target) {
        AuditEvent event = new AuditEvent();
        event.setEventTime(Instant.now());
        event.setActor(actor);
        event.setAction(action);
        event.setTarget(target);
        repo.save(event);
    }
}
