package com.asterion.payment.api.dto;

import com.asterion.payment.application.model.ReviewQueuePage;

import java.util.List;

public record ReviewQueueResponse(
        List<ReviewQueueItemResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {

    public static ReviewQueueResponse from(ReviewQueuePage page) {
        return new ReviewQueueResponse(
                page.items().stream().map(ReviewQueueItemResponse::from).toList(),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages());
    }
}