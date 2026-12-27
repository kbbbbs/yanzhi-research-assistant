package com.cupk.research.documents;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Deterministic source-first structure. Missing metadata remains absent, and hierarchy uncertainty is explicit. */
public final class ScholarlyStructureParser {
    private static final Pattern HEADING = Pattern.compile("^(\\d+(?:\\.\\d+){0,2})\\.?\\s+(.{2,140})$");
    private static final Pattern MARKDOWN_HEADING = Pattern.compile("^(#{1,6})[\\t ]+(.+?)(?:[\\t ]+#+[\\t ]*)?$");
    private static final Pattern REFERENCE = Pattern.compile("^\\[(\\d+)]\\s*(.+)$");
    private static final Set<String> UNNUMBERED = Set.of("abstract","references","bibliography","appendix","appendices","acknowledgments","acknowledgements","摘要","参考文献","附录");

    public Map<String,Object> fromPages(String paperId,int revision,List<Map<String,Object>> pages) {
        var blocks = new ArrayList<Map<String,Object>>();
        var sections = new ArrayList<Map<String,Object>>();
        var references = new ScholarlyReferences();
        var markers = new ArrayList<Map<String,Object>>();
        var parents = new HashMap<Integer,String>();
        String sectionId="", title="";
        String visualTitle=visualTitle(pages);
        var fontLevels=fontLevels(pages,visualTitle);
        var markdownState=new MarkdownState();
        for (var page : pages) {
            int pageNo=((Number)page.get("page")).intValue();
            List<Map<String,Object>> lines = lines(page);
            boolean markdownSource=!page.containsKey("lines") || "DEEPSEEK_OCR".equals(page.get("method"));
            int lineNumber=0;
            for (int sourceIndex=0;sourceIndex<lines.size();sourceIndex++) {
                var line=lines.get(sourceIndex);
                String text=Objects.toString(line.get("text"),"").strip();
                if (text.isEmpty()) continue;
                String id="b-"+digest(paperId+":"+revision+":"+pageNo+":"+lineNumber++ +":"+text).substring(0,20);
                var block=new LinkedHashMap<String,Object>();
                block.put("id",id); block.put("page",pageNo); block.put("text",text); block.put("type","paragraph");
                if (line.containsKey("bbox")) block.put("bbox",line.get("bbox"));
                if (line.containsKey("regionId")) {
                    block.put("regionId",line.get("regionId"));
                    block.put("coordinateCoverage","REGION_ONLY");
                }
                boolean literal=markdownSource && markdownState.literal(text);
                var markdown=MARKDOWN_HEADING.matcher(text);
                boolean markdownHeading=markdownSource && !literal && markdown.matches();
                // Normalize only the label used for structure. Source text and anchor hashing stay literal.
                String label=markdownHeading?markdown.group(2):text;
                if(!literal) {
                    String classified=label.replaceAll("(?i)</?(?:center|div|p)(?:\\s[^>]*)?>","").strip();
                    if(line.get("sourceRole")!=null)block.put("type",line.get("sourceRole"));
                    if(classified.matches("(?i)^(?:image_caption\\b.*|(?:figure|fig\\.|图)\\s*\\d+.*)"))block.put("type","caption");
                    if(classified.matches("(?i)^(table|表)\\s*\\d+.*"))block.put("type","table_caption");
                    if(classified.matches("(?i)^(?:about\\s+(?:the\\s+)?authors?|author\\s+biograph(?:y|ies)|作者简介|作者介绍).*" )
                            || ScholarlyReferenceBoundary.biographyStart(classified)==0)block.put("type","biography");
                    var numbered=REFERENCE.matcher(text);
                    if(!block.containsKey("regionId") && numbered.matches() && page.get("ocrRegionAnchors") instanceof Map<?,?> regions
                            && regions.get(numbered.group(1)) instanceof Map<?,?> anchor)
                        for(String key:List.of("regionId","coordinateCoverage","bbox"))if(anchor.get(key)!=null)block.put(key,anchor.get(key));
                }
                if (!literal && title.isEmpty() && !label.matches("\\d+") && !label.toLowerCase(Locale.ROOT).startsWith("arxiv:") && label.length()>5) title=label;
                var heading=HEADING.matcher(label);
                boolean isUnnumbered=UNNUMBERED.contains(label.toLowerCase(Locale.ROOT));
                int visualLevel=literal?0:visualLevel(line,label,fontLevels,visualTitle);
                boolean structuralHeading=!literal && "paragraph".equals(block.get("type"))
                        && !label.matches("[\\d\\s.,–—-]+")
                        && (heading.matches() || isUnnumbered || markdownHeading || visualLevel>0);
                if (structuralHeading) {
                    int level=heading.matches()?heading.group(1).split("\\.").length:isUnnumbered?1:markdownHeading?Math.min(3,markdown.group(1).length()):visualLevel;
                    var section=new LinkedHashMap<String,Object>();
                    sectionId="s-"+id.substring(2);
                    section.put("id",sectionId);section.put("title",label);section.put("level",level);section.put("page",pageNo);section.put("blockId",id);
                    section.put("levelBasis",heading.matches()?"SOURCE_NUMBERING":markdownHeading?"MARKDOWN_ATX":isUnnumbered?"NAMED_SECTION":"SOURCE_FONT_SIZE");
                    if (level>1 && parents.containsKey(level-1)) section.put("parentId",parents.get(level-1));
                    parents.put(level,sectionId); sections.add(section);block.put("type","heading");
                }
                block.put("sectionId",sectionId);
                if(!com.cupk.aiacademy.rag.formula.FormulaText.analyze(text).blocks().isEmpty()) {
                    block.put("formulas",com.cupk.aiacademy.rag.formula.FormulaText.analyze(text).blocks());
                }
                var following=lines.subList(sourceIndex+1,Math.min(lines.size(),sourceIndex+5)).stream()
                        .filter(next->Objects.equals(line.get("column"),next.get("column"))).toList();
                references.accept(block,label,structuralHeading,literal,following);
                if (!literal && !references.active() && !"reference".equals(block.get("type"))) {
                    var citation=Pattern.compile("\\[(\\d+(?:\\s*[,–—-]\\s*\\d+)*)]").matcher(text);
                    while (citation.find()) markers.add(Map.of("blockId",id,"page",pageNo,"label",citation.group(1),"text",citation.group()));
                }
                blocks.add(block);
            }
        }
        references.addAuthorMarkers(markers);
        var result=new LinkedHashMap<String,Object>();
        result.put("title",printedTitle(visualTitle.isBlank()?title:visualTitle));result.put("blocks",blocks);result.put("sections",sections);result.put("references",references.references());result.put("citationMarkers",markers);
        result.put("structureMethod","PDF_TEXT_RULES");
        result.put("structureWarnings",List.of("未编号标题层级、作者机构、表格单元格和数学内容须对照原页核验"));
        return result;
    }

