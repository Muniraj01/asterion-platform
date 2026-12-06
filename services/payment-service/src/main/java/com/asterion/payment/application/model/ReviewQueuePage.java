package com.asterion.payment.application.model;

import java.util.List;

public record ReviewQueuePage(
        List<ReviewQueueItem> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
}