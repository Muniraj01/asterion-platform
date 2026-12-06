package com.asterion.payment.application.service;

import com.asterion.events.PaymentFailedEvent;
import com.asterion.events.PaymentSucceededEvent;
import com.asterion.payment.application.model.PaymentProcessingResult;
import com.asterion.payment.application.port.out.PaymentProcessorPort;
import com.asterion.payment.application.port.out.PaymentRepository;
import com.asterion.payment.application.port.out.RiskAssessmentPort;
import com.asterion.payment.domain.model.ManualReviewDecision;
import com.asterion.payment.domain.model.Payment;
import com.asterion.payment.domain.model.PaymentStatus;
import com.asterion.payment.domain.model.RiskDecision;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProcessPaymentServiceManualApprovalTest {

    private static final int MAX_ATTEMPTS = 5;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PaymentProcessorPort paymentProcessorPort;

    @Mock
    private RiskAssessmentPort riskAssessmentPort;

    private ProcessPaymentService service;

    private UUID paymentId;
    private UUID orderId;
    private Instant now;

    @BeforeEach
    void setUp() {
        paymentId = UUID.randomUUID();
        orderId = UUID.randomUUID();
        now = Instant.parse("2026-11-07T11:00:00Z");

        service = new ProcessPaymentService(
                paymentRepository,
                paymentProcessorPort,
                riskAssessmentPort,
                Clock.fixed(now, ZoneOffset.UTC),
                MAX_ATTEMPTS,
                Duration.ofSeconds(5),
                Duration.ofMinutes(5),
                Duration.ofSeconds(60));
    }

    /** A manually approved payment, as returned by the claim (status PROCESSING). */
    private Payment claimedManuallyApproved(int attemptCount) {
        return Payment.rehydrate(
                paymentId, orderId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("15000.00"),
                PaymentStatus.PROCESSING,
                now.minusSeconds(3600), now,
                attemptCount, null, now.plusSeconds(60),
                RiskDecision.REVIEW, "AMOUNT_ABOVE_REVIEW_THRESHOLD",
                now.minusSeconds(3500),
                ManualReviewDecision.APPROVE, now.minusSeconds(60));
    }

    private void claimReturns(Payment... payments) {
        var stub = when(paymentRepository.claimForProcessing(
                eq(orderId), eq(now), eq(now.plusSeconds(60)), eq(MAX_ATTEMPTS)));
        for (Payment payment : payments) {
            stub = stub.thenReturn(Optional.of(payment));
        }
    }

    @Test
    void shouldSkipRiskAssessmentAndHoldAndCallProcessorWithPaymentIdKey() {
        Payment payment = claimedManuallyApproved(1);
        claimReturns(payment);
        when(paymentProcessorPort.process(payment, paymentId.toString()))
                .thenReturn(PaymentProcessingResult.SUCCEEDED);

        service.process(orderId);

        verifyNoInteractions(riskAssessmentPort);
        verify(paymentProcessorPort).process(payment, paymentId.toString());
        assertThat(payment.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        verify(paymentRepository).saveWithOutcome(eq(payment), isA(PaymentSucceededEvent.class));
        verify(paymentRepository, never()).save(any());
    }

    @Test
    void shouldPersistFailureOutcomeWhenProcessorDeclines() {
        Payment payment = claimedManuallyApproved(1);
        claimReturns(payment);
        when(paymentProcessorPort.process(payment, paymentId.toString()))
                .thenReturn(PaymentProcessingResult.FAILED);

        service.process(orderId);

        assertThat(payment.status()).isEqualTo(PaymentStatus.FAILED);
        verify(paymentRepository).saveWithOutcome(eq(payment), isA(PaymentFailedEvent.class));
    }

    @Test
    void shouldKeepSameIdempotencyKeyAcrossTechnicalRetries() {
        Payment firstAttempt = claimedManuallyApproved(1);
        Payment secondAttempt = claimedManuallyApproved(2);
        claimReturns(firstAttempt, secondAttempt);

        when(paymentProcessorPort.process(any(Payment.class), eq(paymentId.toString())))
                .thenThrow(new IllegalStateException("processor unavailable"))
                .thenReturn(PaymentProcessingResult.SUCCEEDED);

        service.process(orderId);

        assertThat(firstAttempt.status()).isEqualTo(PaymentStatus.RETRYABLE);
        assertThat(firstAttempt.isManuallyApproved()).isTrue();
        verify(paymentRepository).save(firstAttempt);

        service.process(orderId);

        assertThat(secondAttempt.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        verify(paymentProcessorPort, times(2))
                .process(any(Payment.class), eq(paymentId.toString()));
        verifyNoInteractions(riskAssessmentPort);
    }

    @Test
    void shouldFailPermanentlyWhenRetryBudgetIsExhausted() {
        Payment payment = claimedManuallyApproved(MAX_ATTEMPTS);
        claimReturns(payment);
        when(paymentProcessorPort.process(payment, paymentId.toString()))
                .thenThrow(new IllegalStateException("processor unavailable"));

        service.process(orderId);

        assertThat(payment.status()).isEqualTo(PaymentStatus.FAILED);
        verify(paymentRepository).saveWithOutcome(eq(payment), isA(PaymentFailedEvent.class));
    }
}