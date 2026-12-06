package com.asterion.payment.domain.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentManualReviewTest {

    private static final Instant CREATED = Instant.parse("2026-11-07T09:00:00Z");
    private static final Instant ASSESSED = Instant.parse("2026-11-07T09:00:05Z");
    private static final Instant REVIEWED = Instant.parse("2026-11-07T10:00:00Z");
    private static final String REASON = "AMOUNT_ABOVE_REVIEW_THRESHOLD";

    private static Payment payment(
            PaymentStatus status,
            RiskDecision riskDecision,
            ManualReviewDecision manualDecision,
            Instant manualAt) {

        return Payment.rehydrate(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("15000.00"),
                status, CREATED, ASSESSED,
                1, null, null,
                riskDecision,
                riskDecision == null ? null : REASON,
                riskDecision == null ? null : ASSESSED,
                manualDecision, manualAt);
    }

    private static Payment awaitingReview() {
        return payment(PaymentStatus.RISK_REVIEW, RiskDecision.REVIEW, null, null);
    }

    @Test
    void approveManuallyMovesToRiskApprovedAndPreservesAutomatedDecision() {
        Payment payment = awaitingReview();

        payment.approveManually(REVIEWED);

        assertThat(payment.status()).isEqualTo(PaymentStatus.RISK_APPROVED);
        assertThat(payment.manualReviewDecision()).isEqualTo(ManualReviewDecision.APPROVE);
        assertThat(payment.manualReviewedAt()).isEqualTo(REVIEWED);
        assertThat(payment.isManuallyApproved()).isTrue();
        assertThat(payment.attemptCount()).isZero();
        assertThat(payment.riskDecision()).isEqualTo(RiskDecision.REVIEW);
        assertThat(payment.riskReasonCode()).isEqualTo(REASON);
        assertThat(payment.riskAssessedAt()).isEqualTo(ASSESSED);
    }

    @Test
    void rejectManuallyMovesToRiskRejectedAndPreservesAutomatedDecision() {
        Payment payment = awaitingReview();

        payment.rejectManually(REVIEWED);

        assertThat(payment.status()).isEqualTo(PaymentStatus.RISK_REJECTED);
        assertThat(payment.manualReviewDecision()).isEqualTo(ManualReviewDecision.REJECT);
        assertThat(payment.isManuallyApproved()).isFalse();
        assertThat(payment.riskDecision()).isEqualTo(RiskDecision.REVIEW);
        assertThat(payment.riskReasonCode()).isEqualTo(REASON);
        assertThat(payment.riskAssessedAt()).isEqualTo(ASSESSED);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class,
            names = "RISK_REVIEW", mode = EnumSource.Mode.EXCLUDE)
    void manualDecisionIsOnlyAllowedWhileAwaitingReview(PaymentStatus status) {
        assertThatThrownBy(() -> payment(status, RiskDecision.REVIEW,
                null, null).approveManually(REVIEWED))
                .isInstanceOf(InvalidPaymentStateTransitionException.class);

        assertThatThrownBy(() -> payment(status, RiskDecision.REVIEW,
                null, null).rejectManually(REVIEWED))
                .isInstanceOf(InvalidPaymentStateTransitionException.class);
    }

    @Test
    void secondManualDecisionIsRejected() {
        Payment payment = awaitingReview();
        payment.approveManually(REVIEWED);

        assertThatThrownBy(() -> payment.
                rejectManually(REVIEWED.plusSeconds(1)))
                .isInstanceOf(InvalidPaymentStateTransitionException.class);
    }

    @Test
    void manuallyApprovedPaymentCanBeClaimedAndCompleted() {
        Payment payment = awaitingReview();
        payment.approveManually(REVIEWED);

        payment.startProcessing(REVIEWED.plusSeconds(5));
        payment.succeed(REVIEWED.plusSeconds(6));

        assertThat(payment.status()).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void manuallyApprovedPaymentCanScheduleRetryAndFail() {
        Payment payment = payment(PaymentStatus.PROCESSING, RiskDecision.REVIEW,
                ManualReviewDecision.APPROVE, REVIEWED);

        payment.scheduleRetry(REVIEWED
                .plusSeconds(30), REVIEWED.plusSeconds(1));
        assertThat(payment.status()).isEqualTo(PaymentStatus.RETRYABLE);
        assertThat(payment.isManuallyApproved()).isTrue();

        payment.startProcessing(REVIEWED.plusSeconds(31));
        payment.fail(REVIEWED.plusSeconds(32));
        assertThat(payment.status()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void reviewHeldPaymentWithoutManualApprovalStillCannotBeProcessed() {
        Payment payment = payment(PaymentStatus.PROCESSING,
                RiskDecision.REVIEW, null, null);

        assertThatThrownBy(() -> payment.succeed(REVIEWED))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void riskApprovedCanOnlyMoveToProcessing() {
        Payment payment = awaitingReview();
        payment.approveManually(REVIEWED);

        assertThatThrownBy(() -> payment.fail(REVIEWED.plusSeconds(1)))
                .isInstanceOf(InvalidPaymentStateTransitionException.class);
    }

    @Test
    void manualDecisionRequiresTimestamp() {
        assertThatThrownBy(() -> payment(PaymentStatus.RISK_APPROVED,
                RiskDecision.REVIEW, ManualReviewDecision.APPROVE, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void manualDecisionRequiresAutomatedReviewDecision() {
        assertThatThrownBy(() -> payment(PaymentStatus.RISK_APPROVED,
                RiskDecision.APPROVE, ManualReviewDecision.APPROVE, REVIEWED))
                .isInstanceOf(IllegalArgumentException.class);
    }
}