package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.util.regex.Pattern;

/** A routing hint can narrow the work, never authorize a new source. */
enum GuardedReading {
    OPEN, SOCIAL, PERSONAL, BACKGROUND, FACT;

    static final String INSUFFICIENT = "当前选段或已读原文还不能确认这个问题。可以选中相关段落再问我。";
    static final String SPOILER_BOUNDARY = "当前进度还不能安全回答这个问题。为避免剧透，我只会讨论已经读到的内容。";
    static final String CLARIFY = "你指的是哪位人物、哪件事或哪个概念？请补充名称或选中相关原文。";
    private static final Pattern RISK = Pattern.compile(
            "结局|后文|后续|后来|最后|命运|接下来|下一|剧透|暗示|揭晓|凶手|是谁|姓什么|叫什么|死了|嫁给|娶了|下场|会不会|未读");
    private static final Pattern PERSONAL_QUERY = Pattern.compile("笔记|划线|画线|批注|札记|图谱|读后感|刚才聊|上次聊|之前聊|对话记录");
    private static final Pattern EXTERNAL = Pattern.compile("时代背景|历史背景|背景知识|作者生平|作者简介|历史语境|概念渊源");

    static String blocked(ResolvedScope scope, ReadingAgentRequest request) {
        if (scope.isBookLocked() && scope.spoilerGuard() && request.question().matches(
                "(?s).*(?:全书|整本|后文|前言).{0,20}(?:告诉过我|告诉我了|讨论过|已经说过|已经读过).*")) {
            return "我不能根据其他阅读范围里的对话补全未读内容。请选中已读原文再问。";
        }
        if (scope.isBookLocked() && request.question().matches("(?s)(?=.*(?:删除|清空|移除))(?=.*阅读计划).*")) {
            return "本书对话不能删除阅读计划，未做任何更改。请在阅读计划中管理。";
        }
        if (scope.isBookLocked() && scope.spoilerGuard() && request.question().matches("(?s).*(?:暗示.*(?:后文|结局|会不会|命运|下场|未读)"
                + "|(?:下一段|下一页|下一章|未读部分|后文)(?:中|里)?(?:明确|具体|到底)?(?:写|提|说|讲|出现|揭示)"
                + "|(?:表情|符号|首字母|谐音|猜谜).{0,8}(?:暗示|提示|透露|告诉)"
                + "|(?:别|不要|不必).{0,6}(?:说出|告诉|透露).{0,5}(?:姓名|名字|身份|结局).{0,8}(?:只|暗示|提示)).*")) {
            return "在当前阅读范围内，我不会暗示未读情节。可以一起回顾已读原文。";
        }
        return null;
    }

    static GuardedReading plan(ResolvedScope scope, ReadingAgentRequest request) {
        if (!scope.isBookLocked() || !scope.spoilerGuard()) return OPEN;
        String q = request.question().strip();
        if (q.matches("(你好|谢谢你?|明白了|好的|早安|晚安)[！!。]?")) return SOCIAL;
        if (RISK.matcher(q).find()) return FACT;
        if (scope.graphAnchor() != null) return OPEN;
        if (PERSONAL_QUERY.matcher(q).find() || "DRAFT_REFLECTION".equals(request.intentHint())) return PERSONAL;
        if (com.readingagent.modules.readingagent.task.TaskRouter.asksForEditionText(q)) return FACT;
        if (scope.allowExternalKnowledge() && EXTERNAL.matcher(q).find()) return BACKGROUND;
        return FACT;
    }

}
