package com.cupk.research.documents;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResearchPageOrderTest {
    private final ResearchStore store = mock(ResearchStore.class);
    private final ObjectMapper json = new ObjectMapper();
    private final ResearchDocuments documents = new ResearchDocuments(store, mock(ResearchModel.class),
            new RuntimeModelProperties(), json, new GrobidAdapter(""));

    private Map<String,Object> read(Map<String,Object> original) {
        int number = (int) original.get("page");
        String pageId = UUID.nameUUIDFromBytes(("book:" + number).getBytes(StandardCharsets.UTF_8)).toString();
        when(store.get("p", "paper", "book")).thenReturn(Map.of("pageCount", 541));
        when(store.get("p", "page", pageId)).thenReturn(original);
        return documents.page("p", "book", number);
    }

    @Test void cachedBookPageUsesTheSameColumnsAsReviewWithoutRewritingTheNativeLayer() throws Exception {
        Map<String,Object> page;
        try (var data = getClass().getResourceAsStream("/research/udl-bibliography-500-501.json")) {
            var fixture = json.readValue(data, new TypeReference<Map<String,Object>>() {});
            page = json.convertValue(((List<?>) fixture.get("pages")).getFirst(), new TypeReference<>() {});
        }
        assertEquals(500, page.get("page"));
        var fragments = json.convertValue(page.get("lines"), new TypeReference<List<Map<String,Object>>>() {});
        fragments.sort(Comparator.comparingDouble(l -> ((Number) ((List<?>) l.get("bbox")).get(3)).doubleValue()));
        String nativeText = String.join("\n", fragments.stream().map(l -> l.get("text").toString()).toList());
        page.put("nativeText", nativeText);
        page.put("text", nativeText);
        page.put("status", "TEXT_READY");
        page.put("parseRevision", 7);
        var before = json.valueToTree(page);
        var result = read(page);
        String text = result.get("text").toString();
        int title = text.indexOf("tainty estimation using deep ensembles.");
        assertTrue(text.indexOf("Lakshminarayanan") >= 0 && title > text.indexOf("Lakshminarayanan")
                && title < text.indexOf("LeCun, Y. A."), "Reader crossed the gutter inside a reference");
        assertEquals(new ReviewedPage(page).text(), text);
        assertEquals(nativeText, result.get("nativeText"));
        assertEquals(7, result.get("parseRevision"));
        assertEquals(before, json.valueToTree(page));
        verify(store, never()).put(anyString(), anyString(), anyString(), anyMap());
    }

    private Map<String,Object> fragment(String text, double left, double top) {
        return Map.of("text", text, "bbox", List.of(left, top, left + .32, top + .012));
    }

    private Map<String,Object> twoColumns() {
        var lines = List.of(fragment("left first", .08, .21), fragment("right first", .56, .21),
                fragment("left last", .08, .26), fragment("right last", .56, .26));
        String raw = "left first right first\nleft last right last";
        return new LinkedHashMap<>(Map.of("page", 13, "method", "PDF_TEXT", "status", "TEXT_READY",
                "text", raw, "nativeText", raw, "lines", lines));
    }

    @Test void doubleColumnReaderDoesNotCrossTheGutter() {
        var page = twoColumns();
        assertEquals("left first\nleft last\nright first\nright last", read(page).get("text"));
        assertEquals(page.get("nativeText"), page.get("text"));
    }

    @Test void missingOrSubstitutedGlyphsInCachedFragmentsCannotDisplacePublishedText() {
        var page = twoColumns();
        page.put("text", page.get("text") + " additional published sentence");
        assertEquals(page.get("text"), read(page).get("text"));
        var changed = twoColumns();
        changed.put("text", changed.get("text").toString().replace("last", "lost"));
        assertEquals(changed.get("text"), read(changed).get("text"));
    }

    @Test void reviewedAndOcrTextRetainTheirPublishedOffsets() {
        var reviewed = twoColumns();
        reviewed.put("reviewLines", List.of(Map.of("text", "human correction")));
        reviewed.put("text", "human correction");
        assertEquals(reviewed, read(reviewed));
        var ocr = twoColumns();
        ocr.put("method", "DEEPSEEK_OCR");
        ocr.put("text", "recognized evidence");
        assertEquals(ocr, read(ocr));
    }

    @Test void singleColumnAndUnpositionedInputsRetainSourceSpacing() {
        var page = twoColumns();
        page.put("lines", List.of(fragment("evidence", .09, .22), fragment("continued", .09, .28)));
        page.put("text", "evidence\r\n  continued");
        assertEquals("evidence\r\n  continued", read(page).get("text"));
        page.remove("lines");
        assertEquals(page, read(page));
    }

    private Map<String,Object> indexLine(String text, double left, double top) {
        return Map.of("text", text, "bbox", List.of(left, top, left + .12, top + .01));
    }

    @Test void theLastIndexEntryMayBeTheOnlyLineInTheSecondColumn() {
        var page = twoColumns();
        page.put("lines", List.of(indexLine("Index", .10, .06), indexLine("47", .70, .06),
                indexLine("corpus, 12", .16, .20), indexLine("volume, 7", .51, .20),
                indexLine("line, 13", .16, .22), indexLine("lists, 21", .16, .24),
                indexLine("proof, 22", .16, .26)));
        String original = "Index 47\ncorpus, 12 volume, 7\nline, 13\nlists, 21\nproof, 22";
        page.put("nativeText", original);
        page.put("text", original);
        String expected = "Index\n47\ncorpus, 12\nline, 13\nlists, 21\nproof, 22\nvolume, 7";
        assertEquals(expected, new ReviewedPage(page).text());
        assertEquals(expected, read(page).get("text"));
        assertEquals(original, page.get("nativeText"));
    }

    @Test void anIsolatedWideGapIsNotSufficientToSplitAnOrdinaryPage() {
        var page = twoColumns();
        page.put("lines", List.of(indexLine("Group A, 12", .16, .20), indexLine("Group B, 31", .51, .20),
                indexLine("line, 13", .16, .22), indexLine("lists, 21", .16, .24),
                indexLine("proof, 22", .16, .26)));
        String original = "Group A, 12 Group B, 31\nline, 13\nlists, 21\nproof, 22";
        page.put("nativeText", original);
        page.put("text", original);
        assertEquals(original, read(page).get("text"));
    }

    @Test void twoRowsOfTableCellsDoNotMakeASingleColumnPaperIntoTwoColumns() {
        var page = twoColumns();
        var rows = new ArrayList<Map<String,Object>>();
        rows.add(fragment("sample name", .08, .21));
        rows.add(fragment("parameter range", .56, .21));
        rows.add(fragment("local method", .08, .23));
        rows.add(fragment("interquartile range", .56, .23));
        for (double top : List.of(.24, .26, .28, .30, .32)) {
            rows.add(Map.of("text", "Ordinary prose fills the measure below the embedded table.",
                    "bbox", List.of(.08, top, .88, top + .012)));
        }
        page.put("lines", rows);
        String original = "sample name parameter range\nlocal method interquartile range\n"
                + "Ordinary prose fills the measure below the embedded table.\n".repeat(5);
        page.put("nativeText", original);
        page.put("text", original);
        assertEquals(original, read(page).get("text"));
    }
}
