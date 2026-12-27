package com.cupk.research.documents;

import java.util.*;
import java.util.stream.Collectors;

/** UTF-16 offsets are measured in the same reading order that the reviewer sees in the text area. */
public final class ReviewedPage {
    private final List<Map<String,Object>> lines;
    private final String text;
    public ReviewedPage(Map<String,Object> page) {
        lines=ScholarlyStructureParser.lines(page);
        text=lines.stream().map(line->Objects.toString(line.get("text"),"")).collect(Collectors.joining("\n"));
    }

    public Map<String,Object> describe(Map<String,Object> page) {
        var result=new LinkedHashMap<String,Object>();
        result.put("text",text);
        result.put("status",page.get("status"));
        result.put("method",page.get("method"));
        result.put("needsReview",Boolean.TRUE.equals(page.get("needsReview")) || page.get("error")!=null || text.isBlank());
        result.put("repairs",page.getOrDefault("reviewHistory",List.of()));
        result.put("layout",lines.stream().anyMatch(l->l.containsKey("column"))?"DOUBLE":
                lines.stream().anyMatch(l->l.containsKey("bbox")&&!l.containsKey("regionId"))?"SINGLE":"UNKNOWN");
        var ranges=new ArrayList<Map<String,Object>>();
        int start=0;
        for(var line:lines) {
            int end=start+Objects.toString(line.get("text"),"").length();
            if(line.get("bbox") instanceof List<?> box && box.size()==4)
                ranges.add(Map.of("start",start,"end",end,"bbox",box));
            start=end+1;
        }
        result.put("ranges",ranges);
        return result;
    }

    public String text() { return text; }

    public String selected(int start,int end) {
        if(start<0 || end<start || end>text.length() || splitPair(start) || splitPair(end))
            throw new IllegalArgumentException("原文位置已变化，请重新选中需要替换的文字");
        return text.substring(start,end);
    }

    private boolean splitPair(int offset) {
        return offset>0 && offset<text.length() && Character.isHighSurrogate(text.charAt(offset-1))
                && Character.isLowSurrogate(text.charAt(offset));
    }

    public void replace(Map<String,Object> page,Map<String,Object> preview) {
        int start=((Number)preview.get("start")).intValue(),end=((Number)preview.get("end")).intValue();
        if(!selected(start,end).equals(preview.get("oldText")))throw new IllegalArgumentException("原文已变更，请重新预览");
        String addition=preview.get("newText").toString();
        var box=((List<?>)preview.get("bbox")).stream().map(v->((Number)v).doubleValue()/999).toList();
        String revised=text.substring(0,start)+addition+text.substring(end);
        if(revised.length()>200_000)throw new IllegalArgumentException("单页文字超过20万字符");
        // Preserve all untouched positioned lines. A touched line has region coverage only.
        var original=new HashMap<Integer,Map<String,Object>>();
        int offset=0;
        for(var line:lines) {
            original.put(offset,line);
            offset+=line.get("text").toString().length()+1;
        }
        var updated=new ArrayList<Map<String,Object>>();
        offset=0;
        for(String line:revised.split("\n",-1)) {
            int oldOffset=offset>=start+addition.length()?offset-addition.length()+end-start:offset;
            Map<String,Object> prior=original.get(oldOffset);
            if((offset+line.length()<=start || offset>=start+addition.length())
                    && prior!=null && line.equals(prior.get("text")))updated.add(prior);
            else {
                var changed=new LinkedHashMap<String,Object>();
                changed.put("text",line);changed.put("regionId",preview.get("id"));changed.put("bbox",box);
                if(Boolean.TRUE.equals(preview.get("numberedReference")))changed.put("sourceRole","reference");
                updated.add(changed);
            }
            offset+=line.length()+1;
        }
        var history=new ArrayList<Object>();
        if(page.get("reviewHistory") instanceof List<?> entries)history.addAll(entries);
        var record=new LinkedHashMap<String,Object>();
        for(String key:List.of("id","bbox","start","end","oldText","newText","mode","parseRevision","createdAt","sha256","numberedReference"))
            record.put(key,preview.get(key));
        history.add(record);
        page.put("reviewHistory",history);
        page.put("reviewLines",updated);
        page.put("text",revised);
        page.put("needsReview",true);
        // A corrected crop cannot certify the rest of a failed scan.
        if("FAILED".equals(page.get("status")))page.put("enhancementStatus","REGION_ONLY");
    }
}
