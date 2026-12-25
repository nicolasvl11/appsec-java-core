package com.nicolas.appsec.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class SessionIntegrationTest {

    private static final String SESSIONS = "/api/v1/users/me/sessions";
    private static final String PASSWORD = "correct-horse-battery";

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void pgProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void lists_the_device_and_address_of_each_session() throws Exception {
        JsonNode laptop = open("register", "devices", "Laptop", "10.1.0.1");
        open("login", "devices", "Phone", "10.1.0.2");

        JsonNode sessions = sessions(laptop);
        assertThat(sessions).hasSize(2);
        assertThat(sessions.get(0).get("userAgent").asText()).isEqualTo("Phone");
        assertThat(sessions.get(0).get("ip").asText()).isEqualTo("10.1.0.2");
        assertThat(sessions.get(1).get("userAgent").asText()).isEqualTo("Laptop");
        assertThat(sessions.toString()).doesNotContain(laptop.get("refreshToken").asText()).doesNotContain("oken");
    }

    @Test
    void a_session_keeps_its_id_when_the_token_rotates() throws Exception {
        JsonNode session = open("register", "rotating", "Old browser", "10.1.0.3");
        JsonNode before = sessions(session).get(0);

        JsonNode renewed = json.readTree(refresh(session, "New browser").getContentAsString());

        JsonNode after = sessions(renewed);
        assertThat(after).hasSize(1);
        assertThat(after.get(0).get("id")).isEqualTo(before.get("id"));
        assertThat(after.get(0).get("startedAt")).isEqualTo(before.get("startedAt"));
        assertThat(after.get(0).get("userAgent").asText()).isEqualTo("New browser");
        assertThat(refresh(session, "Old browser").getStatus()).isEqualTo(401);
    }

    @Test
    void closing_a_session_leaves_the_others_open() throws Exception {
        JsonNode laptop = open("register", "closing", "Laptop", "10.1.0.4");
        JsonNode phone = open("login", "closing", "Phone", "10.1.0.5");
        String phoneId = sessions(laptop).get(0).get("id").asText();

        assertThat(close(laptop, phoneId)).isEqualTo(204);

        assertThat(sessions(laptop)).hasSize(1);
        assertThat(refresh(phone, "Phone").getStatus()).isEqualTo(401);
        assertThat(refresh(laptop, "Laptop").getStatus()).isEqualTo(200);
        assertThat(close(laptop, phoneId)).isEqualTo(404);
    }

    @Test
    void a_user_cannot_see_or_close_the_sessions_of_another() throws Exception {
        JsonNode victim = open("register", "victim", "Laptop", "10.1.0.6");
        JsonNode other = open("register", "other_user", "Laptop", "10.1.0.7");
        String victimId = sessions(victim).get(0).get("id").asText();

        assertThat(sessions(other).toString()).doesNotContain(victimId);
        assertThat(close(other, victimId)).isEqualTo(404);
        assertThat(refresh(victim, "Laptop").getStatus()).isEqualTo(200);
    }

    @Test
    void a_very_long_user_agent_does_not_break_the_login() throws Exception {
        JsonNode session = open("register", "long_agent", "x".repeat(2000), "10.1.0.8");

        assertThat(sessions(session).get(0).get("userAgent").asText()).hasSize(255);
    }

    @Test
    void needs_a_login_and_a_valid_id() throws Exception {
        assertThat(mvc.perform(get(SESSIONS)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(delete(SESSIONS + "/" + UUID.randomUUID()))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        JsonNode session = open("register", "bad_id", "Laptop", "10.1.0.9");
        assertThat(close(session, "not-an-id")).isEqualTo(400);
    }

    private JsonNode open(String action, String username, String device, String ip) throws Exception {
        MockHttpServletResponse response = send(post("/api/v1/auth/" + action)
                .header("User-Agent", device)
                .header("X-Forwarded-For", ip)
                .content(json.writeValueAsString(Map.of("username", username, "password", PASSWORD))));
        return json.readTree(response.getContentAsString());
    }

    private MockHttpServletResponse refresh(JsonNode session, String device) throws Exception {
        return send(post("/api/v1/auth/refresh")
                .header("User-Agent", device)
                .header("X-Forwarded-For", "10.2.0." + Math.floorMod(session.hashCode(), 250))
                .content(json.writeValueAsString(Map.of("refreshToken", session.get("refreshToken").asText()))));
    }

    private JsonNode sessions(JsonNode session) throws Exception {
        return json.readTree(send(as(session, get(SESSIONS))).getContentAsString());
    }

    private int close(JsonNode session, String id) throws Exception {
        return send(as(session, delete(SESSIONS + "/" + id))).getStatus();
    }

    private static MockHttpServletRequestBuilder as(JsonNode session, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + session.get("token").asText());
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
    }
}
