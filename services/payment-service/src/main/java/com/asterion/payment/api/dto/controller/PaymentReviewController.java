package com.asterion.payment.api.dto.controller;

import com.asterion.payment.api.dto.ReviewPaymentRequest;
import com.asterion.payment.api.dto.ReviewPaymentResponse;
import com.asterion.payment.api.dto.ReviewQueueResponse;
import com.asterion.payment.api.error.ReviewerIdentityException;
import com.asterion.payment.application.model.ReviewPaymentCommand;
import com.asterion.payment.application.port.in.ReviewPaymentUseCase;
import com.asterion.payment.application.port.in.ReviewQueueUseCase;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/payments")
@PreAuthorize("hasRole('ADMIN')")
public class PaymentReviewController {

    private final ReviewQueueUseCase reviewQueueUseCase;
    private final ReviewPaymentUseCase reviewPaymentUseCase;

    public PaymentReviewController(
            ReviewQueueUseCase reviewQueueUseCase,
            ReviewPaymentUseCase reviewPaymentUseCase) {
        this.reviewQueueUseCase = reviewQueueUseCase;
        this.reviewPaymentUseCase = reviewPaymentUseCase;
    }

    @GetMapping("/review-queue")
    public ReviewQueueResponse reviewQueue(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        return ReviewQueueResponse.from(reviewQueueUseCase.getReviewQueue(page, size));
    }

    @PostMapping("/{paymentId}/review")
    public ReviewPaymentResponse review(
            @PathVariable UUID paymentId,
            @Valid @RequestBody ReviewPaymentRequest request,
            @AuthenticationPrincipal Jwt jwt) {

        ReviewPaymentCommand command = new ReviewPaymentCommand(
                paymentId,
                request.decision(),
                reviewerId(jwt),
                request.rationale());

        return ReviewPaymentResponse.from(reviewPaymentUseCase.review(command));
    }

    private static UUID reviewerId(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ReviewerIdentityException();
        }
    }
}