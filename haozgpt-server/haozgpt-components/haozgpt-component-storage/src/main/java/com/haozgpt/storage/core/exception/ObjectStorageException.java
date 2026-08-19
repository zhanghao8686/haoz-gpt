package com.haozgpt.storage.core.exception;

public final class ObjectStorageException extends RuntimeException {

    private final ObjectStorageErrorCode code;

    /**
     * 创建不携带底层敏感信息的对象存储异常。
     *
     * @param code 稳定错误码
     * @param message 脱敏错误消息
     */
    public ObjectStorageException(ObjectStorageErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    /**
     * 返回调用方可稳定判断的错误码。
     *
     * @return 对象存储错误码
     */
    public ObjectStorageErrorCode code() {
        return code;
    }
}
