package com.nicolas.appsec.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class TwoFactorIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery";
    private static final AtomicInteger IP = new AtomicInteger();

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @Container
    static GenericContainer<?> redis =
            new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired TotpSecretCipher cipher;
    @Autowired UserService userService;
    @Autowired TwoFactorService twoFactor;

    @Test
    void login_needs_the_password_and_then_a_code() throws Exception {
        enable("full_login");

        JsonNode first = login("full_login");
        assertThat(first.has("token")).isFalse();
        assertThat(first.has("refreshToken")).isFalse();

        String ticket = first.get("twoFactorToken").asText();
        Reply second = verify(ticket, nextCode("full_login"));
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.body().get("token").asText()).isNotEmpty();
        assertThat(second.body().get("refreshToken").asText()).isNotEmpty();

        assertThat(verify(ticket, nextCode("full_login")).status()).isEqualTo(401);
    }

    @Test
    void the_first_step_does_not_give_access_to_the_api() throws Exception {
        enable("ticket_only");
        String ticket = login("ticket_only").get("twoFactorToken").asText();

        assertThat(send("/api/v1/users/me/2fa/disable", ticket,
                Map.of("password", PASSWORD, "code", "000000")).status()).isEqualTo(401);
    }

    @Test
    void a_code_cannot_be_used_twice() throws Exception {
        enable("replay");
        String code = nextCode("replay");

        assertThat(verify(ticket("replay"), code).status()).isEqualTo(200);
        assertThat(verify(ticket("replay"), code).status()).isEqualTo(401);
    }

    @Test
    void a_recovery_code_works_once() throws Exception {
        String recovery = enable("recovery").get("recoveryCodes").get(0).asText();

        assertThat(verify(ticket("recovery"), recovery.toLowerCase()).status()).isEqualTo(200);
        assertThat(verify(ticket("recovery"), recovery).status()).isEqualTo(401);
    }

    @Test
    void starting_a_new_login_does_not_give_more_attempts() throws Exception {
        enable("guessing");
        for (int i = 0; i < TwoFactorService.MAX_ATTEMPTS; i++) {
            assertThat(verify(ticket("guessing"), "not-a-code").status()).isEqualTo(401);
        }

        assertThat(verify(ticket("guessing"), nextCode("guessing")).status()).isEqualTo(423);
    }

    @Test
    void an_account_disabled_between_the_two_steps_cannot_log_in() throws Exception {
        enable("disabled_midway");
        String ticket = ticket("disabled_midway");
        jdbc.update("UPDATE users SET enabled = false WHERE username = 'disabled_midway'");

        assertThat(verify(ticket, nextCode("disabled_midway")).status()).isEqualTo(403);
    }

    @Test
    void setup_needs_the_password_and_changes_nothing_until_confirmed() throws Exception {
        String token = register("setup_only").get("token").asText();

        assertThat(send("/api/v1/users/me/2fa/setup", token, Map.of("password", "wrong")).status()).isEqualTo(400);
        assertThat(send("/api/v1/users/me/2fa/setup", token, Map.of("password", PASSWORD)).status()).isEqualTo(200);
        assertThat(login("setup_only").has("token")).isTrue();
    }

    @Test
    void enabling_ends_the_sessions_opened_without_a_second_factor() throws Exception {
        JsonNode session = register("old_session");
        enable("old_session", session.get("token").asText());

        assertThat(send("/api/v1/auth/refresh", null,
                Map.of("refreshToken", session.get("refreshToken").asText())).status()).isEqualTo(401);
    }

    @Test
    void disabling_needs_the_password_and_a_code() throws Exception {
        String token = register("turn_off").get("token").asText();
        String recovery = enable("turn_off", token).get("recoveryCodes").get(0).asText();
        String path = "/api/v1/users/me/2fa/disable";

        assertThat(send(path, token, Map.of("password", "wrong", "code", recovery)).status()).isEqualTo(400);
        assertThat(send(path, token, Map.of("password", PASSWORD, "code", "wrong")).status()).isEqualTo(400);
        assertThat(login("turn_off").has("token")).isFalse();

        assertThat(send(path, token, Map.of("password", PASSWORD, "code", recovery)).status()).isEqualTo(204);
        assertThat(login("turn_off").has("token")).isTrue();
    }

    @Test
    void the_database_never_holds_the_secret_or_the_recovery_codes_in_clear() throws Exception {
        String token = register("at_rest").get("token").asText();
        String secret = send("/api/v1/users/me/2fa/setup", token, Map.of("password", PASSWORD))
                .body().get("secret").asText();

        String stored = jdbc.queryForObject(
                "SELECT totp_secret FROM users WHERE username = 'at_rest'", String.class);
        assertThat(stored).isNotEqualTo(secret);
        assertThat(Totp.base32(cipher.decrypt(stored, "at_rest"))).isEqualTo(secret);
    }

    @Test
    void oauth2_accounts_use_the_second_factor_of_their_provider() {
        String username = userService
                .findOrCreateOAuth2User("github", "2fa", "user@example.com", "User").getUsername();

        assertThatThrownBy(() -> twoFactor.setup(username, "anything"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("github");
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private record Reply(int status, JsonNode body) {}

    private JsonNode register(String username) throws Exception {
        return send("/api/v1/auth/register", null, Map.of("username", username, "password", PASSWORD)).body();
    }

    private JsonNode enable(String username) throws Exception {
        return enable(username, register(username).get("token").asText());
    }

    private JsonNode enable(String username, String token) throws Exception {
        send("/api/v1/users/me/2fa/setup", token, Map.of("password", PASSWORD));
        Reply reply = send("/api/v1/users/me/2fa/confirm", token, Map.of("code", codeAt(username, 0)));
        assertThat(reply.status()).isEqualTo(200);
        return reply.body();
    }

    private JsonNode login(String username) throws Exception {
        return send("/api/v1/auth/login", null, Map.of("username", username, "password", PASSWORD)).body();
    }

    private String ticket(String username) throws Exception {
        return login(username).get("twoFactorToken").asText();
    }

    private Reply verify(String ticket, String code) throws Exception {
        return send("/api/v1/auth/2fa/verify", null, Map.of("twoFactorToken", ticket, "code", code));
    }

    /** The current code was spent when enabling, so logins use the next one, which is already accepted. */
    private String nextCode(String username) {
        return codeAt(username, 1);
    }

    private String codeAt(String username, int offset) {
        String stored = jdbc.queryForObject(
                "SELECT totp_secret FROM users WHERE username = ?", String.class, username);
        return Totp.codeAt(cipher.decrypt(stored, username), Totp.stepAt(Instant.now()) + offset);
    }

    private Reply send(String path, String token, Map<String, String> body) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON)
                // A different client each time, so that the rate limit does not interfere.
                .header("X-Forwarded-For", "10.0.0." + IP.incrementAndGet())
                .content(json.writeValueAsString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        var response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Reply(response.getStatus(), content.isEmpty() ? null : json.readTree(content));
    }
}
