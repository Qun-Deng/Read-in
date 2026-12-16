package com.readingagent.modules.readingagent.engine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** A generated claim is a proposal. Resolve its label and text against the actual prompt before display. */
final class FactAnswer {
    enum Status { SUPPORTED, PARTIAL, AMBIGUOUS, INSUFFICIENT }

    record Result(Status status, String text) {}

    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern SUFFIX = Pattern.compile("(.{2,360}?)\\s*\\[(C[1-9][0-9]*)][。.]?$");
    private static final Pattern PREFIX = Pattern.compile("^\\[(C[1-9][0-9]*)]\\s*[：:]?\\s*(.{2,360})$");
    private static final Pattern FOOTNOTE = Pattern.compile("\\[\\d{1,4}]|〔[一二三四五六七八九十百〇零0-9]{1,5}〕");
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    private final List<EvidenceItem> visible;
    private final LinkedHashSet<String> lines = new LinkedHashSet<>();
    private boolean incomplete;

    private FactAnswer(List<EvidenceItem> visible) {
        this.visible = visible;
    }

    static Result verify(String output, List<EvidenceItem> visible) {
        var verifier = new FactAnswer(visible);
        String text = output.strip();
        if (text.startsWith("```json") && text.endsWith("```") && text.length() > 10) {
            text = text.substring(7, text.length()-3).strip();
        }
        if (text.startsWith("{")) {
            try {
                var json = JSON.readTree(text);
                String state = json.path("status").asText();
                if ("AMBIGUOUS".equals(state)) {
                    return new Result(Status.AMBIGUOUS, "当前材料有多个可能的指代。请补充人名或选中相关句子。");
                }
                if (!"SUPPORTED".equals(state) && !"PARTIAL".equals(state)) return insufficient();
                verifier.incomplete = "PARTIAL".equals(state);
                var items = json.path("items");
                if (!items.isArray() || items.size() > 3) return insufficient();
                for (var item : items) {
                    String label = item.path("label").asText().strip();
                    if (label.matches("\\[C[1-9]\\d*]")) label = label.substring(1, label.length()-1);
                    if (item.has("anchor")) {
                        verifier.locate(label, item.path("anchor").asText(), item.path("answer").asText());
                    } else verifier.accept(label, item.path("quote").asText(), item.path("answer").asText());
                }
            } catch (JsonProcessingException badFormat) {
                return insufficient();
            }
        } else {
            // Compatibility for models that emit the previous plain quotation format.
            for (String line : text.split("\\R")) {
                if (line.isBlank()) continue;
                var suffix = SUFFIX.matcher(line.strip());
                var prefix = PREFIX.matcher(line.strip());
                if (suffix.matches()) verifier.accept(suffix.group(2), suffix.group(1), "");
                else if (prefix.matches()) verifier.accept(prefix.group(1), prefix.group(2), "");
                else verifier.incomplete = true;
            }
        }
        if (verifier.lines.isEmpty()) return insufficient();
        String answer = String.join("\n\n", verifier.lines);
        return verifier.incomplete
                ? new Result(Status.PARTIAL, answer + "\n\n其余部分在当前范围内还不能确认。")
                : new Result(Status.SUPPORTED, answer);
    }

    private void locate(String label, String anchor, String answer) {
        // Model offsets and rewritten quotes are not authoritative. A unique match within a
        // single *visible* passage lets the server render the source, including negations.
        String key = compact(anchor);
        if (key.length() >= 2 && key.length() <= 120) {
            for (var e : visible) {
                if (e.type() != EvidenceType.PASSAGE || !e.label().equals(label)) continue;
                String source = FOOTNOTE.matcher(e.text()).replaceAll("");
                StringBuilder flat = new StringBuilder();
                int[] offsets = new int[source.length()];
                for (int i = 0; i < source.length(); i++) {
                    char ch = source.charAt(i);
                    if (Character.isSpaceChar(ch) || Character.isWhitespace(ch)) continue;
                    offsets[flat.length()] = i;
                    flat.append(ch);
                }
                int at = flat.indexOf(key);
                if (at < 0 || at != flat.lastIndexOf(key)) break;
                int start = offsets[at], end = offsets[at + key.length()-1]+1;
                while (start>0 && !boundary(source.charAt(start-1))) start--;
                if (!boundary(source.charAt(end-1))) {
                    while (end<source.length() && !boundary(source.charAt(end++))) { }
                }
                String sentence = source.substring(start, end).strip();
                if (sentence.length() > 240) break;
                accept(label, sentence, answer);
                return;
            }
        }
        incomplete = true;
    }

    private static boolean boundary(char ch) {
        return "。！？；\n".indexOf(ch) >= 0;
    }

    private void accept(String label, String quote, String answer) {
        String clean = clean(quote);
        if (clean.length() < 2 || clean.length() > 240 || clean.contains("[") || clean.contains("]")
                || visible.stream().noneMatch(e -> e.type() == EvidenceType.PASSAGE && e.label().equals(label)
                && compact(e.text()).contains(compact(clean)))) {
            incomplete = true;
            return;
        }
        if (lines.size() >= 3) return;
        // A concise answer is optional. Reject reworded names, numbers and unsupported paraphrases,
        // but keep the verified basis instead of refusing a supported question.
        String shortAnswer = clean(answer);
        String lead = shortAnswer.length() >= 2 && shortAnswer.length() <= 48 && clean.contains(shortAnswer)
                && !clean.matches("(?s).*(?:不|无|未|莫|非|否|没|可能|也许|据说|猜测|如果|假如|似乎|恐怕|难道).*")
                && !shortAnswer.equals(clean) ? shortAnswer + "。原文：" : "";
        lines.add(lead + "“" + clean + "” [" + label + "]");
    }

    private static String clean(String value) {
        String text = FOOTNOTE.matcher(value).replaceAll("").strip();
        if (text.length() >= 2 && ((text.startsWith("“") && text.endsWith("”"))
                || (text.startsWith("「") && text.endsWith("」")) || (text.startsWith("\"") && text.endsWith("\"")))) {
            text = text.substring(1, text.length()-1).strip();
        }
        return text;
    }

    private static String compact(String value) {
        return SPACE.matcher(FOOTNOTE.matcher(value).replaceAll("")).replaceAll("");
    }

    private static Result insufficient() {
        return new Result(Status.INSUFFICIENT, GuardedReading.INSUFFICIENT);
    }
}
