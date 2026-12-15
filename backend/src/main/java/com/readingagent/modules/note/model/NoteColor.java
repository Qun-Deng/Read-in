package com.readingagent.modules.note.model;

public enum NoteColor {
    YELLOW("核心观点"),
    BLUE("概念定义"),
    GREEN("实践方法"),
    RED("存疑 / 反驳"),
    PURPLE("佳句摘抄"),
    GRAY("辅助理解");

    private final String meaning;

    NoteColor(String meaning) {
        this.meaning = meaning;
    }

    public String intent() {
        return name() + "（" + meaning + "）";
    }
}
