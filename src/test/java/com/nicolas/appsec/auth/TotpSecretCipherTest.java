package com.nicolas.appsec.auth;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TotpSecretCipherTest {

    private static final byte[] SECRET = {1, 2, 3, 4, 5};
    private final TotpSecretCipher cipher = new TotpSecretCipher(Base64.getEncoder().encodeToString(new byte[32]));

    @Test
    void decrypts_what_it_encrypted_and_never_repeats_the_result() {
        String first = cipher.encrypt(SECRET, "alice");

        assertThat(cipher.decrypt(first, "alice")).isEqualTo(SECRET);
        assertThat(cipher.encrypt(SECRET, "alice")).isNotEqualTo(first);
    }

    @Test
    void a_secret_does_not_work_for_another_user() {
        String stored = cipher.encrypt(SECRET, "alice");

        assertThatThrownBy(() -> cipher.decrypt(stored, "bob")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void without_a_key_the_feature_is_unavailable() {
        assertThatThrownBy(() -> new TotpSecretCipher("").encrypt(SECRET, "alice"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void a_short_key_is_rejected_at_startup() {
        assertThatThrownBy(() -> new TotpSecretCipher("c2hvcnQ=")).isInstanceOf(IllegalStateException.class);
    }
}
