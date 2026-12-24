package com.nicolas.appsec.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class SessionRevocationIntegrationTest {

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
    void logout_revokes_the_refresh_token() throws Exception {
        JsonNode session = register("logout_user");

        mvc.perform(post("/api/v1/auth/logout").header("Authorization", bearer(session)))
                .andExpect(status().isNoContent());

        expectRefreshRejected(session);
    }

    @Test
    void logout_with_an_expired_access_token_still_revokes_the_refresh_token() throws Exception {
        JsonNode session = register("expired_user");

        mvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer no-longer-valid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refreshBody(session)))
                .andExpect(status().isNoContent());

        expectRefreshRejected(session);
    }

    @Test
    void password_change_revokes_the_refresh_token() throws Exception {
        JsonNode session = register("password_user");

        mvc.perform(patch("/api/v1/users/me/password")
                        .header("Authorization", bearer(session))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(
                                new ChangePasswordRequest("password1", "password2", "password2"))))
                .andExpect(status().isNoContent());

        expectRefreshRejected(session);
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new LoginRequest("password_user", "password2"))))
                .andExpect(status().isOk());
    }

    private JsonNode register(String username) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new RegisterRequest(username, "password1"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private void expectRefreshRejected(JsonNode session) throws Exception {
        mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refreshBody(session)))
                .andExpect(status().isUnauthorized());
    }

    private String refreshBody(JsonNode session) throws Exception {
        return json.writeValueAsString(Map.of("refreshToken", session.get("refreshToken").asText()));
    }

    private static String bearer(JsonNode session) {
        return "Bearer " + session.get("token").asText();
    }
}
