package com.cupk.research.documents;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Deterministic source-first structure. Missing metadata remains absent, and hierarchy uncertainty is explicit. */
public final class ScholarlyStructureParser {
    private static final Pattern HEADING = Pattern.compile("^(\\d+(?:\\.\\d+){0,2})\\.?\\s+(.{2,140})$");
    private static final Pattern REFERENCE = Pattern.compile("^\\[(\\d+)]\\s*(.+)$");
    private static final Pattern DOI = Pattern.compile("(?i)10\\.\\d{4,9}/[^\\s<>\"}]+");
    private static final Pattern ARXIV = Pattern.compile("(?i)(?:arxiv\\s*:?\\s*)?(\\d{4}\\.\\d{4,5})(v\\d+)?");
    private static final Set<String> UNNUMBERED = Set.of("abstract","references","bibliography","appendix","appendices","acknowledgments","acknowledgements","摘要","参考文献","附录");

    public Map<String,Object> fromPages(String paperId,int revision,List<Map<String,Object>> pages) {
        var blocks = new ArrayList<Map<String,Object>>();
        var sections = new ArrayList<Map<String,Object>>();
        var references = new ArrayList<Map<String,Object>>();
        var markers = new ArrayList<Map<String,Object>>();
        var parents = new HashMap<Integer,String>();
        String sectionId="", title="";
        boolean inReferences=false;
        Map<String,Object> pendingReference=null;
        for (var page : pages) {
            int pageNo=((Number)page.get("page")).intValue();
            List<Map<String,Object>> lines = lines(page);
            int lineNumber=0;
            for (var line : lines) {
                String text=Objects.toString(line.get("text"),"").strip();
                if (text.isEmpty()) continue;
                String id="b-"+digest(paperId+":"+revision+":"+pageNo+":"+lineNumber++ +":"+text).substring(0,20);
                var block=new LinkedHashMap<String,Object>();
                block.put("id",id); block.put("page",pageNo); block.put("text",text); block.put("type","paragraph");
                if (line.containsKey("bbox")) block.put("bbox",line.get("bbox"));
                if (title.isEmpty() && !text.matches("\\d+") && text.length()>5) title=text;
                var heading=HEADING.matcher(text);
                boolean isUnnumbered=UNNUMBERED.contains(text.toLowerCase(Locale.ROOT));
                if (heading.matches() || isUnnumbered) {
                    int level=heading.matches()?heading.group(1).split("\\.").length:1;
                    var section=new LinkedHashMap<String,Object>();
                    sectionId="s-"+id.substring(2);
                    section.put("id",sectionId);section.put("title",text);section.put("level",level);section.put("page",pageNo);section.put("blockId",id);
                    if (level>1 && parents.containsKey(level-1)) section.put("parentId",parents.get(level-1));
                    parents.put(level,sectionId); sections.add(section);block.put("type","heading");
                    inReferences=Set.of("references","bibliography","参考文献").contains(text.toLowerCase(Locale.ROOT));
                    pendingReference=null;
                }
                block.put("sectionId",sectionId);
                if(!com.cupk.aiacademy.rag.formula.FormulaText.analyze(text).blocks().isEmpty()) {
                    block.put("formulas",com.cupk.aiacademy.rag.formula.FormulaText.analyze(text).blocks());
                }
                var reference=REFERENCE.matcher(text);
                if (inReferences && reference.matches()) {
                    pendingReference=reference(reference.group(1),reference.group(2),id,pageNo);
                    references.add(pendingReference);block.put("type","reference");
                } else if (inReferences && pendingReference!=null && !"heading".equals(block.get("type"))) {
                    String raw=pendingReference.get("raw")+" "+text;
                    pendingReference.put("raw",raw); enrichReference(pendingReference,raw);block.put("type","reference");
                } else if (!inReferences) {
                    var citation=Pattern.compile("\\[(\\d+(?:\\s*[,–—-]\\s*\\d+)*)]").matcher(text);
                    while (citation.find()) markers.add(Map.of("blockId",id,"page",pageNo,"label",citation.group(1),"text",citation.group()));
                }
                if (text.matches("(?i)^(figure|fig\\.|图)\\s*\\d+.*")) block.put("type","caption");
                if (text.matches("(?i)^(table|表)\\s*\\d+.*")) block.put("type","table_caption");
                blocks.add(block);
            }
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("title",title);result.put("blocks",blocks);result.put("sections",sections);result.put("references",references);result.put("citationMarkers",markers);
        result.put("structureMethod","PDF_TEXT_RULES");
        result.put("structureWarnings",List.of("未编号标题层级、作者机构、表格单元格和数学内容须对照原页核验"));
        return result;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> lines(Map<String,Object> page) {
        if (page.get("lines") instanceof List<?> value && !value.isEmpty()) return (List<Map<String,Object>>)value;
        return Arrays.stream(Objects.toString(page.get("text"),"").split("\\R")).map(s->Map.<String,Object>of("text",s)).toList();
    }
    private Map<String,Object> reference(String label,String raw,String block,int page) {
        var result=new LinkedHashMap<String,Object>();result.put("id","ref-"+label);result.put("label",label);result.put("raw",raw);result.put("title",raw);
        result.put("blockId",block);result.put("page",page);enrichReference(result,raw);return result;
    }
    private void enrichReference(Map<String,Object> reference,String raw) {
        var doi=DOI.matcher(raw);if(doi.find())reference.put("doi",doi.group().replaceAll("[.,;)]+$",""));
        var arxiv=ARXIV.matcher(raw);if(arxiv.find())reference.put("arxivId",arxiv.group(1));
    }
    public static String normalized(String text) {
        return Normalizer.normalize(text,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
    }
    public static Set<String> shingles(String text) {
        String[] tokens=normalized(text).split("\\s+");var result=new HashSet<String>();
        if(tokens.length<5) {result.add(String.join(" ",tokens));return result;}
        for(int i=0;i+4<tokens.length;i++) result.add(String.join(" ",Arrays.copyOfRange(tokens,i,i+5)));
        return result;
    }
    public static double overlap(String a,String b) {
        var first=shingles(a);var second=shingles(b);if(first.isEmpty()||second.isEmpty())return 0;
        var intersection=new HashSet<>(first);intersection.retainAll(second);
        return (double)intersection.size()/Math.max(1,Math.min(first.size(),second.size()));
    }
    public static String digest(String value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception impossible){throw new IllegalStateException(impossible);}
    }
}
