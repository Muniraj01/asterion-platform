package com.asterion.payment.application.model;

import com.asterion.payment.domain.model.ManualReviewDecision;
import com.asterion.payment.domain.model.PaymentStatus;

import java.time.Instant;
import java.util.UUID;

public record ReviewPaymentResult(
        UUID paymentId,
        PaymentStatus status,
        ManualReviewDecision decision,
        Instant reviewedAt
) {
}