package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.List;
import java.util.regex.Pattern;

/** A hint for retrieval only. A prior answer never counts as book evidence. */
record FollowUpQuery(String subject, List<String> names, String query, boolean clarify) {
    private static final Pattern PRONOUN = Pattern.compile("^(?:那么|那|后来|请问|接着|然后|再问一下)?[，, ]*(前者|后者|这个人|这位|此人|他|她|它)(?!们)");
    private static final Pattern SHORT = Pattern.compile("[\\p{IsHan}a-zA-Z0-9·]{1,16}");
    private static final Pattern IDENTITY = Pattern.compile("^(?:请问)?[「“]?([\\p{IsHan}a-zA-Z·]{2,10})[」”]?(?:是谁|是何人|是什么人|叫什么(?:名字)?|全名是什么)[？?。]?$");
    private static final Pattern CONTINUATION=Pattern.compile("那份|这个|这件|上一|前面|接着|第二项|最后一项|下一次|后面|把它|跟刚才");
    private static final Pattern CHANGE_TOPIC=Pattern.compile("^(?:换个话题|另外|顺便|接着问另|关于|再说说|至于)");

    static FollowUpQuery resolve(ResolvedScope scope, String raw, List<HistoryMessage> history) {
        var none = new FollowUpQuery(null, List.of(), raw, false);
        if (scope.level() != ScopeLevel.READ_SO_FAR || scope.selection() != null || !scope.spoilerGuard()
                || scope.graphAnchor() != null) return none;
        String question = raw.strip();
        if (CHANGE_TOPIC.matcher(question).find()) return none;
        var pronoun = PRONOUN.matcher(question);
        if (!pronoun.find()) {
            if (history.size()>=2 && CONTINUATION.matcher(question).find()) {
                var prior=history.get(history.size()-2);
                if ("USER".equals(prior.role()) && prior.content().length()<=60 && !CHANGE_TOPIC.matcher(prior.content()).find()) {
                    String hint=prior.content().strip().replaceAll("[？?。]$","");
                    return new FollowUpQuery(null,List.of(),hint+" "+question,false);
                }
            }
            return none;
        }
        var unresolved = new FollowUpQuery(null, List.of(), raw, true);
        if (history.size() < 2) {
            return question.substring(pronoun.end()).matches("(?:到底|究竟)?(?:是谁|指谁|叫什么|呢)[？?。]?")
                    ? unresolved : none;
        }
        var reply = history.getLast();
        var prior = history.get(history.size()-2);
        if (!"ASSISTANT".equals(reply.role()) || !"USER".equals(prior.role())) return none;
        String answer = reply.content().replaceAll("\\[[CNR]\\d+]", "").replace("*","").strip()
                .replaceFirst("[。！.!]$", "").strip();
        // Our verified answer format includes a short response followed by the cited original.
        int original = answer.indexOf("。原文：");
        if (original > 0) answer = answer.substring(0,original);
        String subject = null;
        if (answer.length() <= 40 && !answer.matches("(?s).*(无法|不确定|不能确认|可能|没有|不知道|不是|未能).*")) {
            String value = answer.replaceFirst("^.{0,18}?(?:指的是|叫做|就是|是|指|叫)", "").strip();
            String[] names = value.split("、|和|与|或者|或|以及");
            if (names.length > 2) return unresolved;
            if (names.length == 2 && SHORT.matcher(names[0]).matches() && SHORT.matcher(names[1]).matches()) {
                if ("前者".equals(pronoun.group(1))) subject = names[0];
                else if ("后者".equals(pronoun.group(1))) subject = names[1];
                else return unresolved;
            } else if (SHORT.matcher(value).matches()) subject = value;
        }
        var hints = new java.util.LinkedHashSet<String>();
        if (subject != null && !PRONOUN.matcher(subject).find()) hints.add(subject);
        var identity = IDENTITY.matcher(prior.content().strip());
        if (identity.matches() && !PRONOUN.matcher(identity.group(1)).find()) hints.add(identity.group(1));
        // A chain of pronouns may retain a single prior explicit subject, never an old assistant assertion.
        if (hints.isEmpty() && PRONOUN.matcher(prior.content().strip()).find()) {
            for (int i=history.size()-4;i>=Math.max(0,history.size()-8);i-=2) {
                var earlier=history.get(i);
                if (!"USER".equals(earlier.role())) break;
                String text=earlier.content().strip();
                var id=IDENTITY.matcher(text);
                if (id.matches() && !PRONOUN.matcher(id.group(1)).find() && !CHANGE_TOPIC.matcher(text).find()) {
                    hints.add(id.group(1));
                    break;
                }
                if (!PRONOUN.matcher(text).find()) break;
            }
        }
        // Keep the earlier name in an explicit rename question, without treating the alias as a verified fact.
        var rename = Pattern.compile("^([\\p{IsHan}·]{1,8}?)(?:后来|原来)?(?:改名|改字|改称|本名|原名|字|别号)(?:为|叫|是)?(?:什么|谁).*$")
                .matcher(prior.content().strip());
        if (rename.matches() && !PRONOUN.matcher(rename.group(1)).find()) hints.add(rename.group(1));
        if (hints.isEmpty()) return none;
        return new FollowUpQuery(hints.getFirst(), List.copyOf(hints),
                String.join(" ", hints) + " " + question.substring(pronoun.end()), false);
    }
}
