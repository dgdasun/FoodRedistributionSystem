package com.foodshare.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

@Service
public class BrevoEmailService {
    private static final String SEND_URL = "https://api.brevo.com/v3/smtp/email";

    private final RestTemplate restTemplate;
    private final String apiKey;
    private final String fromEmail;

    public BrevoEmailService(RestTemplate restTemplate,
                             @Value("${BREVO_API_KEY:}") String apiKey,
                             @Value("${BREVO_FROM_EMAIL:}") String fromEmail) {
        this.restTemplate = restTemplate;
        this.apiKey = apiKey;
        this.fromEmail = fromEmail;
    }

    boolean isConfigured() {
        return !apiKey.isBlank() && !fromEmail.isBlank();
    }

    public void sendVerificationEmail(String recipient, String verificationUrl) {
        send(recipient, "Verify your Zero Waste email", "Confirm your Zero Waste email address: " + verificationUrl
                + "\n\nThis link expires in 30 minutes. If you did not sign up, ignore this email.");
    }

    public void sendSignupCode(String recipient, String code) {
        send(recipient, "Your Zero Waste signup code", "Your Zero Waste signup code is " + code
                + ".\n\nEnter it on the registration screen within 10 minutes. If you did not request a code, ignore this email.");
    }

    private void send(String recipient, String subject, String text) {
        if (!isConfigured()) {
            throw new IllegalStateException("Set BREVO_API_KEY and BREVO_FROM_EMAIL before sending email");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("api-key", apiKey);

        Map<String, Object> body = Map.of(
                "sender", Map.of("name", "Zero Waste", "email", fromEmail),
                "to", List.of(Map.of("email", recipient)),
                "subject", subject,
                "textContent", text
        );
        restTemplate.postForEntity(SEND_URL, new HttpEntity<>(body, headers), Void.class);
    }
}
