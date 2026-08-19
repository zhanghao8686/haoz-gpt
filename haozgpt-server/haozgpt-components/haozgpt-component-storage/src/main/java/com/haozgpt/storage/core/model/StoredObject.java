package com.haozgpt.storage.core.model;

public record StoredObject(
        StorageType storageType,
        String bucket,
        String objectKey,
        String contentType,
        long size,
        String etag) {
}
