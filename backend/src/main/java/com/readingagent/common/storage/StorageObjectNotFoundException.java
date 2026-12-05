package com.readingagent.common.storage;

public class StorageObjectNotFoundException extends StorageException {

    public StorageObjectNotFoundException(String objectKey, Throwable cause) {
        super("Storage object not found: " + objectKey, cause);
    }
}
