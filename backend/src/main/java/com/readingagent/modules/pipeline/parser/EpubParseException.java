package com.readingagent.modules.pipeline.parser;

public class EpubParseException extends RuntimeException {

    public EpubParseException(String message) {
        super(message);
    }

    public EpubParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
