package com.nicolas.appsec.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class BreachedPasswordServiceTest {

    // SHA-1("password") = 5BAA6 1E4C9B93F3F0682250B6CF8331B7EE68FD8
    private static final String URL = "https://api.pwnedpasswords.com/range/5BAA6";
    private static final String SUFFIX = "1E4C9B93F3F0682250B6CF8331B7EE68FD8";

    private MockRestServiceServer server;
    private BreachedPasswordService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        service = new BreachedPasswordService(builder, true);
    }

    @Test
    void rejects_a_breached_password_sending_only_the_hash_prefix() {
        respond("0018A45C4D1DEF81644B54AB7F969B88D65:3\r\n" + SUFFIX + ":10434004\r\n");

        assertThatThrownBy(() -> service.rejectIfBreached("password"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode())
                                .isEqualTo(HttpStatus.BAD_REQUEST));
        server.verify();
    }

    @Test
    void accepts_a_password_that_is_not_listed() {
        respond("0018A45C4D1DEF81644B54AB7F969B88D65:3\r\n");
        assertAccepted();
    }

    @Test
    void ignores_padding_lines() {
        respond(SUFFIX + ":0\r\n");
        assertAccepted();
    }

    @Test
    void accepts_the_password_when_the_service_fails() {
        server.expect(requestTo(URL)).andRespond(withServerError());
        assertAccepted();
    }

    @Test
    void accepts_the_password_when_the_service_is_unreachable() {
        server.expect(requestTo(URL)).andRespond(withException(new IOException("timeout")));
        assertAccepted();
    }

    @Test
    void sends_nothing_when_disabled() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer unused = MockRestServiceServer.bindTo(builder).build();
        assertThatCode(() -> new BreachedPasswordService(builder, false).rejectIfBreached("password"))
                .doesNotThrowAnyException();
        unused.verify();
    }

    private void respond(String body) {
        server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.TEXT_PLAIN));
    }

    private void assertAccepted() {
        assertThatCode(() -> service.rejectIfBreached("password")).doesNotThrowAnyException();
        server.verify();
    }
}
