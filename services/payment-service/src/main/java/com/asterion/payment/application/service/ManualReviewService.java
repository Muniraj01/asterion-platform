package com.asterion.payment.application.service;

import com.asterion.events.PaymentFailedEvent;
import com.asterion.payment.application.exception.InvalidManualReviewRequestException;
import com.asterion.payment.application.exception.PaymentNotAwaitingReviewException;
import com.asterion.payment.application.exception.PaymentNotFoundException;
import com.asterion.payment.application.model.ReviewPaymentCommand;
import com.asterion.payment.application.model.ReviewPaymentResult;
import com.asterion.payment.application.model.ReviewQueuePage;
import com.asterion.payment.application.port.in.ReviewPaymentUseCase;
import com.asterion.payment.application.port.in.ReviewQueueUseCase;
import com.asterion.payment.application.port.out.ManualReviewRepository;
import com.asterion.payment.domain.model.Payment;
import com.asterion.payment.domain.model.PaymentStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

public class ManualReviewService implements ReviewPaymentUseCase, ReviewQueueUseCase {

    public static final int MAX_PAGE_SIZE = 100;

    private static final Logger log =
            LoggerFactory.getLogger(ManualReviewService.class);

    private final ManualReviewRepository repository;
    private final Clock clock;

    public ManualReviewService(ManualReviewRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Override
    public ReviewQueuePage getReviewQueue(int page, int size) {
        if (page < 0) {
            throw new InvalidManualReviewRequestException(
                    "Page index must not be negative");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidManualReviewRequestException(
                    "Page size must be between 1 and " + MAX_PAGE_SIZE);
        }

        return repository.findAwaitingReview(page, size);
    }

    @Override
    public ReviewPaymentResult review(ReviewPaymentCommand command) {
        Payment payment = repository.findPayment(command.paymentId())
                .orElseThrow(() -> new PaymentNotFoundException(command.paymentId()));

        if (payment.status() != PaymentStatus.RISK_REVIEW) {
            throw new PaymentNotAwaitingReviewException(
                    payment.paymentId(), payment.status());
        }

        Instant now = clock.instant();

        boolean applied = switch (command.decision()) {
            case APPROVE -> approve(payment, command, now);
            case REJECT -> reject(payment, command, now);
        };

        if (!applied) {
            // Another reviewer decided between our read and the conditional update.
            throw new PaymentNotAwaitingReviewException(command.paymentId());
        }

        // The rationale is deliberately not logged; it is free text.
        log.info("Manual risk review recorded. paymentId={}, reviewerId={}, decision={}",
                payment.paymentId(), command.reviewerId(), command.decision());

        return new ReviewPaymentResult(
                payment.paymentId(), payment.status(), command.decision(), now);
    }

    private boolean approve(
            Payment payment, ReviewPaymentCommand command, Instant now) {
        payment.approveManually(now);

        return repository.approve(
                payment.paymentId(), command.reviewerId(), command.rationale(), now);
    }

    private boolean reject(
            Payment payment, ReviewPaymentCommand command, Instant now) {
        payment.rejectManually(now);

        return repository.reject(
                payment.paymentId(),
                command.reviewerId(),
                command.rationale(),
                now,
                failedEvent(payment, now));
    }

    private PaymentFailedEvent failedEvent(Payment payment, Instant occurredAt) {
        return new PaymentFailedEvent(
                UUID.randomUUID(),
                occurredAt,
                payment.paymentId(),
                payment.orderId(),
                payment.merchantId(),
                payment.customerId(),
                payment.totalAmount());
    }
}