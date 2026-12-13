package com.readingagent.modules.readingagent.model;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Private state. Only the display labels go to the client, never IDs or file hashes. */
public record ComparisonClarification(
        long questionId, boolean external, List<List<Edition>> editions, int slot, int firstChoice) {
    public record Edition(long id, String author, String filename, String hash) {}
    public record Reply(ComparisonClarification pending, String question, int choice) {
        private static final int CANCEL = -2;
        private static final int AMBIGUOUS = -1;

        public boolean cancelled() {
            return choice == CANCEL;
        }
    }

    private static final Pattern NUMBER = Pattern.compile(
            "(?:我)?(?:选择|选|要|用)?第?([1-5一二三四五两])(?:个版本|个|本|版|号|种)?(?:吧)?[。！!]?");

    public List<String> choices() {
        List<Edition> options = editions.get(slot);
        return IntStream.range(0, options.size()).mapToObj(i -> {
            Edition edition = options.get(i);
            String author = edition.author() == null || edition.author().isBlank() ? "作者未知" : edition.author();
            return (i + 1) + ". " + author + " · " + edition.filename();
        }).toList();
    }

    // No fuzzy matches: a new question must never be interpreted as an ordinal.
    public Reply resolve(String original, String text) {
        String value = text.strip();
        if (value.matches("(?:算了|取消|不比了|不用了|取消比较|取消对比)[。！!]?")) {
            return new Reply(this, original, Reply.CANCEL);
        }
        var number = NUMBER.matcher(value.replaceAll("\\s+", ""));
        if (number.matches()) {
            int index = "12345".indexOf(number.group(1));
            if (index < 0) index = "一二三四五".indexOf(number.group(1).replace('两', '二'));
            return new Reply(this, original, index < editions.get(slot).size() ? index : Reply.AMBIGUOUS);
        }
        String author = value.replaceFirst("^(?:作者是|作者[:：]|选择|选)\\s*", "").replaceFirst("[。！!]$", "");
        var options = editions.get(slot);
        int match = -1;
        for (int i = 0; i < options.size(); i++) {
            if (!author.isBlank() && author.equals(options.get(i).author())) {
                if (match >= 0) return new Reply(this, original, Reply.AMBIGUOUS);
                match = i;
            }
        }
        return match < 0 ? null : new Reply(this, original, match);
    }
}
