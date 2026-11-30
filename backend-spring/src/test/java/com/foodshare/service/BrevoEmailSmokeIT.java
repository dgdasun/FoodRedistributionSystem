package com.foodshare.service;

import com.foodshare.config.RestClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;

import static org.junit.jupiter.api.Assertions.assertFalse;

class BrevoEmailSmokeIT {
    @Test
    void sendsOneEmailToTheConfiguredTestInbox() {
        var client = new RestClientConfig().restTemplate(new RestTemplateBuilder());
        var sender = new BrevoEmailService(client, requireEnv("BREVO_API_KEY"), requireEnv("BREVO_FROM_EMAIL"));
        sender.sendSignupCode(requireEnv("BREVO_TEST_TO"), "123456");
    }

    private String requireEnv(String name) {
        String value = System.getenv(name);
        assertFalse(value == null || value.isBlank(), "Set " + name + " before running the live email test");
        return value;
    }
}
