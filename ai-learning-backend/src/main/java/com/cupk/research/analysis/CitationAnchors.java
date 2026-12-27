package com.cupk.research.analysis;

import java.util.*;
import java.util.regex.Pattern;
import static com.cupk.research.analysis.CitationGraph.*;

/** Source spans use UTF-16 in the reader and code points in P09. Always keep both. */
final class CitationAnchors {
    private static final Pattern STOP=Pattern.compile("[。！？!?；;\\n]|\\.(?=\\s|$)");
    private static final List<String> ORDER=List.of("BIBLIOGRAPHY","UNKNOWN","BACKGROUND",
            "EXPERIMENTAL_COMPARISON","METHOD_DEPENDENCY");
    private final Map<String,Map<String,Object>> blocks=new HashMap<>();
    private final List<Map<String,Object>> markers;
    private final Map<String,Object> paper;

    CitationAnchors(Map<String,Object> paper) {
        this.paper=paper;
        for(var block:maps(paper.get("blocks"))) blocks.put(text(block,"id"),block);
        markers=maps(paper.get("citationMarkers"));
    }

    private Map<String,Object> span(Map<String,Object> block,int start,int end) {
        var anchor=new LinkedHashMap<String,Object>();
        anchor.put("versionId",paper.get("id"));
        anchor.put("paperId",paper.get("id"));
        anchor.put("parseRev",paper.getOrDefault("parseRevision",1));
        anchor.put("blockId",text(block,"id"));
        anchor.put("page",block.getOrDefault("page",0));
        String body=text(block,"text");
        anchor.put("start",start);
        anchor.put("end",end);
        anchor.put("codePointStart",body.codePointCount(0,start));
        anchor.put("codePointEnd",body.codePointCount(0,end));
        anchor.put("quote",body.substring(start,end));
        if(block.containsKey("bbox"))anchor.put("bbox",block.get("bbox"));
        return anchor;
    }

    Map<String,Object> citation(Map<String,Object> reference) {
        var item=new LinkedHashMap<>(reference);
        item.put("referenceId",text(reference,"id"));
        for(String key:List.of("documentVersion","parseRevision","indexVersion","sourceVersion","sha256"))
            if(paper.containsKey(key))item.put(key,paper.get(key));
        var anchors=new ArrayList<Map<String,Object>>();
        var ids=reference.get("sourceBlockIds") instanceof List<?> source ? source : List.of(text(reference,"blockId"));
        for(Object id:ids) {
            var block=blocks.get(id);
            if(block!=null && !text(block,"text").isBlank())anchors.add(span(block,0,text(block,"text").length()));
        }
        item.put("referenceAnchors",anchors);
        item.putAll(anchors.isEmpty()?span(Map.of(),0,0):anchors.getFirst());
        var contexts=contexts(reference);
        item.put("contexts",contexts);
        item.put("category",contexts.stream().map(v->text(v,"category"))
                .max(Comparator.comparingInt(ORDER::indexOf)).orElse("BIBLIOGRAPHY"));
        return item;
    }

    List<Map<String,Object>> contexts(Map<String,Object> reference) {
        var contexts=new LinkedHashMap<String,Map<String,Object>>();
        for(var marker:markers) {
            if(!CitationRelevance.targets(marker,reference))continue;
            var block=blocks.get(text(marker,"blockId"));
            if(block==null || "reference".equals(block.get("type")))continue;
            String text=text(block,"text"), token=text(marker,"text");
            if(token.isBlank()) {
                String label=text(marker,"label");
                if(label.isBlank())label=text(reference,"label");
                // Older explicit targets can omit both printed fields (r1 or ref-1).
                // Require the matching bracketed number to occur in the source itself.
                if(label.isBlank()) {
                    String id=text(reference,"id");
                    if(!id.matches("(?:r|ref-)[0-9]+"))continue;
                    label=id.replaceFirst("^(?:ref-|r)","");
                }
                token="["+label+"]";
            }
            for(int at=text.indexOf(token);at>=0;at=text.indexOf(token,at+token.length())) {
                int start=0,end=text.length();
                var stop=STOP.matcher(text);
                while(stop.find()) {
                    if(stop.end()<=at)start=stop.end();
                    else if(stop.start()>=at+token.length()) { end=stop.end();break; }
                }
                while(start<at && Character.isWhitespace(text.charAt(start)))start++;
                var snippet=span(block,start,end);
                snippet.put("category",CitationRelevance.category(text(snippet,"quote")));
                contexts.putIfAbsent(text(block,"id")+"@"+start,snippet);
            }
        }
        return List.copyOf(contexts.values());
    }
}
