package com.asterion.payment.api.error;

public class ReviewerIdentityException extends RuntimeException {

    public ReviewerIdentityException() {
        super("Authenticated token does not carry a valid reviewer identity");
    }
}