    private static final class MarkdownState {
        private String codeFence="",mathClose="";
        boolean literal(String text) {
            if(!codeFence.isEmpty()) {
                if(text.startsWith(codeFence) && text.substring(codeFence.length()).chars().allMatch(c->c==codeFence.charAt(0)||Character.isWhitespace(c)))codeFence="";
                return true;
            }
            var fence=Pattern.compile("^(`{3,}|~{3,}).*$").matcher(text);
            if(fence.matches()) {codeFence=fence.group(1);return true;}
            if(!mathClose.isEmpty()) {
                if(text.contains(mathClose))mathClose="";
                return true;
            }
            if(text.startsWith("$$")) {if(text.indexOf("$$",2)<0)mathClose="$$";return true;}
            if(text.startsWith("\\[")) {if(!text.contains("\\]"))mathClose="\\]";return true;}
            return false;
        }
    }

    private List<Double> fontLevels(List<Map<String,Object>> pages,String title) {
        var histogram=new HashMap<Double,Integer>();var sizes=new TreeSet<Double>(Comparator.reverseOrder());
        for(var page:pages)for(var line:lines(page)) {
            String text=Objects.toString(line.get("text"),"");
            if(line.get("fontSize") instanceof Number size) {
                double rounded=Math.rint(size.doubleValue()*2)/2;histogram.merge(rounded,text.length(),Integer::sum);
                if(text.length()<100 && !text.equals(title) && !text.matches(".*[.!?。]$"))sizes.add(rounded);
            }
        }
        double body=histogram.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(0.0);
        return sizes.stream().filter(size->size>body*1.12).limit(3).toList();
    }
    private String visualTitle(List<Map<String,Object>> pages) {
        if(pages.isEmpty())return "";
        double maximum=0;String result="";
        for(var line:lines(pages.getFirst())) {
            String text=Objects.toString(line.get("text"),"");
            if(line.get("fontSize") instanceof Number size && size.doubleValue()>maximum && text.length()>8 && text.length()<200
                    && !text.toLowerCase(Locale.ROOT).startsWith("arxiv:")) {maximum=size.doubleValue();result=text;}
        }
        return result;
    }
    private int visualLevel(Map<String,Object> line,String text,List<Double> levels,String title) {
        if(!(line.get("fontSize") instanceof Number size) || text.equals(title) || text.length()>100 || text.matches(".*[.!?。]$"))return 0;
        int index=levels.indexOf(Math.rint(size.doubleValue()*2)/2);
        // The smallest source font is the body text. Heading levels are relative to the remaining sizes.
        return index<0?0:Math.min(3,index+1);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String,Object>> lines(Map<String,Object> page) {
        if (page.get("reviewLines") instanceof List<?> reviewed) return (List<Map<String,Object>>)reviewed;
        if (page.get("lines") instanceof List<?> value && !value.isEmpty()) return PageLineNormalizer.normalize((List<Map<String,Object>>)value);
        return Arrays.stream(Objects.toString(page.get("text"),"").split("\\R")).map(s->Map.<String,Object>of("text",s)).toList();
    }
    private static final Pattern TITLE_FIELD = Pattern.compile("^(?:题名|标题)(?:\\h*[:：]\\h*|\\h+)(.+)$");

    public static String printedTitle(String header) {
        var labelled = TITLE_FIELD.matcher(header.strip());
        return labelled.matches() ? labelled.group(1).strip() : header;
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
