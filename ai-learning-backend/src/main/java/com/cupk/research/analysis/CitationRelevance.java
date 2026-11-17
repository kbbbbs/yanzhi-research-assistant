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
        Map<String,Map<String,Object>> blocks = new HashMap<>();
        for (var block : maps(paper.get("blocks"))) blocks.put(text(block,"id"),block);
        var result = new ArrayList<Map<String,Object>>();
        for (var reference : maps(paper.get("references"))) {
            var item = new LinkedHashMap<>(reference);
            var evidence = new ArrayList<Map<String,Object>>();
            var seen = new HashSet<String>();
            int score = 0;
            String category = "UNKNOWN";
            for (var marker : maps(paper.get("citationMarkers"))) {
                if (!targets(marker,reference)) continue;
                var block = blocks.get(text(marker,"blockId"));
                if (block == null || "reference".equals(block.get("type")) || text(block,"text").isBlank()) continue;
                String body = text(block,"text");
                if (seen.add(text(block,"id"))) evidence.add(Map.of("blockId",text(block,"id"),"page",block.getOrDefault("page",0),"text",body));
                int found = METHOD.matcher(body).find()?100:EXPERIMENT.matcher(body).find()?80:BACKGROUND.matcher(body).find()?20:0;
                if (found > score) {
                    score = found;
                    category = found==100?"METHOD_DEPENDENCY":found==80?"EXPERIMENTAL_COMPARISON":"BACKGROUND";
                }
            }
            item.put("category",category);
            item.put("priorityScore",score);
            item.put("contextEvidence",evidence);
            item.put("reason",evidence.isEmpty()?"未找到目标引用的真实正文上下文；规则分类为UNKNOWN。":
                    "根据真实引用上下文的词语规则分类为"+category+"，用于阅读优先级，作者意图仍需人工核查。");
            result.add(item);
        }
        result.sort(Comparator.<Map<String,Object>>comparingInt(item -> ((Number)item.get("priorityScore")).intValue()).reversed());
        return result;
    }

    private static boolean targets(Map<String,Object> marker,Map<String,Object> reference) {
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
