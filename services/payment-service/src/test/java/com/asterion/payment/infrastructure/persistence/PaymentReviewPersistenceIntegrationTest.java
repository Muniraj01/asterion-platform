package com.asterion.payment.infrastructure.persistence;

import com.asterion.events.PaymentFailedEvent;
import com.asterion.events.PaymentSucceededEvent;
import com.asterion.payment.application.model.ReviewQueueItem;
import com.asterion.payment.application.model.ReviewQueuePage;
import com.asterion.payment.domain.model.ManualReviewDecision;
import com.asterion.payment.domain.model.Payment;
import com.asterion.payment.domain.model.PaymentStatus;
import com.asterion.payment.domain.model.RiskDecision;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Class-level NOT_SUPPORTED: every adapter call must run in (and commit or
 * roll back) its own transaction, otherwise rollback and concurrency
 * behaviour would not be observed.
 */
@Testcontainers
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        PaymentRepositoryAdapter.class,
        ManualReviewRepositoryAdapter.class,
        PaymentReviewPersistenceIntegrationTest.TestJacksonConfiguration.class
})
class PaymentReviewPersistenceIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-11-07T09:00:00Z");
    private static final Instant T1 = Instant.parse("2026-11-07T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-07T10:05:00Z");

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("asterion_payment")
                    .withUsername("asterion")
                    .withPassword("asterion");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired
    private PaymentRepositoryAdapter paymentRepository;

    @Autowired
    private ManualReviewRepositoryAdapter reviewRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanDatabase() {
        // TRUNCATE does not fire the append-only row trigger.
        jdbc.execute(
                "TRUNCATE TABLE payment_manual_reviews, payment_outbox_events, payments");
    }

    @AfterEach
    void resetFailureSwitch() {
        FailableObjectMapper.FAIL.set(false);
    }

    @Test
    void approveShouldMoveToRiskApprovedWriteAuditAndKeepAutomatedDecision() {
        Payment held = paymentAwaitingReview(T0);
        UUID reviewer = UUID.randomUUID();

        boolean applied = reviewRepository.approve(
                held.paymentId(), reviewer, "Supporting verification completed.", T1);

        assertThat(applied).isTrue();

        Payment loaded = paymentRepository.findByOrderId(held.orderId()).orElseThrow();
        assertThat(loaded.status()).isEqualTo(PaymentStatus.RISK_APPROVED);
        assertThat(loaded.manualReviewDecision()).isEqualTo(ManualReviewDecision.APPROVE);
        assertThat(loaded.manualReviewedAt()).isEqualTo(T1);
        assertThat(loaded.attemptCount()).isZero();
        assertThat(loaded.riskDecision()).isEqualTo(RiskDecision.REVIEW);
        assertThat(loaded.riskReasonCode()).isEqualTo("AMOUNT_ABOVE_REVIEW_THRESHOLD");
        assertThat(loaded.riskAssessedAt()).isEqualTo(T0);

        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT * FROM payment_manual_reviews WHERE payment_id = ?",
                held.paymentId());
        assertThat(audit.get("reviewer_id")).isEqualTo(reviewer);
        assertThat(audit.get("decision")).isEqualTo("APPROVE");
        assertThat(audit.get("rationale")).isEqualTo("Supporting verification completed.");

        assertThat(outboxCount(held.paymentId())).isZero();
    }

    @Test
    void rejectShouldPersistStatusAuditAndFailureEventAtomically() {
        Payment held = paymentAwaitingReview(T0);
        UUID reviewer = UUID.randomUUID();

        boolean applied = reviewRepository.reject(
                held.paymentId(), reviewer, "Failed identity verification.", T1,
                failedEvent(held, T1));

        assertThat(applied).isTrue();

        Payment loaded = paymentRepository.findByOrderId(held.orderId()).orElseThrow();
        assertThat(loaded.status()).isEqualTo(PaymentStatus.RISK_REJECTED);
        assertThat(loaded.manualReviewDecision()).isEqualTo(ManualReviewDecision.REJECT);
        // Automated decision is preserved, which V5 explicitly allows.
        assertThat(loaded.riskDecision()).isEqualTo(RiskDecision.REVIEW);

        assertThat(auditCount(held.paymentId())).isEqualTo(1);
        assertThat(outboxCount(held.paymentId())).isEqualTo(1);

        Map<String, Object> outbox = jdbc.queryForMap(
                "SELECT event_type, status FROM payment_outbox_events WHERE aggregate_id = ?",
                held.paymentId());
        assertThat(outbox.get("event_type")).isEqualTo("payment.failed.v1");
        assertThat(outbox.get("status")).isEqualTo("NEW");
    }

    @Test
    void secondDecisionShouldBeRefusedAndLeaveASingleAuditRow() {
        Payment held = paymentAwaitingReview(T0);

        assertThat(reviewRepository.approve(
                held.paymentId(), UUID.randomUUID(), "first", T1)).isTrue();

        assertThat(reviewRepository.reject(
                held.paymentId(), UUID.randomUUID(), "second", T2,
                failedEvent(held, T2))).isFalse();
        assertThat(reviewRepository.approve(
                held.paymentId(), UUID.randomUUID(), "third", T2)).isFalse();

        assertThat(statusOf(held.paymentId())).isEqualTo("RISK_APPROVED");
        assertThat(auditCount(held.paymentId())).isEqualTo(1);
        assertThat(outboxCount(held.paymentId())).isZero();
    }

    @Test
    void decisionOnPaymentNotAwaitingReviewShouldWriteNothing() {
        Payment initiated = Payment.initiate(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("50.00"), T0);
        paymentRepository.createIfAbsent(initiated);

        assertThat(reviewRepository.approve(
                initiated.paymentId(), UUID.randomUUID(), "n/a", T1)).isFalse();
        assertThat(reviewRepository.reject(
                initiated.paymentId(), UUID.randomUUID(), "n/a", T1,
                failedEvent(initiated, T1))).isFalse();

        assertThat(statusOf(initiated.paymentId())).isEqualTo("INITIATED");
        assertThat(auditCount(initiated.paymentId())).isZero();
        assertThat(outboxCount(initiated.paymentId())).isZero();
    }

    @Test
    void concurrentReviewersShouldProduceExactlyOneWinner() throws Exception {
        Payment held = paymentAwaitingReview(T0);
        int reviewers = 8;

        ExecutorService pool = Executors.newFixedThreadPool(reviewers);
        CountDownLatch ready = new CountDownLatch(reviewers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();

        int winners = 0;
        try {
            for (int i = 0; i < reviewers; i++) {
                boolean approve = i % 2 == 0;
                results.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return approve
                            ? reviewRepository.approve(
                                    held.paymentId(), UUID.randomUUID(), "approve", T1)
                            : reviewRepository.reject(
                                    held.paymentId(), UUID.randomUUID(), "reject", T1,
                                    failedEvent(held, T1));
                }));
            }

            ready.await();
            start.countDown();

            for (Future<Boolean> result : results) {
                if (result.get(30, TimeUnit.SECONDS)) {
                    winners++;
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(winners).isEqualTo(1);
        assertThat(auditCount(held.paymentId())).isEqualTo(1);

        String decision = jdbc.queryForObject(
                "SELECT decision FROM payment_manual_reviews WHERE payment_id = ?",
                String.class, held.paymentId());

        if ("APPROVE".equals(decision)) {
            assertThat(statusOf(held.paymentId())).isEqualTo("RISK_APPROVED");
            assertThat(outboxCount(held.paymentId())).isZero();
        } else {
            assertThat(statusOf(held.paymentId())).isEqualTo("RISK_REJECTED");
            assertThat(outboxCount(held.paymentId())).isEqualTo(1);
        }
    }

    @Test
    void failedOutboxWriteShouldRollBackStatusAndAudit() {
        Payment held = paymentAwaitingReview(T0);

        FailableObjectMapper.FAIL.set(true);

        assertThatThrownBy(() -> reviewRepository.reject(
                held.paymentId(), UUID.randomUUID(), "reject", T1, failedEvent(held, T1)))
                .isInstanceOf(IllegalStateException.class);

        FailableObjectMapper.FAIL.set(false);

        assertThat(statusOf(held.paymentId())).isEqualTo("RISK_REVIEW");
        assertThat(jdbc.queryForObject(
                "SELECT manual_review_decision FROM payments WHERE payment_id = ?",
                String.class, held.paymentId())).isNull();
        assertThat(auditCount(held.paymentId())).isZero();
        assertThat(outboxCount(held.paymentId())).isZero();

        // The payment is still reviewable after the failed attempt.
        assertThat(reviewRepository.approve(
                held.paymentId(), UUID.randomUUID(), "retry", T2)).isTrue();
    }

    @Test
    void auditTableShouldBeAppendOnlyAndUniquePerPayment() {
        Payment held = paymentAwaitingReview(T0);
        reviewRepository.approve(held.paymentId(), UUID.randomUUID(), "approved", T1);

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE payment_manual_reviews SET rationale = 'edited' WHERE payment_id = ?",
                held.paymentId()))
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM payment_manual_reviews WHERE payment_id = ?",
                held.paymentId()))
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO payment_manual_reviews
                    (review_id, payment_id, reviewer_id, decision, rationale, reviewed_at)
                VALUES (?, ?, ?, 'REJECT', 'duplicate', now())
                """, UUID.randomUUID(), held.paymentId(), UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseShouldRejectInconsistentManualReviewStates() {
        Payment held = paymentAwaitingReview(T0);

        // Status changes without a recorded manual decision violate V5.
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE payments SET status = 'RISK_APPROVED' WHERE payment_id = ?",
                held.paymentId()))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE payments SET status = 'RISK_REJECTED' WHERE payment_id = ?",
                held.paymentId()))
                .isInstanceOf(DataIntegrityViolationException.class);

        // A manual decision needs both fields.
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE payments SET manual_review_decision = 'APPROVE' WHERE payment_id = ?",
                held.paymentId()))
                .isInstanceOf(DataIntegrityViolationException.class);

        // Blank rationale is refused by the audit table.
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO payment_manual_reviews
                    (review_id, payment_id, reviewer_id, decision, rationale, reviewed_at)
                VALUES (?, ?, ?, 'APPROVE', '   ', now())
                """, UUID.randomUUID(), held.paymentId(), UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(statusOf(held.paymentId())).isEqualTo("RISK_REVIEW");
    }

    @Test
    void queueShouldListOnlyPaymentsAwaitingReviewOldestFirstWithPaging() {
        Payment first = paymentAwaitingReview(T0.plusSeconds(1));
        Payment second = paymentAwaitingReview(T0.plusSeconds(2));
        Payment third = paymentAwaitingReview(T0.plusSeconds(3));
        Payment decided = paymentAwaitingReview(T0.plusSeconds(4));
        reviewRepository.approve(decided.paymentId(), UUID.randomUUID(), "done", T1);

        ReviewQueuePage all = reviewRepository.findAwaitingReview(0, 10);

        assertThat(all.items()).extracting(ReviewQueueItem::paymentId)
                .containsExactly(first.paymentId(), second.paymentId(), third.paymentId());
        assertThat(all.totalElements()).isEqualTo(3);
        assertThat(all.items().get(0).riskReasonCode())
                .isEqualTo("AMOUNT_ABOVE_REVIEW_THRESHOLD");
        assertThat(all.items().get(0).awaitingReviewSince()).isEqualTo(T0.plusSeconds(1));

        ReviewQueuePage firstPage = reviewRepository.findAwaitingReview(0, 2);
        assertThat(firstPage.items()).hasSize(2);
        assertThat(firstPage.totalPages()).isEqualTo(2);

        ReviewQueuePage secondPage = reviewRepository.findAwaitingReview(1, 2);
        assertThat(secondPage.items()).extracting(ReviewQueueItem::paymentId)
                .containsExactly(third.paymentId());
    }

    @Test
    void riskApprovedPaymentShouldBeDiscoverableClaimableAndCompletable() {
        Payment held = paymentAwaitingReview(T0);

        // Held payments are not picked up by recovery.
        assertThat(paymentRepository.findDueOrderIds(T1, 5, 10))
                .doesNotContain(held.orderId());
        assertThat(paymentRepository.claimForProcessing(
                held.orderId(), T1, T1.plusSeconds(60), 5)).isEmpty();

        reviewRepository.approve(held.paymentId(), UUID.randomUUID(), "approved", T1);

        assertThat(paymentRepository.findDueOrderIds(T1, 5, 10))
                .contains(held.orderId());

        Payment claimed = paymentRepository
                .claimForProcessing(held.orderId(), T1, T1.plusSeconds(60), 5)
                .orElseThrow();

        assertThat(claimed.status()).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(claimed.attemptCount()).isEqualTo(1);
        assertThat(claimed.isManuallyApproved()).isTrue();
        assertThat(claimed.riskDecision()).isEqualTo(RiskDecision.REVIEW);

        // A concurrent recovery worker cannot claim it again.
        assertThat(paymentRepository.claimForProcessing(
                held.orderId(), T1, T1.plusSeconds(60), 5)).isEmpty();

        claimed.succeed(T2);
        paymentRepository.saveWithOutcome(claimed, new PaymentSucceededEvent(
                UUID.randomUUID(), T2, claimed.paymentId(), claimed.orderId(),
                claimed.merchantId(), claimed.customerId(), claimed.totalAmount()));

        assertThat(statusOf(held.paymentId())).isEqualTo("SUCCEEDED");
        assertThat(outboxCount(held.paymentId())).isEqualTo(1);
    }

    // ---- helpers -------------------------------------------------------

    private Payment paymentAwaitingReview(Instant heldAt) {
        UUID orderId = UUID.randomUUID();

        Payment payment = Payment.initiate(
                UUID.randomUUID(), orderId, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal("15000.00"),
                heldAt.minusSeconds(10));
        assertThat(paymentRepository.createIfAbsent(payment)).isTrue();

        Payment processing = paymentRepository
                .claimForProcessing(orderId, heldAt,
                        heldAt.plusSeconds(60), 5)
                .orElseThrow();
        processing.recordRiskAssessment(
                RiskDecision.REVIEW, "AMOUNT_ABOVE_REVIEW_THRESHOLD", heldAt);
        processing.holdForRiskReview(heldAt);
        paymentRepository.save(processing);

        return processing;
    }

    private PaymentFailedEvent failedEvent(Payment payment, Instant at) {
        return new PaymentFailedEvent(
                UUID.randomUUID(), at, payment.paymentId(), payment.orderId(),
                payment.merchantId(), payment.customerId(), payment.totalAmount());
    }

    private String statusOf(UUID paymentId) {
        return jdbc.queryForObject(
                "SELECT status FROM payments WHERE payment_id = ?", String.class, paymentId);
    }

    private int auditCount(UUID paymentId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM payment_manual_reviews WHERE payment_id = ?",
                Integer.class, paymentId);
        return count == null ? 0 : count;
    }

    private int outboxCount(UUID paymentId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM payment_outbox_events WHERE aggregate_id = ?",
                Integer.class, paymentId);
        return count == null ? 0 : count;
    }

    /** ObjectMapper that can be told to fail, to force a mid-transaction error. */
    static final class FailableObjectMapper extends ObjectMapper {

        static final AtomicBoolean FAIL = new AtomicBoolean(false);

        @Override
        public String writeValueAsString(Object value) throws JsonProcessingException {
            if (FAIL.get()) {
                throw new JsonProcessingException("forced serialization failure") {
                };
            }
            return super.writeValueAsString(value);
        }
    }

    @TestConfiguration
    static class TestJacksonConfiguration {

        @Bean
        ObjectMapper objectMapper() {
            ObjectMapper mapper = new FailableObjectMapper();
            mapper.registerModule(new JavaTimeModule());
            mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
            return mapper;
        }
    }
}