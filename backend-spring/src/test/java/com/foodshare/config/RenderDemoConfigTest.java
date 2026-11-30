package com.foodshare.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class RenderDemoConfigTest {
    private static final String PASSWORD = "test-password-for-demo";
    private final OncePerRequestFilter access = new RenderDemoConfig().renderDemoAccess(PASSWORD).getFilter();

    @Test
    void challengesBothTheWebsiteAndTheApi() throws Exception {
        for (String path : new String[]{"/", "/api/admin/users"}) {
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            access.doFilter(new MockHttpServletRequest("GET", path), response, chain);

            assertEquals(401, response.getStatus());
            assertTrue(response.getHeader("WWW-Authenticate").startsWith("Basic "));
            assertNull(chain.getRequest());
        }
    }

    @Test
    void allowsValidCredentialsAndPublicHealthChecks() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/admin/users");
        String encoded = Base64.getEncoder().encodeToString(("demo:" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        request.addHeader("Authorization", "Basic " + encoded);
        var authorized = new MockFilterChain();
        access.doFilter(request, new MockHttpServletResponse(), authorized);
        assertSame(request, authorized.getRequest());

        var health = new MockHttpServletRequest("GET", "/api/health");
        var healthChain = new MockFilterChain();
        access.doFilter(health, new MockHttpServletResponse(), healthChain);
        assertSame(health, healthChain.getRequest());
    }

}
