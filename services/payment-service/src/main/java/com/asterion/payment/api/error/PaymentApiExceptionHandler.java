package com.asterion.payment.api.error;

import com.asterion.payment.application.exception.InvalidManualReviewRequestException;
import com.asterion.payment.application.exception.PaymentNotAwaitingReviewException;
import com.asterion.payment.application.exception.PaymentNotFoundException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
public class PaymentApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(PaymentNotFoundException.class)
    public ProblemDetail handleNotFound(PaymentNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND,
                "Payment not found", exception.getMessage());
    }

    @ExceptionHandler(PaymentNotAwaitingReviewException.class)
    public ProblemDetail handleNotAwaitingReview(
            PaymentNotAwaitingReviewException exception) {
        return problem(HttpStatus.CONFLICT,
                "Payment not awaiting review", exception.getMessage());
    }

    @ExceptionHandler(InvalidManualReviewRequestException.class)
    public ProblemDetail handleInvalidRequest(
            InvalidManualReviewRequestException exception) {
        return problem(HttpStatus.BAD_REQUEST,
                "Invalid review request", exception.getMessage());
    }

    @ExceptionHandler(ReviewerIdentityException.class)
    public ProblemDetail handleReviewerIdentity(ReviewerIdentityException exception) {
        return problem(HttpStatus.UNAUTHORIZED,
                "Invalid reviewer identity", exception.getMessage());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {

        Map<String, String> errors = exception.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.toMap(FieldError::getField,
                        error -> String.valueOf(error.getDefaultMessage()),
                        (first, second) -> first, LinkedHashMap::new)
                );

        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST,
                "Invalid review request", "Request validation failed");
        problem.setProperty("errors", errors);

        return handleExceptionInternal(exception, problem, headers, status, request);
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}