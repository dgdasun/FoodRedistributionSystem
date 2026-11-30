package com.foodshare.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.io.Resource;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

@Configuration(proxyBeanMethods = false)
@Profile("render-demo")
public class RenderDemoConfig implements WebMvcConfigurer {
    @Bean
    FilterRegistrationBean<OncePerRequestFilter> renderDemoAccess(
            @Value("${DEMO_ACCESS_PASSWORD}") String password) {
        if (password.length() < 16 || password.isBlank()) {
            throw new IllegalArgumentException("DEMO_ACCESS_PASSWORD requires at least 16 characters");
        }
        byte[] expected = Base64.getEncoder().encode(("demo:" + password).getBytes(StandardCharsets.UTF_8));
        OncePerRequestFilter filter = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                if ("GET".equals(request.getMethod()) && "/api/health".equals(request.getRequestURI())) {
                    chain.doFilter(request, response);
                    return;
                }
                response.setHeader("Cache-Control", "private, no-store");
                String credentials = request.getHeader("Authorization");
                if (credentials == null || !credentials.regionMatches(true, 0, "Basic ", 0, 6)
                        || !MessageDigest.isEqual(expected, credentials.substring(6).getBytes(StandardCharsets.UTF_8))) {
                    response.setHeader("WWW-Authenticate", "Basic realm=\"Zero Waste demo\", charset=\"UTF-8\"");
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    return;
                }
                chain.doFilter(request, response);
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**").addResourceLocations("classpath:/static/")
                .resourceChain(false).addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String path, Resource location) throws IOException {
                        Resource asset = super.getResource(path, location);
                        if (asset != null || path.contains(".") || path.equals("api") || path.startsWith("api/")) {
                            return asset;
                        }
                        return super.getResource("index.html", location);
                    }
                });
    }
}
