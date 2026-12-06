package com.asterion.payment.application.model;

import com.asterion.payment.domain.model.Payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ReviewQueueItem(
        UUID paymentId,
        UUID orderId,
        UUID merchantId,
        BigDecimal totalAmount,
        String riskReasonCode,
        Instant riskAssessedAt,
        Instant awaitingReviewSince
) {

    public static ReviewQueueItem from(Payment payment) {
        return new ReviewQueueItem(
                payment.paymentId(),
                payment.orderId(),
                payment.merchantId(),
                payment.totalAmount(),
                payment.riskReasonCode(),
                payment.riskAssessedAt(),
                payment.updatedAt());
    }
}