package com.nicolas.appsec.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class TotpTest {

    private static final byte[] SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    /** Test vectors from RFC 6238, appendix B (last 6 digits of the SHA-1 column). */
    @ParameterizedTest
    @CsvSource({"59,287082", "1111111109,081804", "1111111111,050471", "1234567890,005924",
            "2000000000,279037", "20000000000,353130"})
    void matches_the_rfc_test_vectors(long epochSecond, String code) {
        assertThat(Totp.codeAt(SECRET, Totp.stepAt(Instant.ofEpochSecond(epochSecond)))).isEqualTo(code);
    }

    @Test
    void accepts_one_step_of_clock_difference_and_no_more() {
        Instant now = Instant.ofEpochSecond(1_234_567_890);
        long step = Totp.stepAt(now);

        for (long offset = -1; offset <= 1; offset++) {
            assertThat(Totp.matchingStep(SECRET, Totp.codeAt(SECRET, step + offset), now)).hasValue(step + offset);
        }
        assertThat(Totp.matchingStep(SECRET, Totp.codeAt(SECRET, step - 2), now)).isEmpty();
        assertThat(Totp.matchingStep(SECRET, Totp.codeAt(SECRET, step + 2), now)).isEmpty();
    }

    /** Test vectors from RFC 4648, section 10, without padding. */
    @ParameterizedTest
    @CsvSource({"f,MY", "fo,MZXQ", "foo,MZXW6", "foob,MZXW6YQ", "fooba,MZXW6YTB", "foobar,MZXW6YTBOI"})
    void encodes_base32(String input, String expected) {
        assertThat(Totp.base32(input.getBytes(StandardCharsets.US_ASCII))).isEqualTo(expected);
    }
}
