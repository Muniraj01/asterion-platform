package com.asterion.payment.application.port.in;

import com.asterion.payment.application.model.ReviewPaymentCommand;
import com.asterion.payment.application.model.ReviewPaymentResult;

public interface ReviewPaymentUseCase {

    ReviewPaymentResult review(ReviewPaymentCommand command);
}