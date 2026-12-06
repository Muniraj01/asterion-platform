package com.asterion.gateway;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PaymentAdminGatewayTest {

    private static final String SUBJECT = "22222222-2222-2222-2222-222222222222";

    private static MockWebServer mockPaymentService;
    private static MockWebServer mockAuthService;

    @Autowired
    private WebTestClient webTestClient;

    @BeforeAll
    static void startServers() throws IOException {
        mockPaymentService = new MockWebServer();
        mockPaymentService.start();
        mockAuthService = new MockWebServer();
        mockAuthService.start();
    }

    @AfterAll
    static void stopServers() throws IOException {
        mockPaymentService.shutdown();
        mockAuthService.shutdown();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("ASTERION_PAYMENT_SERVICE_URL",
                () -> mockPaymentService.url("/").toString());
        registry.add("ASTERION_AUTH_SERVICE_URL",
                () -> mockAuthService.url("/").toString());
    }

    @Test
    void adminReviewRequestShouldReachPaymentServiceNotAuthService() throws Exception {
        int authRequestsBefore = mockAuthService.getRequestCount();
        mockPaymentService.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"status\":\"RISK_APPROVED\"}"));

        UUID paymentId = UUID.randomUUID();
        String token = token(List.of("ADMIN"));

        webTestClient.post()
                .uri("/api/v1/admin/payments/{id}/review", paymentId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"decision\":\"APPROVE\",\"rationale\":\"ok\"}")
                .exchange()
                .expectStatus().isOk();

        RecordedRequest recorded = mockPaymentService.takeRequest();
        assertThat(recorded.getMethod()).isEqualTo("POST");
        assertThat(recorded.getPath())
                .isEqualTo("/api/v1/admin/payments/" + paymentId + "/review");
        // Payment Service validates the JWT itself, so it must be forwarded.
        assertThat(recorded.getHeader(HttpHeaders.AUTHORIZATION))
                .isEqualTo("Bearer " + token);
        assertThat(recorded.getHeader("X-User-Id")).isEqualTo(SUBJECT);
        assertThat(mockAuthService.getRequestCount()).isEqualTo(authRequestsBefore);
    }

    @Test
    void adminQueueRequestShouldReachPaymentService() throws Exception {
        mockPaymentService.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"items\":[]}"));

        webTestClient.get()
                .uri("/api/v1/admin/payments/review-queue?page=0&size=20")
                .header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + token(List.of("ADMIN")))
                .exchange()
                .expectStatus().isOk();

        RecordedRequest recorded = mockPaymentService.takeRequest();
        assertThat(recorded.getPath())
                .isEqualTo("/api/v1/admin/payments/review-queue?page=0&size=20");
    }

    @Test
    void nonAdminShouldBeForbiddenAtGateway() {
        int before = mockPaymentService.getRequestCount();

        webTestClient.get()
                .uri("/api/v1/admin/payments/review-queue")
                .header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + token(List.of("USER")))
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.FORBIDDEN);

        assertThat(mockPaymentService.getRequestCount()).isEqualTo(before);
    }

    @Test
    void unauthenticatedRequestShouldBeRejectedAtGateway() {
        int before = mockPaymentService.getRequestCount();

        webTestClient.get()
                .uri("/api/v1/admin/payments/review-queue")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.UNAUTHORIZED);

        assertThat(mockPaymentService.getRequestCount()).isEqualTo(before);
    }

    private String token(List<String> roles) {
        SecretKey key = Keys.hmacShaKeyFor("change-me-change-me-change-me-change-me"
                .getBytes(StandardCharsets.UTF_8));

        Instant now = Instant.now();
        return Jwts.builder()
                .subject(SUBJECT)
                .claim("email", "admin@example.com")
                .claim("roles", roles)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(300)))
                .signWith(key)
                .compact();
    }
}