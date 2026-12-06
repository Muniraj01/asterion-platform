package com.asterion.payment.infrastructure.persistence;

import com.asterion.events.PaymentFailedEvent;
import com.asterion.payment.application.model.ReviewQueueItem;
import com.asterion.payment.application.model.ReviewQueuePage;
import com.asterion.payment.application.port.out.ManualReviewRepository;
import com.asterion.payment.domain.model.Payment;
import com.asterion.payment.domain.model.PaymentStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class ManualReviewRepositoryAdapter implements ManualReviewRepository {

    private final SpringDataPaymentJpaRepository payments;
    private final PaymentOutboxJpaRepository outbox;
    private final ObjectMapper objectMapper;

    public ManualReviewRepositoryAdapter(
            SpringDataPaymentJpaRepository payments,
            PaymentOutboxJpaRepository outbox,
            ObjectMapper objectMapper) {
        this.payments = payments;
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<Payment> findPayment(UUID paymentId) {
        return payments.findById(paymentId).map(PaymentJpaEntity::toDomain);
    }

    @Override
    public ReviewQueuePage findAwaitingReview(int page, int size) {
        Page<PaymentJpaEntity> result = payments.findByStatus(
                PaymentStatus.RISK_REVIEW,
                PageRequest.of(page, size, Sort.by(
                        Sort.Order.asc("updatedAt"),
                        Sort.Order.asc("paymentId"))));

        List<ReviewQueueItem> items = result.getContent().stream()
                .map(PaymentJpaEntity::toDomain)
                .map(ReviewQueueItem::from)
                .toList();

        return new ReviewQueuePage(
                items,
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages());
    }

    @Override
    @Transactional
    public boolean approve(
            UUID paymentId, UUID reviewerId, String rationale, Instant reviewedAt) {

        if (payments.markManuallyApproved(paymentId, reviewedAt) != 1) {
            return false;
        }

        payments.insertManualReviewAudit(
                UUID.randomUUID(), paymentId, reviewerId, "APPROVE", rationale, reviewedAt);
        return true;
    }

    @Override
    @Transactional
    public boolean reject(
            UUID paymentId,
            UUID reviewerId,
            String rationale,
            Instant reviewedAt,
            PaymentFailedEvent failureEvent) {

        if (!paymentId.equals(failureEvent.paymentId())) {
            throw new IllegalArgumentException(
                    "Failure event does not belong to payment " + paymentId);
        }

        if (payments.markManuallyRejected(paymentId, reviewedAt) != 1) {
            return false;
        }

        payments.insertManualReviewAudit(
                UUID.randomUUID(), paymentId, reviewerId, "REJECT", rationale, reviewedAt);
        saveFailureOutbox(failureEvent);
        return true;
    }

    private void saveFailureOutbox(PaymentFailedEvent event) {
        final String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                    "Could not serialize payment outcome event: " + event.eventId(),
                    exception);
        }

        outbox.saveAndFlush(new PaymentOutboxJpaEntity(
                event.eventId(),
                event.paymentId(),
                event.eventType(),
                payload,
                event.occurredAt()));
    }
}