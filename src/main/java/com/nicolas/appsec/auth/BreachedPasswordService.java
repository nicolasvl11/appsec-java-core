package com.nicolas.appsec.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * Rejects passwords found in public data breaches, using the Have I Been Pwned range API.
 *
 * <p>Neither the password nor its full hash leaves the application: only the first 5 characters of
 * its SHA-1 are sent. The service answers with every known hash that starts with them, and the
 * comparison happens here.
 */
@Service
public class BreachedPasswordService {

    private static final Logger log = LoggerFactory.getLogger(BreachedPasswordService.class);
    private static final String API = "https://api.pwnedpasswords.com/range/";
    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final RestClient client;
    private final boolean enabled;

    @Autowired
    public BreachedPasswordService(@Value("${app.password.breach-check:true}") boolean enabled) {
        this(RestClient.builder().requestFactory(requestFactory()), enabled);
    }

    BreachedPasswordService(RestClient.Builder builder, boolean enabled) {
        // Padding hides from the network how many hashes match the prefix.
        this.client = builder.defaultHeader("Add-Padding", "true").build();
        this.enabled = enabled;
    }

    /** Throws a 400 if the password is known to be breached. Lets it through if the service is down. */
    public void rejectIfBreached(String password) {
        if (enabled && isBreached(sha1(password))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This password has appeared in a data breach. Please choose a different one.");
        }
    }

    private boolean isBreached(String hash) {
        String body;
        try {
            body = client.get().uri(API + hash.substring(0, 5)).retrieve().body(String.class);
        } catch (RestClientException e) {
            log.warn("Breached password check skipped: {}", e.getClass().getSimpleName());
            return false;
        }
        String suffix = hash.substring(5);
        // Each line is SUFFIX:COUNT. Padding lines have a count of 0.
        return body != null && body.lines()
                .anyMatch(line -> line.startsWith(suffix + ":") && !line.endsWith(":0"));
    }

    private static SimpleClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(TIMEOUT);
        factory.setReadTimeout(TIMEOUT);
        return factory;
    }

    private static String sha1(String input) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-1")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 not available", e);
        }
    }
}
