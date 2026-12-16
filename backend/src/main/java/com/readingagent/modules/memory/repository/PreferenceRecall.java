package com.readingagent.modules.memory.repository;

import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Index explicit, current preferences by reading task at recall time. Never infer a preference value. */
public enum PreferenceRecall {
    HINT("提示|谜底|剧透|卡住"),
    RELATIONS("人物关系|角色关系|人物关联"),
    CHARACTERS("人名|人物|称谓|身世|称呼|本名"),
    TRANSLATION("古文|白话|文言|译文"),
    CONCEPT("学术|定义|概念|举例|例子"),
    TIMELINE("时间|年表|先后|年代|译注"),
    COMPARISON("传记|比较|分列|对比"),
    CLUES("线索|案件|探案|案情"),
    PROTOCOL("协议|请求|响应"),
    REVIEW("复习|提问|出题|问答");

    private static final Pattern PERSONAL = Pattern.compile("我|习惯|之前|上次|以前|希望|偏好|提醒过|怎么讲|按.*设定");
    private final Pattern words;
    private static final Pattern RECALL = Pattern.compile(
            "喜欢|偏好|习惯|提醒过|希望|我要求|我当时|之前设定|以前定过|怎么讲|哪个排前面|我设定|我曾说|我设置");
    private static final Pattern MIXED = Pattern.compile(
            "《|笔记|批注|划线|札记|原文|书中|帮我|请用|给我|记住|修改|改成|更改|忘掉|停用|删除|联网|推荐|并且|顺便|再帮");

    public static boolean explicitQuestion(String question) {
        return question != null && question.length() <= 80 && topic(question) != null
                && RECALL.matcher(question).find() && !MIXED.matcher(question).find()
                && question.matches("[^？?。；;]+(?:[？?]|吗|呢|怎样|什么|如何|怎么|哪种|哪些|多少|谁先)[。]?");
    }

    List<ReaderMemoryVO> current(List<ReaderMemoryVO> active) {
        var distinct = new java.util.LinkedHashMap<String,ReaderMemoryVO>();
        for (var item : active) {
            if (matches(item)) distinct.putIfAbsent(item.content().strip(),item);
            if (distinct.size() == 3) break;
        }
        return List.copyOf(distinct.values());
    }

    PreferenceRecall(String terms) {
        this.words = Pattern.compile(terms);
    }

    static PreferenceRecall topic(String question) {
        if (question == null || !PERSONAL.matcher(question).find()) return null;
        for (var slot : values()) if (slot.words.matcher(question).find()) return slot;
        return null;
    }

    List<ReaderMemoryVO> merge(String question, Long book, List<ReaderMemoryVO> newest,
                                List<ReaderMemoryVO> semantic, int limit) {
        ReaderMemoryVO best = null;
        int bestScore = 0;
        for (var memory : newest) {
            if (!matches(memory)) continue;
            if (book != null && !memory.bookIds().isEmpty() && !memory.bookIds().contains(book)) continue;
            int score = book != null && memory.bookIds().contains(book) ? 10 : 1;
            // A shared phrase is more specific than the broad task type. Keep newest on ties.
            var hints = words.matcher(question);
            String body = body(memory);
            while (hints.find()) if (body.contains(hints.group())) score++;
            if (score > bestScore) {
                best = memory;
                bestScore = score;
            }
        }
        if (best == null) return semantic;
        var result = new ArrayList<ReaderMemoryVO>();
        result.add(best);
        for (var candidate : semantic) {
            if (result.size() >= limit) break;
            if (!candidate.disabled() && !matches(candidate) && !candidate.id().equals(best.id())) result.add(candidate);
        }
        return List.copyOf(result);
    }

    private boolean matches(ReaderMemoryVO memory) {
        if (memory.disabled() || memory.type() != MemoryType.PREFERENCE_HINT) return false;
        String body = body(memory);
        if (this == CHARACTERS && RELATIONS.words.matcher(body).find()) return false;
        return words.matcher(body).find();
    }

    private static String body(ReaderMemoryVO memory) {
        return memory.content().replaceAll("《[^《》]+》", "");
    }
}
