package com.cupk.research.documents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ScientificClaimValidatorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ScientificClaimValidator validator = new ScientificClaimValidator(json);

    @Test void aNumberCannotMoveFromDaysToHours() throws Exception {
        var result = validate("训练使用8块P100 GPU，耗时3.5小时", "Training took 3.5 days on 8 P100 GPUs.");
        assertTrue(result.accepted().isEmpty());
        assertEquals("NUMBER_ROLE_MISMATCH", result.checks().getFirst().get("code"));
    }

    @Test void optimizerValuesCannotBeSwappedBetweenBetaParameters() throws Exception {
        var result = validate("β1为0.98，β2为0.9", "The Adam optimizer uses beta1 = 0.9 and beta2 = 0.98.");
        assertTrue(result.accepted().isEmpty());
        assertEquals("NUMBER_ROLE_MISMATCH", result.checks().getFirst().get("code"));
    }

    @Test void matchingUnitsAndParameterRolesRemainSupported() throws Exception {
        assertEquals(1, validate("训练使用8块P100 GPU，耗时3.5天", "Training took 3.5 days on 8 P100 GPUs.").accepted().size());
        assertEquals(1, validate("β1为0.9，β2为0.98", "The Adam optimizer uses beta1 = 0.9 and beta2 = 0.98.").accepted().size());
    }

    @Test void theSameNumericSuffixCannotSubstituteAnotherGpuModelInChineseText() throws Exception {
        var result = validate("使用8块A100显卡", "Training took 3.5 days on 8 P100 GPUs.");
        assertTrue(result.accepted().isEmpty());
        assertEquals("NUMBER_ROLE_MISMATCH", result.checks().getFirst().get("code"));
    }

    @Test void unicodeMinusDoesNotSupportAPositiveValue() {
        assertFalse(ScientificNumbers.covered("The value is 0.8", "The value is −0.8"));
        assertTrue(ScientificNumbers.covered("The value is -0.8", "The value is −0.8"));
    }

    @Test void groupedThousandsAndChineseDigitYearsKeepTheirNumericIdentity() {
        assertTrue(ScientificNumbers.covered("训练100000步", "We trained for 100,000 steps."));
        assertTrue(ScientificNumbers.covered("2017年", "二〇一七年"));
        assertFalse(ScientificNumbers.covered("7年", "二〇一七年"));
    }

    @Test void fractionalCitationCannotSilentlyBecomeAnotherIntegerLabel() throws Exception {
        String response = "{\"claims\":[{\"text\":\"使用8块P100 GPU\",\"citation\":1.9,\"quote\":\"Training took 3.5 days on 8 P100 GPUs.\"}]}";
        var result = validator.validate(response, List.of(source("Training took 3.5 days on 8 P100 GPUs.")), Set.of("paper"), 1);
        assertTrue(result.accepted().isEmpty());
        assertEquals("CITATION_OUT_OF_RANGE", result.checks().getFirst().get("code"));
    }

    @Test void layoutMatchingPreservesLigaturesAndWrappedWordsInTheReturnedOriginal() {
        String original = "An efﬁcient transduc-\ntive method uses 8 GPUs.";
        var match = ScientificQuoteMatcher.find(original, "An efficient transductive method uses 8 GPUs.");
        assertNotNull(match);
        assertEquals(original, match.original());
        assertEquals(original, original.substring(match.start(), match.end()));
        assertNull(ScientificQuoteMatcher.find(original, "An efficient transductive method uses 9 GPUs."));
        assertNull(ScientificQuoteMatcher.find("x^2 = 8", "x2 = 8"));
    }

    @Test void malformedJsonAndEmptyClaimsHaveDifferentDecisions() {
        assertEquals("INVALID_JSON", validator.validate("broken", List.of(), Set.of(), 1).checks().getFirst().get("code"));
        assertEquals("NO_CLAIMS", validator.validate("{\"claims\":[]}", List.of(), Set.of(), 1).checks().getFirst().get("code"));
    }

    @Test void realSeventhVersionClaimUsesTrustedSourceMetadata() throws Exception {
        var result = validate("第七版报告同样表示big模型在8块P100 GPU上训练了3.5天。", "Training took 3.5 days on 8 P100 GPUs.");
        assertEquals(1, result.accepted().size());
        assertEquals("ACCEPTED", result.checks().getFirst().get("code"));
    }

    @Test void equivalentChineseAndArabicOrdinalVersionLabelsAreVerified() throws Exception {
        for (String version : List.of("第7版", "第 七 版", "第七版本", "第7个版本", "版本7", "版本七")) {
            var result = validate(version + "报告使用8块P100 GPU。", "Training took 3.5 days on 8 P100 GPUs.");
            assertEquals(1, result.accepted().size(), version);
        }
    }

    @Test void wrongOrdinalVersionsAreRejectedEvenWhenTheirDigitIsInTheGpuQuote() throws Exception {
        for (String version : List.of("第六版", "第6版", "第八版", "第8版", "版本八")) {
            var result = validate(version + "报告使用8块P100 GPU。", "Training took 3.5 days on 8 P100 GPUs.");
            assertTrue(result.accepted().isEmpty(), version);
            assertEquals("SOURCE_VERSION_MISMATCH", result.checks().getFirst().get("code"), version);
        }
    }

    @Test void ordinalVersionExemptionDoesNotPermitAnUnquotedExperimentYear() throws Exception {
        var result = validate("第七版在WMT 2014英语到德语翻译任务中，大型Transformer模型训练使用了8块P100 GPU，耗时3.5天。",
                "Training took 3.5 days on 8 P100 GPUs.");
        assertTrue(result.accepted().isEmpty());
        assertEquals("NUMBER_UNSUPPORTED", result.checks().getFirst().get("code"));
        assertEquals(Set.of("2014"), result.checks().getFirst().get("unsupportedNumbers"));
    }

    @Test void ordinaryExperimentOrdinalsKeepTheScientificNumberGuard() throws Exception {
        var result = validate("第七次实验使用8块P100 GPU。", "Training took 3.5 days on 8 P100 GPUs.");
        assertTrue(result.accepted().isEmpty());
        assertEquals("NUMBER_UNSUPPORTED", result.checks().getFirst().get("code"));
    }

    @Test void explicitOneToOneRelationshipsDoNotBecomeTheIntegerEleven() {
        assertTrue(ScientificNumbers.covered("正反映射一一对应", "a one-to-one correspondence"));
        assertTrue(ScientificNumbers.covered("建立一一映射", "a one-to-one mapping"));
        assertTrue(ScientificNumbers.covered("2026年", "二〇二六年"));
        assertFalse(ScientificNumbers.covered("2016年", "二〇二六年"));
        assertFalse(ScientificNumbers.covered("11", "a one-to-one correspondence"));
    }

    private ScientificClaimValidator.Result validate(String text, String quote) throws Exception {
        String response = json.writeValueAsString(Map.of("claims", List.of(Map.of("text", text, "quote", quote, "citation", 1))));
        return validator.validate(response, List.of(source(quote)), Set.of("paper"), 1);
    }

    private Map<String,Object> source(String text) {
        return Map.of("paperId", "paper", "sourceVersion", "1706.03762v7", "page", 8, "text", text);
    }
}
