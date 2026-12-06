package com.asterion.payment.application.exception;

import com.asterion.payment.domain.model.PaymentStatus;

import java.util.UUID;

public class PaymentNotAwaitingReviewException extends RuntimeException {

    public PaymentNotAwaitingReviewException(UUID paymentId) {
        super("Payment is no longer awaiting manual review: " + paymentId);
    }

    public PaymentNotAwaitingReviewException(
            UUID paymentId, PaymentStatus currentStatus) {
        super("Payment is not awaiting manual review: " + paymentId
                + " (status " + currentStatus + ")");
    }
}