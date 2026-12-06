-- V5: manual risk review workflow.
-- Automated risk_* columns are intentionally left untouched.

ALTER TABLE payments
    ADD COLUMN manual_review_decision VARCHAR(16),
    ADD COLUMN manual_reviewed_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE payments
DROP CONSTRAINT chk_payments_status;

ALTER TABLE payments
    ADD CONSTRAINT chk_payments_status
        CHECK (
            status IN (
                       'INITIATED',
                       'PROCESSING',
                       'RETRYABLE',
                       'SUCCEEDED',
                       'FAILED',
                       'RISK_REJECTED',
                       'RISK_REVIEW',
                       'RISK_APPROVED'
                )
            );

ALTER TABLE payments
    ADD CONSTRAINT chk_payments_manual_review_decision
        CHECK (
            manual_review_decision IS NULL
                OR manual_review_decision IN ('APPROVE', 'REJECT')
            ),
    ADD CONSTRAINT chk_payments_manual_review_fields
        CHECK ((manual_review_decision IS NULL) = (manual_reviewed_at IS NULL)),
    ADD CONSTRAINT chk_payments_manual_review_requires_review
        CHECK (
            manual_review_decision IS NULL
                OR risk_decision = 'REVIEW'
            );

-- Replaces the V4 rule, which required every RISK_REJECTED row to have
-- risk_decision = 'REJECT' and would have blocked manual rejection.
-- COALESCE makes a NULL result fail instead of silently passing.
ALTER TABLE payments
DROP CONSTRAINT chk_payments_risk_status_consistency;

ALTER TABLE payments
    ADD CONSTRAINT chk_payments_risk_status_consistency
        CHECK (
            COALESCE(
                    CASE status
                        WHEN 'RISK_REJECTED' THEN
                            risk_decision = 'REJECT'
                                OR (risk_decision = 'REVIEW' AND manual_review_decision = 'REJECT')
                        WHEN 'RISK_REVIEW' THEN
                            risk_decision = 'REVIEW' AND manual_review_decision IS NULL
                        WHEN 'RISK_APPROVED' THEN
                            risk_decision = 'REVIEW' AND manual_review_decision = 'APPROVE'
                        ELSE TRUE
                        END,
                    FALSE)
            );

CREATE INDEX idx_payments_risk_review_queue
    ON payments (updated_at, payment_id)
    WHERE status = 'RISK_REVIEW';

CREATE INDEX idx_payments_risk_approved_recovery
    ON payments (created_at)
    WHERE status = 'RISK_APPROVED';

CREATE TABLE payment_manual_reviews
(
    review_id   UUID PRIMARY KEY,
    payment_id  UUID                     NOT NULL,
    reviewer_id UUID                     NOT NULL,
    decision    VARCHAR(16)              NOT NULL,
    rationale   VARCHAR(2000)            NOT NULL,
    reviewed_at TIMESTAMP WITH TIME ZONE NOT NULL,

    CONSTRAINT uq_payment_manual_reviews_payment
        UNIQUE (payment_id),
    CONSTRAINT fk_payment_manual_reviews_payment
        FOREIGN KEY (payment_id) REFERENCES payments (payment_id),
    CONSTRAINT chk_payment_manual_reviews_decision
        CHECK (decision IN ('APPROVE', 'REJECT')),
    CONSTRAINT chk_payment_manual_reviews_rationale
        CHECK (length(trim(rationale)) > 0)
);

CREATE INDEX idx_payment_manual_reviews_reviewer
    ON payment_manual_reviews (reviewer_id, reviewed_at DESC);

-- The audit trail is append-only.
CREATE FUNCTION prevent_payment_manual_review_change()
    RETURNS trigger
    LANGUAGE plpgsql
AS
$$
BEGIN
    RAISE EXCEPTION 'payment_manual_reviews is append-only';
END;
$$;

CREATE TRIGGER trg_payment_manual_reviews_append_only
    BEFORE UPDATE OR DELETE
ON payment_manual_reviews
    FOR EACH ROW
EXECUTE FUNCTION prevent_payment_manual_review_change();