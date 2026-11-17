package com.cupk.research.documents;

import java.util.*;
import java.util.regex.Pattern;

/** Source-preserving reference assembly, including unnumbered author-year entries. */
final class ScholarlyReferences {
    private static final Pattern NUMBERED=Pattern.compile("^\\[(\\d+)]\\s*(.+)$");
    private static final Pattern YEAR=Pattern.compile("\\(((?:1[6-9]|20)\\d{2}[a-z]?)\\)");
    private static final Pattern AUTHOR=Pattern.compile("^[\\p{Lu}][\\p{L}’'\\- ]{0,70},\\s*\\p{Lu}\\..*");
    private static final Pattern AUTHOR_NAME=Pattern.compile("[\\p{Lu}][\\p{L}’'\\- ]{0,70},\\s*(?:\\p{Lu}\\.\\s*)+");
    private final List<Map<String,Object>> references=new ArrayList<>();
    private Map<String,Object> pending;
    private boolean active;

    List<Map<String,Object>> references() { return references; }
    boolean active() { return active; }

    void accept(Map<String,Object> block,String label,boolean heading,boolean literal,List<Map<String,Object>> following) {
        if(literal)return;
        String text=Objects.toString(block.get("text"),"");String type=Objects.toString(block.get("type"),"");
        boolean referenceHeading=Set.of("references","bibliography","参考文献").contains(label.toLowerCase(Locale.ROOT));
        if(referenceHeading) {active=true;return;}
        if(Set.of("caption","table_caption","biography").contains(type)) {active=false;pending=null;return;}
        if(Set.of("header","footer").contains(type))return;
        if(heading) {active=false;pending=null;return;}
        if(!active || text.matches("\\d+"))return;
        var numbered=NUMBERED.matcher(text);
        if(numbered.matches()) {
            pending=reference(numbered.group(1),numbered.group(2),block,"NUMBERED");references.add(pending);
        } else if(authorStart(text,following) && (pending==null || pending.get("year")!=null)) {
            pending=reference("",text,block,"AUTHOR_YEAR");references.add(pending);
        } else if(pending!=null) {
            pending.put("raw",pending.get("raw")+" "+text);addAnchor(pending,block);enrich(pending);
        } else return;
        block.put("type","reference");
    }

    private static boolean authorStart(String text,List<Map<String,Object>> following) {
        if(!AUTHOR.matcher(text).matches())return false;
        if(YEAR.matcher(text).find())return true;
        return following.stream().limit(4).map(line->Objects.toString(line.get("text"),"")).anyMatch(line->YEAR.matcher(line).find());
    }

    private static Map<String,Object> reference(String label,String raw,Map<String,Object> block,String style) {
        var reference=new LinkedHashMap<String,Object>();
        reference.put("id",label.isEmpty()?"ref-"+block.get("id"):"ref-"+label);
        reference.put("label",label);reference.put("raw",raw);reference.put("style",style);
        if("NUMBERED".equals(style))reference.put("title",raw);
        reference.put("blockId",block.get("id"));reference.put("page",block.get("page"));
        reference.put("sourceBlockIds",new ArrayList<String>());reference.put("regions",new ArrayList<Map<String,Object>>());
        reference.put("sourceSpans",new ArrayList<Map<String,Object>>());
        for(String key:List.of("regionId","coordinateCoverage","bbox"))if(block.get(key)!=null)reference.put(key,block.get(key));
        addAnchor(reference,block);enrich(reference);return reference;
    }

    @SuppressWarnings("unchecked")
    private static void addAnchor(Map<String,Object> reference,Map<String,Object> block) {
        ((List<Object>)reference.get("sourceBlockIds")).add(block.get("id"));
        int end=reference.get("raw").toString().length();
        int start=Math.max(0,end-Objects.toString(block.get("text"),"").length());
        ((List<Map<String,Object>>)reference.get("sourceSpans")).add(Map.of("blockId",block.get("id"),"page",block.get("page"),"rawStart",start,"rawEnd",end));
        if(block.get("bbox")!=null)((List<Map<String,Object>>)reference.get("regions")).add(Map.of("page",block.get("page"),"bbox",block.get("bbox")));
    }

    private static void enrich(Map<String,Object> reference) {
        String raw=reference.get("raw").toString();
        var doi=Pattern.compile("(?i)10\\.\\d{4,9}/[^\\s<>\"}]+").matcher(raw);
        if(doi.find())reference.put("doi",doi.group().replaceAll("[.,;)]+$",""));
        var arxiv=Pattern.compile("(?i)(?:arxiv\\s*:?\\s*)?(\\d{4}\\.\\d{4,5})(v\\d+)?").matcher(raw);
        if(arxiv.find())reference.put("arxivId",arxiv.group(1));
        var year=YEAR.matcher(raw);
        if("AUTHOR_YEAR".equals(reference.get("style")) && year.find()) {
            reference.put("year",year.group(1));String authors=raw.substring(0,year.start()).strip();
            reference.put("authorText",authors);var names=new ArrayList<String>();var name=AUTHOR_NAME.matcher(authors);
            while(name.find())names.add(name.group().strip());
            reference.put("authors",names);reference.put("label",authors.split(",",2)[0]+" "+year.group(1));
            reference.put("metadataStatus","SOURCE_AUTHOR_YEAR_RULES_REVIEW");
            titleCandidate(reference,raw,year.end());
        }
    }

    @SuppressWarnings("unchecked")
    private static void titleCandidate(Map<String,Object> reference,String raw,int afterYear) {
        int start=afterYear;
        while(start<raw.length() && (Character.isWhitespace(raw.charAt(start)) || raw.charAt(start)=='.'))start++;
        int end=raw.indexOf(". ",start);
        if(end<0 && raw.endsWith("."))end=raw.length()-1;
        if(end<=start)return;
        String title=raw.substring(start,end);
        var sourceIds=new ArrayList<Object>();
        for(var span:(List<Map<String,Object>>)reference.get("sourceSpans")) {
            if(((Number)span.get("rawStart")).intValue()<end && ((Number)span.get("rawEnd")).intValue()>start)
                sourceIds.add(span.get("blockId"));
        }
        reference.put("title",title);reference.put("titleCandidate",title);
        reference.put("titleStatus","SOURCE_RULES_CANDIDATE_REVIEW");
        reference.put("titleSource",Map.of("rawStart",start,"rawEnd",end,"text",title,"blockIds",sourceIds));
    }
}
