package com.asterion.payment.api.dto;

import com.asterion.payment.domain.model.ManualReviewDecision;
import com.asterion.payment.application.model.ReviewPaymentCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ReviewPaymentRequest(
        @NotNull ManualReviewDecision decision,
        @NotBlank @Size(max = ReviewPaymentCommand.MAX_RATIONALE_LENGTH)
        String rationale
) {
}