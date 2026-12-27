package com.cupk.research.documents;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ScholarlyP0StructureTest {
    @Test void captionsAndBiographiesAreClassifiedBeforeReferenceContinuation() {
        var result = parse(List.of(Map.of("page", 12, "method", "DEEPSEEK_OCR", "text",
                "## References\n[35] Jie Zhou. Deep recurrent models. 2016.\nimage_caption\n<center>Figure 3: Actual original caption.</center>\nAbout the Authors\nA. Author received the Ph.D. degree in 2020.")));
        var references = rows(result, "references");
        assertEquals(1, references.size());
        assertEquals("Jie Zhou. Deep recurrent models. 2016.", references.getFirst().get("raw"));
        assertTrue(rows(result, "blocks").stream().anyMatch(block -> "caption".equals(block.get("type")) && block.get("text").toString().contains("Figure 3")));
        assertTrue(rows(result, "blocks").stream().anyMatch(block -> block.get("text").toString().contains("received the Ph.D.")));
    }

    @Test void sourceBiographyWithoutAHeadingClosesTheLastReference() {
        var result = parse(List.of(Map.of("page", 5, "text", "References\n[30] A. Author. A real source. 2020.\nJohn Smith received the Ph.D. degree in geophysics from a university in 2018.\nHe is currently a professor.")));
        assertEquals("A. Author. A real source. 2020.", rows(result, "references").getFirst().get("raw"));
    }

    @Test void regionReplayAddsOnlyMissingEntryBeforeCaptionAndPreservesItsSourceRegion() {
        var source = Map.<String,Object>of("page", 12, "method", "DEEPSEEK_OCR", "ocrRaw",
                "## References\n[35] Jie Zhou. Real source. 2016.\nimage_caption\n<center>Figure 3: Original caption.</center>",
                "ocrRegions", List.of(Map.of("id", "region-36", "sourcePage", 12, "bbox", List.of(140, 815, 860, 925),
                        "rawText", "[35] Jie Zhou. Real source. 2016.\n[36] Muhua Zhu. Fast and accurate shift-reduce constituent parsing. 2013.")));
        var replayed = ResearchOcrPageReplay.replay(source);
        assertFalse(source.containsKey("text"));
        assertTrue(replayed.get("text").toString().indexOf("[36]") < replayed.get("text").toString().indexOf("image_caption"));
        var result = parse(List.of(replayed));
        var references = rows(result, "references");
        assertEquals(2, references.size());
        var last = references.getLast();
        assertEquals("region-36", last.get("regionId"));
        assertEquals("REGION_ONLY", last.get("coordinateCoverage"));
        assertEquals(List.of(140/999.0, 815/999.0, 860/999.0, 925/999.0), last.get("bbox"));
        assertFalse(last.get("raw").toString().contains("caption"));
        assertEquals(replayed.get("text"), ResearchOcrPageReplay.replay(replayed).get("text"));
    }

    @Test void conflictingRegionKeepsOriginalReferenceAndAllRawResponses() {
        var source = Map.<String,Object>of("page", 12, "method", "DEEPSEEK_OCR", "ocrRaw", "[35] Original source. 2016.",
                "ocrRegions", List.of(Map.of("id", "conflict", "bbox", List.of(10, 10, 900, 900), "rawText", "[35] A conflicting source. 2099.")));
        var replayed = ResearchOcrPageReplay.replay(source);
        assertEquals(source.get("ocrRaw"), replayed.get("ocrRaw"));
        assertEquals(source.get("ocrRegions"), replayed.get("ocrRegions"));
        assertTrue(replayed.get("text").toString().contains("Original source"));
        assertFalse(replayed.get("text").toString().contains("2099"));
        assertEquals(List.of("OCR_REGION_REFERENCE_CONFLICT:35"), replayed.get("ocrReplayIssues"));
    }

    @Test void superscriptOrdinalStaysOnItsPublicationLineOnlyWithAUniqueMatchingBase() {
        var start=line("Proceedings of the 21",.09,.863,.21);
        var suffix=line("st",.211,.858,.220);
        var end=line("International Conference on Testing",.225,.863,.49);
        var actual=PageLineNormalizer.normalize(List.of(suffix,start,end));
        assertEquals(List.of("Proceedings of the 21st International Conference on Testing"),
                actual.stream().map(b->b.get("text")).toList());
        for(var distant:List.of(line("th",.211,.858,.220),line("st",.55,.858,.56),line("st",.211,.825,.220))){
            assertEquals(2,PageLineNormalizer.normalize(List.of(distant,start)).size());
        }
        assertEquals(2,PageLineNormalizer.normalize(List.of(suffix,line("Sample 21",.09,.863,.21))).size());
        var words=List.of(suffix,line("Proceedings",.09,.863,.15),line("of",.154,.863,.165),
                line("the",.169,.863,.19),line("21",.194,.863,.21),end);
        assertEquals(actual.getFirst().get("text"),PageLineNormalizer.normalize(words).getFirst().get("text"));
        var ambiguous=new ArrayList<>(words);
        ambiguous.add(line("st",.212,.858,.221));
        assertTrue(PageLineNormalizer.normalize(ambiguous).stream()
                .noneMatch(b->b.get("text").toString().contains("21st")));
    }

    @Test void columnsAreReadWithinFullWidthBands() {
        var result = PageLineNormalizer.normalize(List.of(
                line("Left one", .1, .2, .45), line("Right one", .55, .2, .9),
                line("Left two", .1, .25, .45), line("Right two", .55, .25, .9),
                line("Full width heading", .1, .4, .9),
                line("Lower left one", .1, .5, .45), line("Lower right one", .55, .5, .9),
                line("Lower left two", .1, .55, .45), line("Lower right two", .55, .55, .9)));
        assertEquals(List.of("Left one", "Left two", "Right one", "Right two", "Full width heading",
                "Lower left one", "Lower left two", "Lower right one", "Lower right two"),
                result.stream().map(block -> block.get("text")).toList());
    }

    @Test void actualBook500ReferencesKeepAuthorsAndYearWithinTheirOwnColumn() throws Exception {
        Map<String,Object> fixture;
        try (var input = getClass().getResourceAsStream("/research/udl-bibliography-500-501.json")) {
            fixture = new ObjectMapper().readValue(input, new TypeReference<>() { });
        }
        assertEquals("f8237d393163900fa8e43210e680a3f987b45ccac7750b372e156fae3df0bf32", fixture.get("sha256"));
        var result = parse(rows(fixture, "pages"));
        var references = rows(result, "references");
        var first = references.stream().filter(ref -> ref.get("raw").toString().startsWith("Lakshminarayanan")).findFirst().orElseThrow();
        assertEquals("2017", first.get("year"));
        assertTrue(first.get("raw").toString().contains("deep ensembles"));
        assertFalse(first.get("raw").toString().contains("LeCun"));
        assertTrue(((List<?>) first.get("sourceBlockIds")).size() >= 5);
        assertTrue(references.stream().anyMatch(ref -> ref.get("raw").toString().startsWith("Lamb, A.")));
        assertEquals("Simple and scalable predictive uncer- tainty estimation using deep ensembles",first.get("titleCandidate"));
        assertEquals("SOURCE_RULES_CANDIDATE_REVIEW",first.get("titleStatus"));
        var source=(Map<String,Object>)first.get("titleSource");
        String raw=first.get("raw").toString();
        assertEquals(source.get("text"),raw.substring(((Number)source.get("rawStart")).intValue(),((Number)source.get("rawEnd")).intValue()));
        assertFalse(source.get("text").toString().contains("Neural Information"));
        assertEquals(2,((List<?>)source.get("blockIds")).size());
    }

    @Test void authorYearEntryContinuesAcrossPageHeadersWithoutInventedNumbers() {
        var result = parse(List.of(
                Map.of("page", 500, "lines", List.of(line("Bibliography", .1, .08, .8), line("First, A., & Second, B.", .1, .2, .45), line("(2017). An actual title with a", .12, .23, .45))),
                Map.of("page", 501, "lines", List.of(line("Bibliography", .1, .08, .8), line("cross-page continuation. Journal, 1–8.", .12, .2, .45), line("Next, C. (2020). Another title.", .1, .25, .45), line("501", .1, .98, .15)))));
        var references = rows(result, "references");
        assertEquals(2, references.size());
        var first = references.getFirst();
        assertEquals("2017", first.get("year"));
        assertTrue(first.get("raw").toString().contains("cross-page continuation"));
        assertFalse(first.get("raw").toString().contains("Bibliography"));
        assertTrue(rows(first, "regions").stream().anyMatch(region -> Integer.valueOf(501).equals(region.get("page"))));
        assertTrue(first.get("label").toString().contains("2017"));
        assertFalse(references.getLast().get("raw").toString().endsWith("501"));
    }

    private static Map<String,Object> parse(List<Map<String,Object>> pages) {
        return new ScholarlyStructureParser().fromPages("source", 2, pages);
    }
    private static Map<String,Object> line(String text, double left, double top, double right) {
        return Map.of("text", text, "fontSize", 10, "bbox", List.of(left, top, right, top + .015));
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> rows(Map<String,Object> value, String key) {
        return (List<Map<String,Object>>) value.getOrDefault(key, List.of());
    }
}
