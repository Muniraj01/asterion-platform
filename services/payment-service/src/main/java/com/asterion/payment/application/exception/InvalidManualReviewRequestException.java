package com.asterion.payment.application.exception;

public class InvalidManualReviewRequestException extends RuntimeException {

    public InvalidManualReviewRequestException(String message) {
        super(message);
    }
}