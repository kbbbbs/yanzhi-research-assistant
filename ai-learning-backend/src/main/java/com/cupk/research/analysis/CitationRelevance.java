package com.cupk.research.analysis;

import java.util.*;
import java.util.regex.Pattern;

/** Rule-based reading priority. Categories are cues, not verified author intent. */
public final class CitationRelevance {
    private CitationRelevance() { }
    private static final Pattern METHOD = Pattern.compile("(?i)\\bwe\\s+(?:use|adopt)\\b|\\bbuild\\s+on\\b|\\bfollow(?:ing)?\\b|\\bbased\\s+on\\b|我们采用|我们使用|沿用|基于.{0,30}方法|采用.{0,30}(?:算法|方法|机制)");
    private static final Pattern EXPERIMENT = Pattern.compile("(?i)\\bcompar(?:e[ds]?|ison)\\s+(?:with|to)\\b|\\bbaselines?\\b|\\boutperform|实验对比|相比|对照实验|基线|比较");
    private static final Pattern BACKGROUND = Pattern.compile("(?i)\\boverview\\b|\\brelated work\\b|\\bprior work\\b|\\bbackground\\b|\\bprevious studies\\b|综述|相关工作|背景");

    public static List<Map<String,Object>> rank(Map<String,Object> paper) {
        var anchors = new CitationAnchors(paper);
        var result = new ArrayList<Map<String,Object>>();
        for (var reference : maps(paper.get("references"))) {
            var item = new LinkedHashMap<>(reference);
            if(text(reference,"title").isBlank() || text(reference,"title").equals(text(reference,"raw"))) {
                String printed=CitationGraph.printedReferenceTitle(reference);
                if(!printed.isEmpty())item.put("title",printed);
            }
            String edition=CitationWorks.version(reference);
            String parsed=text(reference,"arxivId");
            if(!edition.isEmpty() && (parsed.isBlank() || parsed.equalsIgnoreCase(edition)
                    || parsed.equalsIgnoreCase(edition.replaceFirst("(?i)v[1-9]\\d*$",""))))
                item.put("arxivId",edition);
            var evidence = new ArrayList<Map<String,Object>>();
            int score = 0;
            String category = "UNKNOWN";
            for (var snippet : anchors.contexts(reference)) {
                String cue=text(snippet,"category");
                int found=switch(cue) {
                    case "METHOD_DEPENDENCY" -> 100;
                    case "EXPERIMENTAL_COMPARISON" -> 80;
                    case "BACKGROUND" -> 20;
                    default -> 0;
                };
                var source=Map.of("blockId",snippet.get("blockId"),"page",snippet.get("page"),
                        "text",snippet.get("quote"),"category",snippet.get("category"));
                // Display the exact sentence supporting the highest priority first.
                if(found>score) {
                    evidence.addFirst(source);
                    score=found;
                    category=cue;
                } else evidence.add(source);
            }
            item.put("category",category);
            item.put("priorityScore",score);
            item.put("contextEvidence",evidence);
            item.put("reason",switch(category) {
                case "METHOD_DEPENDENCY" -> "引文所在句含采用或沿用方法的表述，按规则优先推荐。";
                case "EXPERIMENTAL_COMPARISON" -> "引文所在句提及基线或实验对比，按规则优先推荐。";
                case "BACKGROUND" -> "引文用于背景或相关工作介绍，默认不选。";
                default -> evidence.isEmpty() ? "仅有书目，未定位到正文引文，默认不选。" : "引文用途尚不明确，默认不选。";
            });
            result.add(item);
        }
        result.sort(Comparator.<Map<String,Object>>comparingInt(item -> ((Number)item.get("priorityScore")).intValue()).reversed());
        return result;
    }

    /** A sentence containing the marker is a narrower cue than the whole paragraph. */
    static String category(String quote) {
        if (METHOD.matcher(quote).find()) return "METHOD_DEPENDENCY";
        if (EXPERIMENT.matcher(quote).find()) return "EXPERIMENTAL_COMPARISON";
        if (BACKGROUND.matcher(quote).find() || quote.contains("术语梳理") || quote.contains("概念梳理")) return "BACKGROUND";
        return "UNKNOWN";
    }

    static boolean targets(Map<String,Object> marker,Map<String,Object> reference) {
        for (String key : List.of("targetReferenceId","referenceId","target")) {
            if (!text(marker,key).isBlank()) return text(marker,key).replaceFirst("^#","").equals(text(reference,"id"));
        }
        String label = text(reference,"label");
        if (label.isBlank()) return false;
        for (String group : text(marker,"label").replaceAll("[\\[\\]()]","").split(",")) {
            if (group.strip().equals(label)) return true;
            if (group.strip().matches("\\d+\\s*[-–—]\\s*\\d+") && label.matches("\\d+")) {
                String[] range = group.strip().split("\\s*[-–—]\\s*");
                try {
                    int low=Integer.parseInt(range[0]),high=Integer.parseInt(range[1]),value=Integer.parseInt(label);
                    if (high-low<=100 && value>=low && value<=high) return true;
                } catch (NumberFormatException ignored) { }
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked") private static List<Map<String,Object>> maps(Object value) {
        return value instanceof List<?> list?list.stream().filter(Map.class::isInstance).map(item -> (Map<String,Object>)item).toList():List.of();
    }
    private static String text(Map<String,Object> map,String key) { return Objects.toString(map.get(key),""); }
}
