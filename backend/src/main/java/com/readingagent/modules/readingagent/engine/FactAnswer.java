package com.readingagent.modules.readingagent.engine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.readingagent.context.EvidenceSentence;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/** A generated claim is a proposal. Resolve its label and text against the actual prompt before display. */
final class FactAnswer {
    enum Status { SUPPORTED, PARTIAL, AMBIGUOUS, INSUFFICIENT }

    enum Reason { VERIFIED, PARTIAL, AMBIGUOUS, INSUFFICIENT, INVALID_OUTPUT, UNKNOWN_ID, UNSUPPORTED_CLAIM }
    record Result(Status status, String text, Reason reason) {}

    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern SUFFIX = Pattern.compile("(.{2,360}?)\\s*\\[(C[1-9][0-9]*)][。.]?$");
    private static final Pattern PREFIX = Pattern.compile("^\\[(C[1-9][0-9]*)]\\s*[：:]?\\s*(.{2,360})$");
    private static final Pattern FOOTNOTE = Pattern.compile("\\[\\d{1,4}]|〔[一二三四五六七八九十百〇零0-9]{1,5}〕");
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern GLOSS = Pattern.compile("[（(](?:\\d{1,3}|音[^()（）]{1,12})[）)]");
    private final List<EvidenceItem> visible;
    private final String question;
    private ClaimEvidence claim = ClaimEvidence.LEGACY;
    private final boolean needsAttribution;
    private static final Pattern REPORT_AFTER_EVENT = Pattern.compile(
            "(?:之后|以后|过后|完|后来|后[，,])[^。！？]{0,36}(?:说|报出|告诉|告知|表示|转述|喊|宣称|宣布|答复)");
    private static final Pattern ATTRIBUTION = Pattern.compile("说|问道|答道|告诉|报出|告知|转述|提到|喊|宣布|表示|称|回答|答复|曰|道[：:]");
    private final LinkedHashSet<String> lines = new LinkedHashSet<>();
    private boolean incomplete;
    private Reason rejected = Reason.UNSUPPORTED_CLAIM;

    private FactAnswer(List<EvidenceItem> visible, String question) {
        this.visible = visible;
        this.question = question;
        this.needsAttribution = REPORT_AFTER_EVENT.matcher(question).find();
    }

    static Result verify(String output, List<EvidenceItem> visible) {
        return verify(output, visible, "");
    }

