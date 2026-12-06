package com.asterion.payment.api.dto;

import com.asterion.payment.application.model.ReviewPaymentResult;
import com.asterion.payment.domain.model.ManualReviewDecision;
import com.asterion.payment.domain.model.PaymentStatus;

import java.time.Instant;
import java.util.UUID;

public record ReviewPaymentResponse(
        UUID paymentId,
        PaymentStatus status,
        ManualReviewDecision decision,
        Instant reviewedAt
) {

    public static ReviewPaymentResponse from(ReviewPaymentResult result) {
        return new ReviewPaymentResponse(
                result.paymentId(),
                result.status(),
                result.decision(),
                result.reviewedAt());
    }
}