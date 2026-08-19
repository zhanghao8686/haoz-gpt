package com.haozgpt.vector.core.model;

public record VectorSearchHit(
        long recordId,
        double distance,
        double similarity) {
}
