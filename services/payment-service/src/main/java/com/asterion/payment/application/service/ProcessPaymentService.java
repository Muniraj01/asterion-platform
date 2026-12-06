package com.asterion.payment.application.service;

import com.asterion.events.PaymentFailedEvent;
import com.asterion.events.PaymentSucceededEvent;
import com.asterion.payment.application.model.PaymentProcessingResult;
import com.asterion.payment.application.model.RiskAssessmentResult;
import com.asterion.payment.application.port.in.ProcessPaymentUseCase;
import com.asterion.payment.application.port.out.PaymentProcessorPort;
import com.asterion.payment.application.port.out.PaymentRepository;
import com.asterion.payment.application.port.out.RiskAssessmentPort;
import com.asterion.payment.domain.model.Payment;
import com.asterion.payment.domain.model.RiskDecision;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public class ProcessPaymentService implements ProcessPaymentUseCase {

    private static final Logger log =
            LoggerFactory.getLogger(ProcessPaymentService.class);

    private final PaymentRepository paymentRepository;
    private final PaymentProcessorPort paymentProcessorPort;
    private final RiskAssessmentPort riskAssessmentPort;
    private final Clock clock;
    private final int maxAttempts;
    private final Duration baseRetryDelay;
    private final Duration maxRetryDelay;
    private final Duration processingLeaseDuration;

    public ProcessPaymentService(
            PaymentRepository paymentRepository,
            PaymentProcessorPort paymentProcessorPort,
            RiskAssessmentPort riskAssessmentPort,
            Clock clock,
            int maxAttempts,
            Duration baseRetryDelay,
            Duration maxRetryDelay,
            Duration processingLeaseDuration) {

        if (maxAttempts < 1) {
            throw new IllegalArgumentException(
                    "Maximum attempts must be at least one");
        }
        if (baseRetryDelay.isNegative() || baseRetryDelay.isZero()) {
            throw new IllegalArgumentException(
                    "Base retry delay must be positive");
        }
        if (maxRetryDelay.compareTo(baseRetryDelay) < 0) {
            throw new IllegalArgumentException(
                    "Maximum retry delay must not be less than base delay");
        }
        if (processingLeaseDuration.isNegative()
                || processingLeaseDuration.isZero()) {
            throw new IllegalArgumentException(
                    "Processing lease duration must be positive");
        }

        this.paymentRepository = paymentRepository;
        this.paymentProcessorPort = paymentProcessorPort;
        this.riskAssessmentPort = riskAssessmentPort;
        this.clock = clock;
        this.maxAttempts = maxAttempts;
        this.baseRetryDelay = baseRetryDelay;
        this.maxRetryDelay = maxRetryDelay;
        this.processingLeaseDuration = processingLeaseDuration;
    }

    @Override
    public void process(UUID orderId) {
        Instant now = clock.instant();
        Instant leaseUntil = now.plus(processingLeaseDuration);

        Payment payment = paymentRepository
                .claimForProcessing(orderId, now, leaseUntil, maxAttempts)
                .orElse(null);

        if (payment == null)
            return;

        if (!applyRiskDecision(payment))
            return;

        PaymentProcessingResult result;
        try {
            result = paymentProcessorPort.process(
                    payment, payment.paymentId().toString());
        } catch (RuntimeException exception) {
            recordTechnicalFailure(payment, exception);
            return;
        }

        Instant completedAt = clock.instant();

        if (result == PaymentProcessingResult.SUCCEEDED) {
            payment.succeed(completedAt);
            paymentRepository.saveWithOutcome(
                    payment, succeededEvent(payment, completedAt));
        } else {
            payment.fail(completedAt);
            paymentRepository.saveWithOutcome(
                    payment, failedEvent(payment, completedAt));
        }
    }

    /**
     * Returns true only when the payment is approved to proceed.
     * Existing decisions are reused across processing retries.
     */
    private boolean applyRiskDecision(Payment payment) {
        if (payment.isManuallyApproved()) {
            // A reviewer already approved this payment. Never re-run the automated
            // assessment or re-apply its REVIEW hold; resume at the processor.
            log.info("Resuming manually approved payment. paymentId={}, orderId={}",
                    payment.paymentId(), payment.orderId());
            return true;
        }
        if (payment.riskDecision() == null) {
            RiskAssessmentResult assessment = riskAssessmentPort.assess(payment);

            payment.recordRiskAssessment(
                    assessment.decision(), assessment.reasonCode(), clock.instant());

            if (assessment.decision() == RiskDecision.APPROVE) {
                // Persist approval before making the external processor call.
                paymentRepository.save(payment);
            }
        }

        Instant now = clock.instant();

        return switch (payment.riskDecision()) {
            case APPROVE -> true;

            case REJECT -> {
                payment.rejectForRisk(now);
                paymentRepository.saveWithOutcome(
                        payment, failedEvent(payment, now));

                log.warn("Payment rejected by risk policy. "
                                + "paymentId={}, orderId={}, reasonCode={}",
                        payment.paymentId(),
                        payment.orderId(),
                        payment.riskReasonCode());

                yield false;
            }

            case REVIEW -> {
                payment.holdForRiskReview(now);
                paymentRepository.save(payment);

                log.info("Payment held for risk review. "
                                + "paymentId={}, orderId={}, reasonCode={}",
                        payment.paymentId(),
                        payment.orderId(),
                        payment.riskReasonCode());

                yield false;
            }
        };
    }

    private void recordTechnicalFailure(
            Payment payment, RuntimeException exception) {
        Instant now = clock.instant();

        if (payment.attemptCount() >= maxAttempts) {
            payment.fail(now);

            log.error("Payment processing exhausted its retry limit. "
                            + "paymentId={}, orderId={}, attempts={}",
                    payment.paymentId(),
                    payment.orderId(),
                    payment.attemptCount(),
                    exception);

            paymentRepository.saveWithOutcome(
                    payment, failedEvent(payment, now));
        } else {
            Instant retryAt = now.plus(retryDelay(payment.attemptCount()));
            payment.scheduleRetry(retryAt, now);

            log.warn("Payment processing failed; retry scheduled. "
                            + "paymentId={}, orderId={}, attempts={}, retryAt={}",
                    payment.paymentId(),
                    payment.orderId(),
                    payment.attemptCount(),
                    retryAt,
                    exception);

            paymentRepository.save(payment);
        }
    }

    private PaymentSucceededEvent succeededEvent(
            Payment payment, Instant occurredAt) {
        return new PaymentSucceededEvent(
                UUID.randomUUID(),
                occurredAt,
                payment.paymentId(),
                payment.orderId(),
                payment.merchantId(),
                payment.customerId(),
                payment.totalAmount());
    }

    private PaymentFailedEvent failedEvent(
            Payment payment, Instant occurredAt) {
        return new PaymentFailedEvent(
                UUID.randomUUID(),
                occurredAt,
                payment.paymentId(),
                payment.orderId(),
                payment.merchantId(),
                payment.customerId(),
                payment.totalAmount());
    }

    private Duration retryDelay(int attemptCount) {
        long multiplier = 1L << Math.min(attemptCount - 1, 30);

        Duration delay;
        try {
            delay = baseRetryDelay.multipliedBy(multiplier);
        } catch (ArithmeticException exception) {
            return maxRetryDelay;
        }

        return delay.compareTo(maxRetryDelay) > 0
                ? maxRetryDelay
                : delay;
    }
}