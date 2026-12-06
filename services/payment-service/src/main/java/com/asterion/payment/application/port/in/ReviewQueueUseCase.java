package com.asterion.payment.application.port.in;

import com.asterion.payment.application.model.ReviewQueuePage;

public interface ReviewQueueUseCase {

    ReviewQueuePage getReviewQueue(int page, int size);
}