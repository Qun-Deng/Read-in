package com.readingagent.modules.note.model;

import java.util.Arrays;
import java.util.stream.Collectors;

/** Stable legend for prompts that may contain the reader's own highlights. */
public final class HighlightGuidance {
    public static final String RULES = "划线只表示关注，不代表认同。颜色提示标记用途："
            + Arrays.stream(NoteColor.values()).map(NoteColor::intent).collect(Collectors.joining("、"))
            + "。紫色侧重欣赏表达；灰色用于理解上下文、人物或论证，不要当作重点；红色不等于明确反对。"
            + "黄色也可能是默认值。区分书中原话和读者批注，以明确批注为准，勿仅凭颜色推断立场或长期偏好。";

    private HighlightGuidance() {}
}
