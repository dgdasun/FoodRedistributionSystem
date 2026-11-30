package com.foodshare.service;

import com.foodshare.model.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

@Service
public class EmailVerificationService {
    private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);
    private static final Duration LINK_LIFETIME = Duration.ofMinutes(30);
    private static final Duration RESEND_INTERVAL = Duration.ofMinutes(1);
    private static final Pattern TOKEN_FORMAT = Pattern.compile("[a-f0-9]{24}\\.[A-Za-z0-9_-]{43}");
    private static final String INVALID_LINK = "This verification link is invalid or expired. Sign in to request a new link.";
    private final SecureRandom random = new SecureRandom();
    private final MongoTemplate mongo;
    private final BrevoEmailService brevo;
    private final boolean enabled;
    private final String publicUrl;
    private final boolean readyToSend;

    public EmailVerificationService(MongoTemplate mongo, BrevoEmailService brevo,
                                    @Value("${BREVO_EMAIL_VERIFICATION_ENABLED:true}") boolean enabled,
                                    @Value("${APP_PUBLIC_URL:http://localhost:5173}") String publicUrl) {
        this.mongo = mongo;
        this.brevo = brevo;
        this.enabled = enabled;
        this.publicUrl = publicUrl.trim().replaceFirst("/+$", "");
        this.readyToSend = enabled && checkConfiguration();
    }

    private boolean checkConfiguration() {
        if (!brevo.isConfigured()) {
            log.warn("Email verification requires BREVO_API_KEY and BREVO_FROM_EMAIL before new users can register");
            return false;
        }
        try {
            URI origin = URI.create(this.publicUrl);
            if (origin.getHost() != null && ("https".equals(origin.getScheme()) || "http".equals(origin.getScheme()))
                    && origin.getPath().isEmpty() && origin.getRawQuery() == null && origin.getRawFragment() == null
                    && origin.getUserInfo() == null) {
                return true;
            }
        } catch (IllegalArgumentException ignored) {
            // Report the invalid setting without logging its contents.
        }
        log.warn("APP_PUBLIC_URL must be the website origin before links can be resent to pending accounts");
        return false;
    }

    boolean isEnabled() {
        return enabled;
    }

    public boolean isPending(User user) {
        return user.isEmailVerificationRequired() && !mongo.exists(
                Query.query(Criteria.where("id").is(user.getId()).and("verifiedAt").ne(null)),
                Verification.class);
    }

    private Challenge createChallenge(String userId, Instant now) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = userId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new Challenge(token, new Verification(userId, hash(token), now.plus(LINK_LIFETIME), now, null));
    }

    private boolean send(String email, Challenge challenge) {
        try {
            brevo.sendVerificationEmail(email, publicUrl + "/verify-email#token=" + challenge.token());
            return true;
        } catch (RestClientResponseException e) {
            log.warn("Brevo rejected the verification email with HTTP {}", e.getStatusCode().value());
        } catch (RestClientException e) {
            log.warn("Could not reach Brevo to send a verification email");
        }
        return false;
    }

    public void confirm(String token) {
        if (token == null || !TOKEN_FORMAT.matcher(token).matches()) {
            throw new IllegalArgumentException(INVALID_LINK);
        }
        Instant now = Instant.now();
        Query pending = Query.query(Criteria.where("id").is(token.substring(0, 24))
                .and("tokenHash").is(hash(token)).and("expiresAt").gt(now).and("verifiedAt").isNull());
        Update confirmed = new Update().set("verifiedAt", now).unset("tokenHash").unset("expiresAt");
        if (mongo.updateFirst(pending, confirmed, Verification.class).getModifiedCount() == 0) {
            throw new IllegalArgumentException(INVALID_LINK);
        }
    }

    public ResendResult resend(User user) {
        if (!isPending(user)) {
            return ResendResult.NOT_PENDING;
        }
        if (!readyToSend) {
            return ResendResult.UNAVAILABLE;
        }
        Instant now = Instant.now();
        Challenge challenge = createChallenge(user.getId(), now);
        Query pending = Query.query(Criteria.where("id").is(user.getId())
                .and("requestedAt").lte(now.minus(RESEND_INTERVAL)).and("verifiedAt").isNull());
        Update replace = new Update().set("tokenHash", challenge.details().tokenHash())
                .set("expiresAt", challenge.details().expiresAt()).set("requestedAt", now);
        if (mongo.updateFirst(pending, replace, Verification.class).getModifiedCount() == 0) {
            return ResendResult.WAIT;
        }
        return send(user.getEmail(), challenge) ? ResendResult.SENT : ResendResult.UNAVAILABLE;
    }

    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    record Challenge(String token, Verification details) {}

    @Document("email_verifications")
    record Verification(@Id String id, String tokenHash, Instant expiresAt, Instant requestedAt, Instant verifiedAt) {}

    public enum ResendResult { SENT, WAIT, NOT_PENDING, UNAVAILABLE }

    public static class UnavailableException extends RuntimeException {}
}