    static Result verify(String output, List<EvidenceItem> visible, String question) {
        var verifier = new FactAnswer(visible, question);
        String text = output.strip();
        if (text.startsWith("```json") && text.endsWith("```") && text.length() > 10) {
            text = text.substring(7, text.length()-3).strip();
        }
        if (text.startsWith("{")) {
            try {
                var json = JSON.readTree(text);
                String state = json.path("status").asText();
                if ("AMBIGUOUS".equals(state)) {
                    return new Result(Status.AMBIGUOUS, "当前材料有多个可能的指代。请补充人名或选中相关句子。", Reason.AMBIGUOUS);
                }
                if ("INSUFFICIENT".equals(state)) return insufficient(Reason.INSUFFICIENT);
                if (!"SUPPORTED".equals(state) && !"PARTIAL".equals(state)) return insufficient(Reason.INVALID_OUTPUT);
                verifier.incomplete = "PARTIAL".equals(state);
                var items = json.path("items");
                if (!items.isArray() || items.isEmpty() || items.size() > 3) return insufficient(Reason.INVALID_OUTPUT);
                var sentences = new java.util.HashMap<String,EvidenceSentence>();
                for (var passage : visible) {
                    for (var atom : EvidenceSentence.split(passage)) sentences.put(atom.id(),atom);
                }
                for (var item : items) {
                    try {
                        verifier.claim = ClaimEvidence.from(item);
                    } catch (IllegalArgumentException malformed) {
                        verifier.incomplete = true;
                        verifier.rejected = Reason.INVALID_OUTPUT;
                        continue;
                    }
                    if (item.has("id")) {
                        var atom = sentences.get(item.path("id").asText().strip());
                        if (atom == null) {
                            verifier.rejected = Reason.UNKNOWN_ID;
                            verifier.incomplete = true;
                        } else {
                            verifier.accept(atom.label(), atom.text(), item.path("answer").asText());
                        }
                        continue;
                    }
                    String label = item.path("label").asText().strip();
                    if (label.matches("\\[C[1-9]\\d*]")) label = label.substring(1, label.length()-1);
                    if (item.has("anchor")) {
                        verifier.locate(label, item.path("anchor").asText(), item.path("answer").asText());
                    } else verifier.accept(label, item.path("quote").asText(), item.path("answer").asText());
                }
            } catch (JsonProcessingException badFormat) {
                return insufficient(Reason.INVALID_OUTPUT);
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
        if (verifier.lines.isEmpty()) return insufficient(verifier.rejected);
        if (verifier.lines.size() < com.readingagent.modules.rag.rerank.EvidencePlan.parse(question).needs().size()) {
            verifier.incomplete = true;
        }
        String answer = String.join("\n\n", verifier.lines);
        return verifier.incomplete
                ? new Result(Status.PARTIAL, answer + "\n\n其余部分在当前范围内还不能确认。",
                        verifier.rejected == Reason.UNKNOWN_ID ? Reason.UNKNOWN_ID : Reason.PARTIAL)
                : new Result(Status.SUPPORTED, answer, Reason.VERIFIED);
    }

    private void locate(String label, String anchor, String answer) {
        // Model offsets and rewritten quotes are not authoritative. A unique match within a
        // single *visible* passage lets the server render the source, including negations.
        String key = anchorKey(anchor);
        if (key.length() >= 2 && key.length() <= 120) {
            for (var e : visible) {
                if (e.type() != EvidenceType.PASSAGE || !e.label().equals(label)) continue;
                String source = FOOTNOTE.matcher(e.text()).replaceAll("");
                String found = null;
                for (String sentence : source.split("(?<=[。！？；\\n])")) {
                    String candidate = anchorKey(sentence);
                    if (!candidate.contains(key)) continue;
                    if (found != null) {
                        incomplete = true;
                        return;
                    }
                    found = sentence.strip();
                }
                if (found == null || found.length() > 240) break;
                accept(label, found, answer);
                return;
            }
        }
        incomplete = true;
    }

    private static String anchorKey(String value) {
        // Normalization is used for locating only. The displayed passage still comes from the source.
        return GLOSS.matcher(compact(value)).replaceAll("").replaceAll("[，,。！？：:；;“”‘’「」『』]", "");
    }

    private void accept(String label, String quote, String answer) {
        String clean = clean(quote);
        // An isolated line of dialogue does not by itself establish a post-event report.
        if ((needsAttribution && !ATTRIBUTION.matcher(clean).find())
                || !claim.supports(question, clean, needsAttribution)) {
            incomplete = true;
            return;
        }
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
        String lead = !claim.indirect(clean) && shortAnswer.length() >= 2 && shortAnswer.length() <= 48 && clean.contains(shortAnswer)
                && !clean.matches("(?s).*(?:不|无|未|莫|非|否|没|可能|也许|据说|猜测|如果|假如|似乎|恐怕|难道).*")
                && !shortAnswer.equals(clean) ? shortAnswer + (shortAnswer.matches(".*[。！？]$") ? "" : "。") + "原文：" : "";
        String qualifier = claim.speculative(clean) ? "原文中的推测：" : claim.indirect(clean) ? "原文中的说法：" : "";
        lines.add(qualifier + lead + "“" + clean + "” [" + label + "]");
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

    private static Result insufficient(Reason reason) {
        return new Result(Status.INSUFFICIENT, GuardedReading.INSUFFICIENT, reason);
    }
}
