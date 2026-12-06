package com.asterion.payment.application.port.out;

import com.asterion.events.PaymentFailedEvent;
import com.asterion.payment.application.model.ReviewQueuePage;
import com.asterion.payment.domain.model.Payment;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface ManualReviewRepository {

    Optional<Payment> findPayment(UUID paymentId);

    ReviewQueuePage findAwaitingReview(int page, int size);

    /**
     * Atomically moves a payment awaiting review to RISK_APPROVED and writes
     * the audit row. Returns false, with nothing written, if the payment is
     * no longer awaiting review.
     */
    boolean approve(
            UUID paymentId, UUID reviewerId, String rationale, Instant reviewedAt);

    /**
     * Atomically moves a payment awaiting review to RISK_REJECTED, writes the
     * audit row and the failure event. Returns false, with nothing written,
     * if the payment is no longer awaiting review.
     */
    boolean reject(
            UUID paymentId,
            UUID reviewerId,
            String rationale,
            Instant reviewedAt,
            PaymentFailedEvent failureEvent);
}