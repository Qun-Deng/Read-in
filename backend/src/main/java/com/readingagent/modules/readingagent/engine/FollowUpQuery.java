package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.List;
import java.util.regex.Pattern;

/** A hint for retrieval only. A prior answer never counts as book evidence. */
record FollowUpQuery(String subject, String query, boolean clarify) {
    private static final Pattern PRONOUN = Pattern.compile("^(?:那么|那|后来|请问)?(前者|后者|这个人|此人|他|她|它)(?!们)");
    private static final Pattern SHORT = Pattern.compile("[\\p{IsHan}a-zA-Z0-9·]{1,16}");
    private static final Pattern IDENTITY = Pattern.compile("^(?:请问)?[「“]?([\\p{IsHan}a-zA-Z·]{2,10})[」”]?(?:是谁|是何人|是什么人)[？?。]?$");

    static FollowUpQuery resolve(ResolvedScope scope, String raw, List<HistoryMessage> history) {
        var none = new FollowUpQuery(null, raw, false);
        if (scope.level() != ScopeLevel.READ_SO_FAR || scope.selection() != null || !scope.spoilerGuard()
                || scope.graphAnchor() != null) return none;
        String question = raw.strip();
        var pronoun = PRONOUN.matcher(question);
        if (!pronoun.find()) return none;
        var unresolved = new FollowUpQuery(null, raw, true);
        if (history.size() < 2) {
            return question.substring(pronoun.end()).matches("(?:到底|究竟)?(?:是谁|指谁|叫什么|呢)[？?。]?")
                    ? unresolved : none;
        }
        var reply = history.getLast();
        var prior = history.get(history.size()-2);
        if (!"ASSISTANT".equals(reply.role()) || !"USER".equals(prior.role())) return none;
        String answer = reply.content().replaceAll("\\[[CNR]\\d+]", "").replace("*","").strip()
                .replaceFirst("[。！.!]$", "").strip();
        String subject = null;
        if (answer.length() <= 40 && !answer.matches("(?s).*(无法|不确定|不能确认|可能|没有|不知道|不是|未能).*")) {
            String value = answer.replaceFirst("^.{0,18}?(?:指的是|叫做|就是|是|指|叫)", "").strip();
            String[] names = value.split("、|和|与|或者|或|以及");
            if (names.length == 2 && SHORT.matcher(names[0]).matches() && SHORT.matcher(names[1]).matches()) {
                if ("前者".equals(pronoun.group(1))) subject = names[0];
                else if ("后者".equals(pronoun.group(1))) subject = names[1];
                else return unresolved;
            } else if (SHORT.matcher(value).matches()) subject = value;
        }
        var identity = IDENTITY.matcher(prior.content().strip());
        if (identity.matches() && !PRONOUN.matcher(identity.group(1)).find()) subject = identity.group(1);
        if (subject == null || PRONOUN.matcher(subject).find()) return none;
        return new FollowUpQuery(subject, subject + " " + question.substring(pronoun.end()), false);
    }
}
