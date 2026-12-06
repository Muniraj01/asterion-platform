package com.asterion.payment.api.controller;

import com.asterion.payment.api.dto.controller.PaymentReviewController;
import com.asterion.payment.application.exception.PaymentNotAwaitingReviewException;
import com.asterion.payment.application.exception.PaymentNotFoundException;
import com.asterion.payment.application.model.ReviewPaymentCommand;
import com.asterion.payment.application.model.ReviewPaymentResult;
import com.asterion.payment.application.model.ReviewQueueItem;
import com.asterion.payment.application.model.ReviewQueuePage;
import com.asterion.payment.application.port.in.ReviewPaymentUseCase;
import com.asterion.payment.application.port.in.ReviewQueueUseCase;
import com.asterion.payment.domain.model.ManualReviewDecision;
import com.asterion.payment.domain.model.PaymentStatus;
import com.asterion.payment.infrastructure.security.PaymentSecurityConfiguration;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PaymentReviewController.class)
@Import(PaymentSecurityConfiguration.class)
@TestPropertySource(properties =
        "asterion.security.jwt.secret=" + PaymentReviewControllerSecurityTest.SECRET)
class PaymentReviewControllerSecurityTest {

    static final String SECRET = "unit-test-secret-unit-test-secret-1234567890";
    private static final String QUEUE = "/api/v1/admin/payments/review-queue";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReviewQueueUseCase reviewQueueUseCase;

    @MockitoBean
    private ReviewPaymentUseCase reviewPaymentUseCase;

    private final UUID paymentId = UUID.randomUUID();
    private final UUID reviewerId = UUID.randomUUID();

    private String reviewUrl() {
        return "/api/v1/admin/payments/" + paymentId + "/review";
    }

    @Test
    void shouldRejectRequestWithoutToken() throws Exception {
        mockMvc.perform(get(QUEUE)).andExpect(status().isUnauthorized());
        verifyNoInteractions(reviewQueueUseCase);
    }

    @Test
    void shouldRejectTokenSignedWithAnotherSecret() throws Exception {
        String forged = token("another-secret-another-secret-another-secret-1",
                reviewerId.toString(), List.of("ADMIN"),
                Instant.now().plusSeconds(300));

        mockMvc.perform(get(QUEUE).header(HttpHeaders.AUTHORIZATION, "Bearer " + forged))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(reviewQueueUseCase);
    }

    @Test
    void shouldRejectExpiredToken() throws Exception {
        String expired = token(SECRET, reviewerId.toString(), List.of("ADMIN"),
                Instant.now().minusSeconds(3600));

        mockMvc.perform(get(QUEUE).header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldForbidNonAdminForQueueAndReview() throws Exception {
        String user = adminOrUser("USER");

        mockMvc.perform(get(QUEUE).header(HttpHeaders.AUTHORIZATION, "Bearer " + user))
                .andExpect(status().isForbidden());

        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"decision":"APPROVE","rationale":"ok"}
                                """))
                .andExpect(status().isForbidden());

        verifyNoInteractions(reviewQueueUseCase, reviewPaymentUseCase);
    }

    @Test
    void adminShouldReadReviewQueue() throws Exception {
        ReviewQueueItem item = new ReviewQueueItem(
                paymentId, UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("15000.00"),
                "AMOUNT_ABOVE_REVIEW_THRESHOLD",
                Instant.parse("2026-11-07T09:00:00Z"),
                Instant.parse("2026-11-07T09:00:01Z"));
        when(reviewQueueUseCase.getReviewQueue(0, 20))
                .thenReturn(new ReviewQueuePage(
                        List.of(item), 0, 20, 1, 1));

        mockMvc.perform(get(QUEUE)
                        .header(HttpHeaders.AUTHORIZATION,
                                "Bearer " + adminOrUser("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].paymentId")
                        .value(paymentId.toString()))
                .andExpect(jsonPath("$.items[0].riskReasonCode")
                        .value("AMOUNT_ABOVE_REVIEW_THRESHOLD"))
                .andExpect(jsonPath("$.items[0].customerId").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void reviewerIdMustComeFromJwtSubjectNotRequestBody() throws Exception {
        UUID attacker = UUID.randomUUID();
        when(reviewPaymentUseCase.review(any())).thenReturn(new ReviewPaymentResult(
                paymentId, PaymentStatus.RISK_APPROVED, ManualReviewDecision.APPROVE,
                Instant.parse("2026-11-07T10:00:00Z")));

        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION,
                                "Bearer " + adminOrUser("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"decision":"APPROVE","rationale":"Verified.","reviewerId":"%s"}
                                """.formatted(attacker)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RISK_APPROVED"))
                .andExpect(jsonPath("$.decision").value("APPROVE"));

        ArgumentCaptor<ReviewPaymentCommand> command =
                ArgumentCaptor.forClass(ReviewPaymentCommand.class);
        verify(reviewPaymentUseCase).review(command.capture());

        assertThat(command.getValue().reviewerId()).isEqualTo(reviewerId);
        assertThat(command.getValue().reviewerId()).isNotEqualTo(attacker);
        assertThat(command.getValue().paymentId()).isEqualTo(paymentId);
        assertThat(command.getValue().rationale()).isEqualTo("Verified.");
    }

    @Test
    void shouldRejectBlankRationale() throws Exception {
        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION,
                                "Bearer " + adminOrUser("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"decision":"REJECT","rationale":"   "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.rationale").exists());

        verifyNoInteractions(reviewPaymentUseCase);
    }

    @Test
    void shouldRejectUnknownOrMissingDecision() throws Exception {
        String admin = adminOrUser("ADMIN");

        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"decision":"MAYBE","rationale":"ok"}
                                """))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rationale":"ok"}
                                """))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(reviewPaymentUseCase);
    }

    @Test
    void shouldMapUnknownPaymentTo404() throws Exception {
        when(reviewPaymentUseCase.review(any()))
                .thenThrow(new PaymentNotFoundException(paymentId));

        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION,
                                "Bearer " + adminOrUser("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"decision":"APPROVE","rationale":"ok"}
                                """))
                .andExpect(status().isNotFound());
    }

    @Test
    void shouldMapAlreadyDecidedPaymentTo409() throws Exception {
        when(reviewPaymentUseCase.review(any()))
                .thenThrow(new PaymentNotAwaitingReviewException(paymentId));

        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION,
                                "Bearer " + adminOrUser("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"decision":"APPROVE","rationale":"ok"}
                                """))
                .andExpect(status().isConflict());
    }

    @Test
    void shouldRejectTokenWhoseSubjectIsNotAUuid() throws Exception {
        String token = token(SECRET, "not-a-uuid", List.of("ADMIN"),
                Instant.now().plusSeconds(300));

        mockMvc.perform(post(reviewUrl())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"decision":"APPROVE","rationale":"ok"}
                                """))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(reviewPaymentUseCase);
    }

    private String adminOrUser(String role) throws Exception {
        return token(SECRET, reviewerId.toString(), List.of(role),
                Instant.now().plusSeconds(300));
    }

    private static String token(
            String secret, String subject, List<String> roles, Instant expiresAt)
            throws Exception {

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(subject)
                .claim("email", "reviewer@example.com")
                .claim("roles", roles)
                .issueTime(new Date())
                .expirationTime(Date.from(expiresAt))
                .build();

        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }
}