package com.asterion.payment.application.service;

import com.asterion.events.PaymentFailedEvent;
import com.asterion.payment.application.exception.InvalidManualReviewRequestException;
import com.asterion.payment.application.exception.PaymentNotAwaitingReviewException;
import com.asterion.payment.application.exception.PaymentNotFoundException;
import com.asterion.payment.application.model.ReviewPaymentCommand;
import com.asterion.payment.application.model.ReviewPaymentResult;
import com.asterion.payment.application.model.ReviewQueuePage;
import com.asterion.payment.application.port.out.ManualReviewRepository;
import com.asterion.payment.domain.model.ManualReviewDecision;
import com.asterion.payment.domain.model.Payment;
import com.asterion.payment.domain.model.PaymentStatus;
import com.asterion.payment.domain.model.RiskDecision;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ManualReviewServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-07T10:00:00Z");

    @Mock
    private ManualReviewRepository repository;

    private ManualReviewService service;

    private UUID paymentId;
    private UUID reviewerId;

    @BeforeEach
    void setUp() {
        service = new ManualReviewService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
        paymentId = UUID.randomUUID();
        reviewerId = UUID.randomUUID();
    }

    private Payment payment(PaymentStatus status) {
        return Payment.rehydrate(
                paymentId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal("15000.00"), status,
                NOW.minusSeconds(600), NOW.minusSeconds(300),
                1, null, null,
                RiskDecision.REVIEW, "AMOUNT_ABOVE_REVIEW_THRESHOLD",
                NOW.minusSeconds(300));
    }

    private ReviewPaymentCommand command(ManualReviewDecision decision) {
        return new ReviewPaymentCommand(
                paymentId, decision, reviewerId, "  Verified.  ");
    }

    @Test
    void approveShouldPersistThroughRepositoryWithTrimmedRationale() {
        when(repository.findPayment(paymentId))
                .thenReturn(Optional.of(payment(PaymentStatus.RISK_REVIEW)));
        when(repository.approve(paymentId, reviewerId, "Verified.", NOW)
        ).thenReturn(true);

        ReviewPaymentResult result = service.review(command(ManualReviewDecision.APPROVE));

        assertThat(result.status()).isEqualTo(PaymentStatus.RISK_APPROVED);
        assertThat(result.decision()).isEqualTo(ManualReviewDecision.APPROVE);
        assertThat(result.reviewedAt()).isEqualTo(NOW);
        verify(repository, never()).reject(any(), any(), any(), any(), any());
    }

    @Test
    void rejectShouldPassFailureEventForTheSamePayment() {
        Payment held = payment(PaymentStatus.RISK_REVIEW);
        when(repository.findPayment(paymentId)).thenReturn(Optional.of(held));
        when(repository.reject(eq(paymentId), eq(reviewerId),
                eq("Verified."), eq(NOW), any()))
                .thenReturn(true);

        ReviewPaymentResult result = service.review(command(ManualReviewDecision.REJECT));

        assertThat(result.status()).isEqualTo(PaymentStatus.RISK_REJECTED);

        ArgumentCaptor<PaymentFailedEvent> event =
                ArgumentCaptor.forClass(PaymentFailedEvent.class);
        verify(repository).reject(eq(paymentId), eq(reviewerId),
                eq("Verified."), eq(NOW), event.capture());

        assertThat(event.getValue().paymentId()).isEqualTo(paymentId);
        assertThat(event.getValue().orderId()).isEqualTo(held.orderId());
        assertThat(event.getValue().merchantId()).isEqualTo(held.merchantId());
        assertThat(event.getValue().customerId()).isEqualTo(held.customerId());
        assertThat(event.getValue().totalAmount()).isEqualByComparingTo("15000.00");
        assertThat(event.getValue().occurredAt()).isEqualTo(NOW);
        verify(repository, never()).approve(any(), any(), any(), any());
    }

    @Test
    void unknownPaymentShouldBeReportedAsNotFound() {
        when(repository.findPayment(paymentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.review(command(ManualReviewDecision.APPROVE)))
                .isInstanceOf(PaymentNotFoundException.class);

        verify(repository).findPayment(paymentId);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void paymentAlreadyDecidedShouldBeReportedAsNotAwaitingReview() {
        when(repository.findPayment(paymentId))
                .thenReturn(Optional.of(payment(PaymentStatus.RISK_REJECTED)));

        assertThatThrownBy(() -> service.review(command(ManualReviewDecision.APPROVE)))
                .isInstanceOf(PaymentNotAwaitingReviewException.class);

        verify(repository).findPayment(paymentId);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void losingTheRaceShouldBeReportedAsNotAwaitingReview() {
        when(repository.findPayment(paymentId))
                .thenReturn(Optional.of(payment(PaymentStatus.RISK_REVIEW)));
        when(repository.approve(paymentId, reviewerId,
                "Verified.", NOW)).thenReturn(false);

        assertThatThrownBy(() -> service.review(command(ManualReviewDecision.APPROVE)))
                .isInstanceOf(PaymentNotAwaitingReviewException.class);
    }

    @Test
    void commandShouldRejectBlankOrMissingRationale() {
        for (String rationale : new String[]{null, "", "   ", "\n\t"}) {
            assertThatThrownBy(() -> new ReviewPaymentCommand(
                    paymentId, ManualReviewDecision.APPROVE, reviewerId, rationale))
                    .isInstanceOf(InvalidManualReviewRequestException.class);
        }
    }

    @Test
    void commandShouldRejectOversizedRationaleAndMissingFields() {
        assertThatThrownBy(() -> new ReviewPaymentCommand(
                paymentId, ManualReviewDecision.APPROVE, reviewerId, "x".repeat(2001)))
                .isInstanceOf(InvalidManualReviewRequestException.class);

        assertThatThrownBy(() -> new ReviewPaymentCommand(
                paymentId, null, reviewerId, "ok"))
                .isInstanceOf(InvalidManualReviewRequestException.class);

        assertThatThrownBy(() -> new ReviewPaymentCommand(
                paymentId, ManualReviewDecision.APPROVE, null, "ok"))
                .isInstanceOf(InvalidManualReviewRequestException.class);
    }

    @Test
    void queueShouldDelegateWithValidPaging() {
        ReviewQueuePage page = new ReviewQueuePage(List.of(),
                0, 20, 0, 0);
        when(repository.findAwaitingReview(0, 20)).thenReturn(page);

        assertThat(service.getReviewQueue(0, 20)).isSameAs(page);
    }

    @Test
    void queueShouldRejectInvalidPaging() {
        assertThatThrownBy(() -> service.getReviewQueue(-1, 20))
                .isInstanceOf(InvalidManualReviewRequestException.class);
        assertThatThrownBy(() -> service.getReviewQueue(0, 0))
                .isInstanceOf(InvalidManualReviewRequestException.class);
        assertThatThrownBy(() -> service.getReviewQueue(0, 101))
                .isInstanceOf(InvalidManualReviewRequestException.class);

        verifyNoMoreInteractions(repository);
    }
}