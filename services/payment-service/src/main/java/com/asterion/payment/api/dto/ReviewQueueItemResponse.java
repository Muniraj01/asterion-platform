package com.asterion.payment.api.dto;

import com.asterion.payment.application.model.ReviewQueueItem;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ReviewQueueItemResponse(
        UUID paymentId,
        UUID orderId,
        UUID merchantId,
        BigDecimal totalAmount,
        String riskReasonCode,
        Instant riskAssessedAt,
        Instant awaitingReviewSince
) {

    public static ReviewQueueItemResponse from(ReviewQueueItem item) {
        return new ReviewQueueItemResponse(
                item.paymentId(),
                item.orderId(),
                item.merchantId(),
                item.totalAmount(),
                item.riskReasonCode(),
                item.riskAssessedAt(),
                item.awaitingReviewSince());
    }
}