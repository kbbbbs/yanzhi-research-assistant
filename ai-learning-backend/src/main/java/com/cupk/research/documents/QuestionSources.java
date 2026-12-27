package com.cupk.research.documents;

import java.util.*;

/** Resolve retrieval chunks to actual source blocks, with code-point offsets for P06/P09. */
final class QuestionSources {
    private QuestionSources() {}

    static void attach(Map<String,Object> hit,Map<String,Object> paper) {
        for(String name:List.of("sha256","documentVersion","indexVersion","parseRevision","workId","sourceVersion"))
            if(paper.get(name)!=null)hit.put(name,paper.get(name));
        if(!(paper.get("blocks") instanceof List<?> blocks))return;
        var anchors=new ArrayList<Map<String,Object>>();
        var ids=hit.get("sourceBlockIds") instanceof List<?> source?source:List.of(Objects.toString(hit.get("blockId"),""));
        for(Object item:blocks){
            if(!(item instanceof Map<?,?> block) || !ids.contains(block.get("id")) || block.get("page")==null)continue;
            String text=Objects.toString(block.get("text"),"");
            if(text.isBlank() || !Objects.toString(hit.get("text"),"").contains(text)
                    || !Objects.equals(hit.get("page"),block.get("page")))continue;
            var anchor=new LinkedHashMap<String,Object>();
            for(String key:List.of("paperId","indexVersion","documentVersion","parseRevision","sha256","workId","title"))
                if(hit.containsKey(key))anchor.put(key,hit.get(key));
            anchor.put("versionId",hit.get("paperId"));anchor.put("parseRev",hit.get("parseRevision"));
            anchor.put("page",block.get("page"));anchor.put("blockId",block.get("id"));
            anchor.put("start",0);anchor.put("end",text.codePointCount(0,text.length()));anchor.put("quote",text);
            if(block.get("bbox")!=null)anchor.put("bbox",block.get("bbox"));
            anchors.add(anchor);
        }
        if(!anchors.isEmpty()){
            hit.put("anchors",anchors);hit.put("anchor",anchors.getFirst());hit.put("quote",anchors.getFirst().get("quote"));
        }
    }

    static void locate(Map<String,Object> check,Map<String,Object> source) {
        check.put("adoptable",false);
        String quote=Objects.toString(check.get("quote"),"");
        if(quote.isBlank() || !(source.get("anchors") instanceof List<?> anchors))return;
        var match=new LinkedHashMap<String,Object>();
        for(Object row:anchors) {
            if(!(row instanceof Map<?,?> item))continue;
            String text=Objects.toString(item.get("quote"),"");
            int offset=text.indexOf(quote);
            if(offset<0)continue;
            if(!match.isEmpty() || text.indexOf(quote,offset+1)>=0)return;
            item.forEach((key,value)->match.put(key.toString(),value));
            match.put("start",text.codePointCount(0,offset));
            match.put("end",text.codePointCount(0,offset+quote.length()));
            match.put("quote",quote);
        }
        if(match.isEmpty()){
            var parts=spanningParts(quote,source,anchors);
            if(parts.size()>1)check.put("readingAnchors",parts);
            return;
        }
        if(match.get("parseRev")==null)return;
        check.put("anchor",match);
        check.put("adoptable",Boolean.TRUE.equals(check.get("accepted")) && "ACCEPTED".equals(check.get("code")));
    }

    /** A spanning quote can be read in situ, but has no single-block adoption proof. */
    private static List<Map<String,Object>> spanningParts(String quote,Map<String,Object> source,List<?> anchors) {
        String text=Objects.toString(source.get("text"),"");
        int from=text.indexOf(quote), to=from+quote.length();
        if(from<0 || text.indexOf(quote,from+1)>=0 || source.get("parseRevision")==null ||
                source.get("paperId")==null || source.get("page")==null ||
                !(source.get("sourceBlockIds") instanceof List<?> ids) || ids.size()!=anchors.size() ||
                new HashSet<>(ids).size()!=ids.size())return List.of();
        var parts=new ArrayList<Map<String,Object>>();
        int position=0;
        for(int i=0;i<anchors.size();i++){
            if(!(anchors.get(i) instanceof Map<?,?> block) ||
                    !Objects.equals(ids.get(i),block.get("blockId")) || ids.get(i)==null ||
                    !source.get("paperId").equals(block.get("versionId")) ||
                    !source.get("parseRevision").equals(block.get("parseRev")) ||
                    !source.get("page").equals(block.get("page")))return List.of();
            String line=Objects.toString(block.get("quote"),"");
            if(line.isBlank() || !text.startsWith(line,position) || !Objects.equals(block.get("start"),0)
                    || !Objects.equals(block.get("end"),line.codePointCount(0,line.length())))return List.of();
            int start=Math.max(0,from-position), end=Math.min(line.length(),to-position);
            if(start<end){
                var part=new LinkedHashMap<String,Object>();
                block.forEach((key,value)->part.put(key.toString(),value));
                part.put("quote",line.substring(start,end));
                part.put("start",line.codePointCount(0,start));
                part.put("end",line.codePointCount(0,end));
                parts.add(part);
            }
            position+=line.length();
            if(i+1<anchors.size()){
                if(!text.startsWith("\n",position))return List.of();
                position++;
            }
        }
        return position==text.length()?parts:List.of();
    }
}
