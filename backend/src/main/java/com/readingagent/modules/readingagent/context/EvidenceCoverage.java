package com.readingagent.modules.readingagent.context;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import com.readingagent.modules.readingagent.context.EvidenceRegistry.RegisteredEvidence;

/** Reorders only previously authorized passages. Repeated content is deferred, not merged across locations. */
final class EvidenceCoverage {
    private static final Pattern ROLE = Pattern.compile("【(原文|译文|注释|评析|赏析|注解)】");

    static List<RegisteredEvidence> order(List<RegisteredEvidence> ranked,List<EvidenceRegistry.Need> needs,
                                          String question) {
        if (needs.isEmpty()) return ranked;
        var result=new LinkedHashSet<RegisteredEvidence>();
        var texts=new LinkedHashSet<String>();
        for (var need : needs) {
            var relevance = new PassageRelevance(need.aspect());
            int best=Integer.MIN_VALUE;
            RegisteredEvidence chosen=null;
            for (var entry : ranked) {
                var item=entry.item();
                int rank=need.labels().indexOf(item.label());
                if (rank<0) continue;
                int score = roleBoost(question,item.text()) + Math.min(5,relevance.score(item.text())) - rank*2;
                if (score>best) { chosen=entry; best=score; }
            }
            if (chosen!=null) {
                result.add(chosen);
                texts.add(chosen.item().text().strip());
            }
        }
        for (var entry : ranked) if (texts.add(entry.item().text().strip())) result.add(entry);
        return List.copyOf(result);
    }

    private static int roleBoost(String question,String text) {
        var m=ROLE.matcher(text);
        while (m.find()) if (question.contains(m.group(1))) return 5;
        return 0;
    }

    static String role(String source, int offset) {
        var matcher=ROLE.matcher(source);
        String role="未标注";
        while (matcher.find() && matcher.start()<=offset) role=matcher.group(1);
        return role;
    }
}
