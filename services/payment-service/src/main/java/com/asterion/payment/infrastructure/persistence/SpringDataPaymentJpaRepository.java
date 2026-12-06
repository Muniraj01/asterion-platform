package com.asterion.payment.infrastructure.persistence;

import com.asterion.payment.domain.model.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SpringDataPaymentJpaRepository
        extends JpaRepository<PaymentJpaEntity, UUID> {

    Optional<PaymentJpaEntity> findByOrderId(UUID orderId);

    Optional<PaymentJpaEntity> findBySourceEventId(UUID sourceEventId);

    Page<PaymentJpaEntity> findByStatus(PaymentStatus status, Pageable pageable);

    @Modifying
    @Query(value = """
        INSERT INTO payments (
            payment_id,
            order_id,
            merchant_id,
            customer_id,
            source_event_id,
            total_amount,
            status,
            created_at,
            updated_at
        )
        VALUES (
            :paymentId,
            :orderId,
            :merchantId,
            :customerId,
            :sourceEventId,
            :totalAmount,
            :status,
            :createdAt,
            :updatedAt
        )
        ON CONFLICT (order_id) DO NOTHING
        """, nativeQuery = true)
    int insertIfAbsent(
            @Param("paymentId") UUID paymentId,
            @Param("orderId") UUID orderId,
            @Param("merchantId") UUID merchantId,
            @Param("customerId") UUID customerId,
            @Param("sourceEventId") UUID sourceEventId,
            @Param("totalAmount") BigDecimal totalAmount,
            @Param("status") String status,
            @Param("createdAt") Instant createdAt,
            @Param("updatedAt") Instant updatedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE payments
        SET status = 'PROCESSING',
            attempt_count = attempt_count + 1,
            next_attempt_at = NULL,
            processing_lease_until = :leaseUntil,
            updated_at = :now
        WHERE order_id = :orderId
          AND attempt_count < :maxAttempts
          AND (
                status = 'INITIATED'
                OR status = 'RISK_APPROVED'
                OR (
                    status = 'RETRYABLE'
                    AND next_attempt_at <= :now
                )
                OR (
                    status = 'PROCESSING'
                    AND processing_lease_until <= :now
                )
          )
        """, nativeQuery = true)
    int claimForProcessing(
            @Param("orderId") UUID orderId,
            @Param("now") Instant now,
            @Param("leaseUntil") Instant leaseUntil,
            @Param("maxAttempts") int maxAttempts);

    @Query(value = """
        SELECT order_id
        FROM payments
        WHERE attempt_count < :maxAttempts
          AND (
                status = 'INITIATED'
                OR status = 'RISK_APPROVED'
                OR (
                    status = 'RETRYABLE'
                    AND next_attempt_at <= :now
                )
                OR (
                    status = 'PROCESSING'
                    AND processing_lease_until <= :now
                )
          )
        ORDER BY created_at ASC
        LIMIT :limit
        """, nativeQuery = true)
    List<UUID> findDueOrderIds(
            @Param("now") Instant now,
            @Param("maxAttempts") int maxAttempts,
            @Param("limit") int limit);

    @Query(value = """
        SELECT *
        FROM payments
        WHERE status = 'PROCESSING'
          AND processing_lease_until <= :now
          AND attempt_count >= :maxAttempts
        ORDER BY processing_lease_until ASC
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<PaymentJpaEntity> findExpiredProcessingBeyondMaxAttempts(
            @Param("now") Instant now,
            @Param("maxAttempts") int maxAttempts);

    /**
     * Conditional transition: only the first reviewer to reach a payment that
     * is still awaiting review gets 1 back. Concurrent reviewers block on the
     * row lock, re-check the WHERE clause and get 0.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE payments
        SET status = 'RISK_APPROVED',
            manual_review_decision = 'APPROVE',
            manual_reviewed_at = :reviewedAt,
            attempt_count = 0,
            next_attempt_at = NULL,
            processing_lease_until = NULL,
            updated_at = :reviewedAt
        WHERE payment_id = :paymentId
          AND status = 'RISK_REVIEW'
          AND risk_decision = 'REVIEW'
          AND manual_review_decision IS NULL
        """, nativeQuery = true)
    int markManuallyApproved(
            @Param("paymentId") UUID paymentId,
            @Param("reviewedAt") Instant reviewedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
        UPDATE payments
        SET status = 'RISK_REJECTED',
            manual_review_decision = 'REJECT',
            manual_reviewed_at = :reviewedAt,
            next_attempt_at = NULL,
            processing_lease_until = NULL,
            updated_at = :reviewedAt
        WHERE payment_id = :paymentId
          AND status = 'RISK_REVIEW'
          AND risk_decision = 'REVIEW'
          AND manual_review_decision IS NULL
        """, nativeQuery = true)
    int markManuallyRejected(
            @Param("paymentId") UUID paymentId,
            @Param("reviewedAt") Instant reviewedAt);

    @Modifying
    @Query(value = """
        INSERT INTO payment_manual_reviews (
            review_id,
            payment_id,
            reviewer_id,
            decision,
            rationale,
            reviewed_at
        )
        VALUES (
            :reviewId,
            :paymentId,
            :reviewerId,
            :decision,
            :rationale,
            :reviewedAt
        )
        """, nativeQuery = true)
    int insertManualReviewAudit(
            @Param("reviewId") UUID reviewId,
            @Param("paymentId") UUID paymentId,
            @Param("reviewerId") UUID reviewerId,
            @Param("decision") String decision,
            @Param("rationale") String rationale,
            @Param("reviewedAt") Instant reviewedAt);
}