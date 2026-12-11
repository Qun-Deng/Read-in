package com.readingagent.modules.pipeline.parser;

public enum SectionRole {
    FRONT_MATTER("导读/前言"),
    BODY("正文"),
    BACK_MATTER("后记/附录");

    private final String displayLabel;

    SectionRole(String displayLabel) {
        this.displayLabel = displayLabel;
    }

    public String displayLabel() {
        return displayLabel;
    }
}
