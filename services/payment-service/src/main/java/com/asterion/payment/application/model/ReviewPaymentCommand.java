package com.asterion.payment.application.model;

import com.asterion.payment.application.exception.InvalidManualReviewRequestException;
import com.asterion.payment.domain.model.ManualReviewDecision;

import java.util.UUID;

public record ReviewPaymentCommand(
        UUID paymentId,
        ManualReviewDecision decision,
        UUID reviewerId,
        String rationale
) {

    public static final int MAX_RATIONALE_LENGTH = 2000;

    public ReviewPaymentCommand {
        if (paymentId == null)
            throw new InvalidManualReviewRequestException("Payment id is required");

        if (decision == null)
            throw new InvalidManualReviewRequestException("A decision is required");

        if (reviewerId == null)
            throw new InvalidManualReviewRequestException("Reviewer identity is required");

        if (rationale == null || rationale.isBlank())
            throw new InvalidManualReviewRequestException("A rationale is required");

        rationale = rationale.trim();
        if (rationale.length() > MAX_RATIONALE_LENGTH) {
            throw new InvalidManualReviewRequestException(
                    "Rationale must not exceed " + MAX_RATIONALE_LENGTH + " characters");
        }
    }
}