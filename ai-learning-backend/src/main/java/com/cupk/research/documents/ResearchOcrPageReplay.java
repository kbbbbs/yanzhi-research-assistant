package com.cupk.research.documents;

import com.cupk.aiacademy.rag.ocr.OcrResultNormalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Replays retained source responses. A region can supplement missing numbered references. */
public final class ResearchOcrPageReplay {
    public static final String VERSION = "ocr-source-regions-v1";
    private static final Pattern ENTRY = Pattern.compile("(?m)^\\[(\\d+)]\\s*([^\\r\\n]+)");
    private static final Pattern CAPTION = Pattern.compile("(?im)^[\\t ]*(?:image_caption\\b|(?:<center>\\s*)?(?:figure|fig\\.|table|图|表)\\s*\\d)");
    private ResearchOcrPageReplay() { }

    public static Map<String,Object> replay(Map<String,Object> page) {
        var result = new LinkedHashMap<>(page);
        var normalizer = new OcrResultNormalizer();
        String text = normalizer.normalize(Objects.toString(page.get("ocrRaw"), "")).text();
        var entries = entries(text);
        var anchors = new LinkedHashMap<String,Object>();
        var issues = new ArrayList<String>();
        if (page.get("ocrRegions") instanceof List<?> regions) for (Object value : regions) {
            if (!(value instanceof Map<?,?> region)) continue;
            String raw = Objects.toString(region.get("rawText"), Objects.toString(region.get("text"), ""));
            if (raw.isBlank()) continue;
            String normalized = normalizer.normalize(raw).text();
            var additions = new ArrayList<String>();
            for (var candidate : entries(normalized).entrySet()) {
                String prior = entries.get(candidate.getKey());
                if (prior != null) {
                    if (!ScholarlyStructureParser.normalized(prior).equals(ScholarlyStructureParser.normalized(candidate.getValue())))
                        issues.add("OCR_REGION_REFERENCE_CONFLICT:" + candidate.getKey());
                    continue;
                }
                additions.add(candidate.getValue());
                entries.put(candidate.getKey(), candidate.getValue());
                var anchor = new LinkedHashMap<String,Object>();
                anchor.put("regionId", region.get("id"));
                anchor.put("coordinateCoverage", "REGION_ONLY");
                if (region.get("bbox") instanceof List<?> bbox && bbox.size() == 4)
                    anchor.put("bbox", bbox.stream().map(number -> ((Number) number).doubleValue() / 999.0).toList());
                anchors.put(candidate.getKey(), anchor);
            }
            if (!additions.isEmpty()) {
                var caption = CAPTION.matcher(text);
                int lastReference = -1;
                var numbered = ENTRY.matcher(text);
                while (numbered.find()) lastReference = numbered.start();
                int insertion = text.length();
                while (caption.find()) if (caption.start() > lastReference) { insertion = caption.start(); break; }
                text = text.substring(0, insertion).stripTrailing() + "\n" + String.join("\n", additions)
                        + (insertion < text.length() ? "\n" + text.substring(insertion).stripLeading() : "");
            }
        }
        result.put("text", text);
        result.put("ocrNormalizationVersion", VERSION);
        result.put("ocrRegionAnchors", anchors);
        if (!issues.isEmpty()) { result.put("ocrReplayIssues", issues); result.put("needsReview", true); }
        return result;
    }

    private static LinkedHashMap<String,String> entries(String text) {
        var starts = new ArrayList<Integer>();
        var labels = new ArrayList<String>();
        var matcher = ENTRY.matcher(text);
        while (matcher.find()) { starts.add(matcher.start()); labels.add(matcher.group(1)); }
        var result = new LinkedHashMap<String,String>();
        for (int index = 0; index < starts.size(); index++) {
            int end = index + 1 < starts.size() ? starts.get(index + 1) : text.length();
            String entry = text.substring(starts.get(index), end).strip();
            var caption = CAPTION.matcher(entry);
            if (caption.find()) entry = entry.substring(0, caption.start()).strip();
            result.put(labels.get(index), entry);
        }
        return result;
    }
}
