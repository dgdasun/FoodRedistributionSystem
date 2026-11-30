package com.foodshare.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.annotation.Id;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

import static com.foodshare.service.EmailVerificationService.hash;

@Service
public class SignupEmailVerificationService {
    private static final Logger log = LoggerFactory.getLogger(SignupEmailVerificationService.class);
    private static final Duration CODE_LIFETIME = Duration.ofMinutes(10);
    private static final Duration PROOF_LIFETIME = Duration.ofMinutes(30);
    private static final Duration RESEND_INTERVAL = Duration.ofMinutes(1);
    private static final int ATTEMPTS = 5;

    private final MongoTemplate mongo;
    private final BrevoEmailService brevo;
    private final EmailVerificationService emailVerification;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom random = new SecureRandom();
    private boolean expiryIndexReady;

    public SignupEmailVerificationService(MongoTemplate mongo, BrevoEmailService brevo,
                                          EmailVerificationService emailVerification, PasswordEncoder passwordEncoder) {
        this.mongo = mongo;
        this.brevo = brevo;
        this.emailVerification = emailVerification;
        this.passwordEncoder = passwordEncoder;
    }

    public boolean isRequired() {
        return emailVerification.isEnabled();
    }

    public String sendCode(String email) {
        if (!isRequired() || !brevo.isConfigured()) {
            throw new EmailVerificationService.UnavailableException();
        }
        ensureExpiryIndex();
        String challengeId = UUID.randomUUID().toString();
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        Instant now = Instant.now();
        Query ready = byEmail(email).addCriteria(Criteria.where("requestedAt").lte(now.minus(RESEND_INTERVAL)));
        Update challenge = new Update().set("challengeId", challengeId).set("codeHash", passwordEncoder.encode(code))
                .set("codeExpiresAt", now.plus(CODE_LIFETIME)).set("requestedAt", now)
                .set("attemptsRemaining", ATTEMPTS).max("deleteAfter", now.plus(CODE_LIFETIME));
        try {
            // An upsert for an email inside the cooldown conflicts with the existing _id.
            mongo.upsert(ready, challenge, SignupVerification.class);
        } catch (DuplicateKeyException e) {
            throw new ResendTooSoonException();
        }

        try {
            brevo.sendSignupCode(email.trim(), code);
        } catch (RestClientResponseException e) {
            log.warn("Brevo rejected a signup code with HTTP {}", e.getStatusCode().value());
            throw new EmailVerificationService.UnavailableException();
        } catch (RestClientException e) {
            log.warn("Could not reach Brevo to send a signup code");
            throw new EmailVerificationService.UnavailableException();
        }
        return challengeId;
    }

    public String verifyCode(String email, String challengeId, String code) {
        Instant now = Instant.now();
        Query current = activeChallenge(email, challengeId, now);
        Query attempt = Query.of(current).addCriteria(Criteria.where("attemptsRemaining").gt(0));
        SignupVerification signup = mongo.findAndModify(attempt, new Update().inc("attemptsRemaining", -1),
                SignupVerification.class);
        if (signup == null || !passwordEncoder.matches(code, signup.codeHash())) {
            throw invalidCode();
        }

        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant proofExpiresAt = now.plus(PROOF_LIFETIME);
        Update verified = new Update().set("proofHash", hash(token)).set("proofExpiresAt", proofExpiresAt)
                .max("deleteAfter", proofExpiresAt).unset("challengeId").unset("codeHash")
                .unset("codeExpiresAt").unset("attemptsRemaining").unset("claimedAt");
        if (mongo.updateFirst(current, verified, SignupVerification.class).getModifiedCount() == 0) {
            throw invalidCode();
        }
        return token;
    }

    Claim claim(String email, String token) {
        if (!isRequired()) {
            return null;
        }
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            throw new ProofRequiredException();
        }
        String proofHash = hash(token);
        Instant now = Instant.now();
        Query usable = byEmail(email).addCriteria(Criteria.where("proofHash").is(proofHash)
                .and("proofExpiresAt").gt(now).and("claimedAt").isNull());
        if (mongo.updateFirst(usable, new Update().set("claimedAt", now), SignupVerification.class).getModifiedCount() == 0) {
            throw new ProofRequiredException();
        }
        return new Claim(email, proofHash);
    }

    void release(Claim claim) {
        if (claim == null) {
            return;
        }
        try {
            Query claimed = byEmail(claim.email()).addCriteria(Criteria.where("proofHash").is(claim.proofHash()));
            mongo.updateFirst(claimed, new Update().unset("claimedAt"), SignupVerification.class);
        } catch (DataAccessException e) {
            log.warn("Could not release a signup verification after an account write failed");
        }
    }

    private synchronized void ensureExpiryIndex() {
        if (!expiryIndexReady) {
            mongo.indexOps(SignupVerification.class).ensureIndex(new Index().on("deleteAfter", Sort.Direction.ASC)
                    .expire(Duration.ZERO));
            expiryIndexReady = true;
        }
    }

    private Query activeChallenge(String email, String challengeId, Instant now) {
        return byEmail(email).addCriteria(Criteria.where("challengeId").is(challengeId).and("codeExpiresAt").gt(now))
                .addCriteria(new Criteria().orOperator(Criteria.where("claimedAt").isNull(),
                        Criteria.where("proofExpiresAt").lte(now)));
    }

    private Query byEmail(String email) {
        return Query.query(Criteria.where("id").is(hash(email.trim().toLowerCase(Locale.ROOT))));
    }

    private IllegalArgumentException invalidCode() {
        return new IllegalArgumentException("This code is incorrect, expired, or out of attempts. Try again or request a new code.");
    }

    @Document("signup_email_verifications")
    record SignupVerification(@Id String id, String codeHash) {}

    record Claim(String email, String proofHash) {}

    public static class ResendTooSoonException extends RuntimeException {}
    public static class ProofRequiredException extends RuntimeException {}
}
