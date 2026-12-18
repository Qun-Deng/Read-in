package com.readingagent.modules.readingagent.engine;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaimNumbersTest {
    @ParameterizedTest
    @CsvSource({
            "有两个孩子, 有２个孩子",
            "两个人走过十三座桥, 2人走过13座桥",
            "两百元, 200元",
            "十, 10",
            "百, 100",
            "千, 1000",
            "万, 10000",
            "亿, 100000000",
            "十一岁, 11岁",
            "第三十章, 第３０章",
            "一千零五十本, 1050本",
            "十二万三千四百五十六人, 123456人",
            "两亿零三万零五元, 200030005元",
            "一亿零三千万零六百零二元, 130000602元",
            "三千五百万, 35000000",
            "２万元, 两万元",
            "二〇二四年十二月三十一日, 2024年12月31日",
            "一九八四年, １９８４年",
            "二零二六年, 2026 年",
            "编号ＡＢ－０１３＿Ｃ, 编号AB-013_C",
            "３．５公里, 3.5公里",
            "并非三年, 不是3年",
            "没有等两个月, 没等2个月",
            "气温负三度, 气温－３度",
            "气温零下三度, 气温-3度"
    })
    void equivalentSpellingsWorkInBothDirections(String source, String claim) {
        assertTrue(ClaimNumbers.supported(source, claim));
        assertTrue(ClaimNumbers.supported(claim, source));
    }

    @ParameterizedTest
    @CsvSource({
            "13, 3",
            "三十, 三",
            "十三座桥, 三座桥",
            "走过十三座桥，等了三年。, 走过3座桥",
            "两百个人, 两个人",
            "一百二, 102",
            "两亿人, 2万人",
            "二〇二三年, 3年",
            "三年, 3个月",
            "三小时, 三分钟",
            "第三章, 三章",
            "3.5公里, 3公里",
            "A13, 13",
            "AB-013_C, AB-13_C",
            "AB-013_C, 013",
            "A13, A3",
            "三年, 不是三年",
            "没有等三年, 等了3年",
            "不到两百人, 200人",
            "不超过三次, 不少于3次",
            "-3度, 3度",
            "零下三度, 三度"
    })
    void differentValuesOrContextsAreNotInterchangeable(String source, String claim) {
        assertFalse(ClaimNumbers.supported(source, claim));
        assertFalse(ClaimNumbers.supported(claim, source));
    }

    @ParameterizedTest
    @CsvSource({
            "一直在等, 1",
            "万一迟到了, 10001",
            "三三两两地散去, 3322",
            "千万别走, 10000000"
    })
    void wordsCannotSupplyNumbers(String source, String claim) {
        assertFalse(ClaimNumbers.supported(source, claim));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "他一直在等。", "万一迟到了呢？", "另一扇门", "两难之中", "他们一起出发。", "十分担心",
            "千万别走。", "一时间没了主意", "三三两两地散去", "千千万万的念头"
    })
    void ignoresNonNumericProse(String claim) {
        assertTrue(ClaimNumbers.supported("原文没有数字。", claim));
    }

    @ParameterizedTest
    @ValueSource(strings = {"一直等了三年", "万一要等3年", "他等了3年，走过十三座桥"})
    void checksAllQuantitiesAcrossSourcesWithoutRequiringAllSourceDetails(String claim) {
        String evidence = "走过十三座桥。\n他等了三年。";
        assertTrue(ClaimNumbers.supported(evidence, claim));
        assertFalse(ClaimNumbers.supported(evidence, claim + "，见了两个人"));
    }
}
