package com.readingagent.modules.readingagent.engine;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Local numeric checks only; the verifier still receives the unmodified sentences. */
final class ClaimNumbers {
    private static final String DIGITS = "零一二三四五六七八九";
    private static final Pattern TOKEN = Pattern.compile(
            "(?<![A-Za-z_])([A-Za-z_][A-Za-z_-]*+[0-9][A-Za-z0-9_-]*)"
            + "|[0-9]+\\.[0-9]+[万亿]?|[0-9零〇一二两三四五六七八九十百千万亿]+");
    private static final Pattern UNIT = Pattern.compile(
            "个人|个月|小时|分钟|秒钟|星期|公里|厘米|毫米|公斤|千克|美元|万元|[a-zA-Z]+"
            + "|[%年月日号天周岁时分秒元角次章节页卷回篇人个名位座本册件只条张枚辆封间家把杯箱颗艘匹双对处场步里米克吨度倍层楼字]");
    private static final Pattern QUALIFIER = Pattern.compile(
            "(不超过|不少于|不多于|不低于|不高于|不到|不足|未满|超过|少于|多于|至少|至多|"
            + "不是|并非|没有|未|没|不|非|无|零下|负|[-−])\\h*(?:第\\h*)?\\z");
    private static final Pattern NEGATED_VERB = Pattern.compile("(?:没有|没|未|不)\\p{IsHan}{1,3}\\h*\\z");
    private static final Pattern PLACES = Pattern.compile(
            "(?:0?([1-9])千)?(?:0?([1-9])百)?(?:0?([1-9]?)十)?(?:0?([1-9]))?");

    private ClaimNumbers() {}

    static boolean supported(String evidence, String claim) {
        var required = values(claim);
        return required.isEmpty() || values(evidence).containsAll(required);
    }

    private record Value(String number, String unit, String qualifier) {}

    private static Set<Value> values(String input) {
        String text = Normalizer.normalize(input, Normalizer.Form.NFKC);
        var values = new HashSet<Value>();
        var tokens = TOKEN.matcher(text);
        var units = UNIT.matcher(text);
        while (tokens.find()) {
            String raw = tokens.group();
            boolean identifier = tokens.group(1) != null;
            int start = tokens.start();
            int end = tokens.end();
            while (start > 0 && text.charAt(start - 1) == ' ') start--;
            while (end < text.length() && text.charAt(end) == ' ') end++;
            String unit = !identifier && units.region(end, text.length()).lookingAt() ? units.group() : "";
            boolean ordinal = start > 0 && text.charAt(start - 1) == '第';
            if (!identifier && !ordinal && !numericContext(text, start, end, raw, unit)) continue;
            if (unit.equals("个人")) unit = "人";
            String number = identifier ? raw : canonical(raw);
            values.add(new Value(ordinal ? "第" + number : number, unit, qualifier(text, start)));
        }
        return values;
    }

    // A lone Han digit in prose is often part of a word, not a quantity.
    private static boolean numericContext(String text, int start, int end, String raw, String unit) {
        if (raw.equals("万一") || raw.equals("三三两两") || raw.equals("千千万万")) return false;
        if (raw.equals("一") && (text.startsWith("时间", end) || text.startsWith("时之", end))) return false;
        if (raw.equals("十") && unit.equals("分") && end + 1 < text.length()
                && Character.isIdeographic(text.charAt(end + 1))) return false;
        if (!unit.isEmpty() || Character.isDigit(raw.charAt(0))) return true;
        if (raw.length() > 1 && !raw.equals("千万") && !raw.equals("一一")) return true;
        boolean left = start == 0 || !Character.isIdeographic(text.charAt(start - 1))
                || "是为共计有剩达".indexOf(text.charAt(start - 1)) >= 0;
        return left && (end == text.length() || !Character.isIdeographic(text.charAt(end)));
    }

    private static String qualifier(String text, int start) {
        String prefix = text.substring(Math.max(0, start - 10), start);
        var match = QUALIFIER.matcher(prefix);
        if (match.find()) {
            return switch (match.group(1)) {
                case "-", "−", "零下", "负" -> "-";
                case "不是", "并非", "没有", "未", "没", "不", "非", "无" -> "否";
                default -> match.group(1);
            };
        }
        return NEGATED_VERB.matcher(prefix).find() ? "否" : "";
    }

    private static String canonical(String raw) {
        var digits = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            int digit = switch (c) {
                case '两' -> 2;
                case '〇' -> 0;
                default -> DIGITS.indexOf(c);
            };
            digits.append(digit < 0 ? c : (char) ('0' + digit));
        }
        String number = digits.toString();
        // Keep digit strings (including leading zeroes) and decimals intact.
        if (number.indexOf('.') >= 0 || number.chars().allMatch(Character::isDigit)) return number;
        // Colloquial 一百二 is not an explicit 一百零二.
        int last = number.length() - 1;
        if (last > 0 && "百千万亿".indexOf(number.charAt(last - 1)) >= 0
                && Character.isDigit(number.charAt(last))) return raw;
        long value = scaled(number, 0);
        return value < 0 ? raw : Long.toString(value);
    }

    // Split at 亿, then 万. Each remaining section must fit four decimal places.
    private static long scaled(String number, int level) {
        if (level == 2) return section(number);
        int split = number.indexOf("亿万".charAt(level));
        if (split < 0) return scaled(number, level + 1);
        long high = split == 0 ? 1 : scaled(number.substring(0, split), level + 1);
        long low = scaled(number.substring(split + 1), level + 1);
        long scale = level == 0 ? 100_000_000 : 10_000;
        if (high <= 0 || low < 0 || low >= scale) return -1;
        return high * scale + low;
    }

    private static int section(String number) {
        if (number.isEmpty()) return 0;
        if (number.equals("千")) return 1000;
        if (number.equals("百")) return 100;
        if (number.length() <= 4 && number.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(number);
        }
        var places = PLACES.matcher(number);
        if (!places.matches()) return -1;
        int value = 0;
        for (int i = 1; i <= 4; i++) {
            String digit = places.group(i);
            value = value * 10 + (digit == null ? 0 : digit.isEmpty() ? 1 : digit.charAt(0) - '0');
        }
        return value;
    }
}
