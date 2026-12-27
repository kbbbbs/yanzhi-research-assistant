package com.cupk.research.documents;

import java.util.*;
import java.util.regex.Pattern;

/** Source-preserving reference assembly, including unnumbered author-year entries. */
final class ScholarlyReferences {
    private static final Pattern NUMBERED=Pattern.compile("^\\[(\\d+)]\\s*(.+)$");
    private static final Pattern YEAR=ScientificAuthorNames.YEAR;
    private static final Pattern AUTHOR=Pattern.compile("^[\\p{Lu}][\\p{L}’'\\- ]{0,70},\\s*\\p{Lu}\\..*");
    // Some proceedings print full given names and put the year after the title or venue.
    private static final Pattern FULL_AUTHOR=Pattern.compile(
            "^((?:(?:van|von|de|den|der|da|del)\\s+){0,3}\\p{Lu}[\\p{L}\\p{M}’'\\- ]{0,70}),\\s*\\p{Lu}[\\p{L}\\p{M}’'\\-]+(?:[,. ]|$)");
    private static final Pattern TRAILING_YEAR=Pattern.compile("(?<![\\p{L}\\d./])((?:18|19|20)\\d{2}[a-z]?)\\.(?=\\s|$)");
    private static final Pattern MENTION=Pattern.compile(
            "(?<![\\p{L}’'\\-])([\\p{Lu}][\\p{L}\\p{M}’'\\-]{1,70})\\s+et\\s+al\\.(?:,\\s*((?:18|19|20)\\d{2}[a-z]?)\\b|\\s*\\(((?:18|19|20)\\d{2}[a-z]?)\\))");
    private final List<Map<String,Object>> references=new ArrayList<>();
    private final List<Map<String,Object>> body=new ArrayList<>();
    private Map<String,Object> pending;
    private boolean active;

    List<Map<String,Object>> references() {
        // Incomplete prose in a bibliography cannot establish a dated author identity.
        return new ArrayList<>(references.stream()
                .filter(ref->!"AUTHOR_YEAR".equals(ref.get("style")) || ref.containsKey("year")).toList());
    }
    boolean active() { return active; }

    void accept(Map<String,Object> block,String label,boolean heading,boolean literal,List<Map<String,Object>> following) {
        if(literal)return;
        String text=Objects.toString(block.get("text"),"");String type=Objects.toString(block.get("type"),"");
        boolean referenceHeading=Set.of("references","bibliography","参考文献").contains(label.toLowerCase(Locale.ROOT));
        if(referenceHeading) {active=true;return;}
        if(Set.of("caption","table_caption","biography").contains(type)) {active=false;pending=null;return;}
        if(Set.of("header","footer").contains(type))return;
        if(heading) {active=false;pending=null;return;}
        // A reviewer can mark one missing scanned entry without inventing a heading
        // or letting reference mode consume later paragraphs or figure legends.
        boolean reviewed="reference".equals(type) && block.containsKey("regionId");
        if(!active && !reviewed && "paragraph".equals(type) && text.contains("et"))body.add(block);
        if((!active && !reviewed) || text.matches("\\d+"))return;
        var numbered=NUMBERED.matcher(text);
        if(numbered.matches()) {
            pending=reference(numbered.group(1),numbered.group(2),block,"NUMBERED");references.add(pending);
            // The numbered review action publishes one complete entry in one
            // region. Unreviewed text outside that box cannot extend it.
            if(reviewed)pending=null;
        } else if(atBoundary() && authorStart(text,following)) {
            pending=reference("",text,block,"AUTHOR_YEAR");references.add(pending);
        } else if(pending!=null) {
            if(startsDiagramPage(block,text,following)) {
                pending=null;active=false;
                return;
            }
            pending.put("raw",pending.get("raw")+" "+text);addAnchor(pending,block);enrich(pending);
        } else return;
        block.put("type","reference");
    }

    // On scans the caption can follow dozens of detached axis labels. Do not
    // cut off a genuine continuation on a page break or a year alone.
    private boolean startsDiagramPage(Map<String,Object> block,String text,List<Map<String,Object>> following) {
        if(!"NUMBERED".equals(pending.get("style")) || Objects.equals(pending.get("page"),block.get("page"))
                || !text.matches("\\p{Lu}[\\p{L}\\p{M} -]{2,78}"))return false;
        String raw=pending.get("raw").toString();
        if(TRAILING_YEAR.matcher(raw).results().noneMatch(match->match.end()==raw.length()))return false;
        return following.stream().limit(3).filter(next->{
            String label=Objects.toString(next.get("text"),"").strip();
            return !label.isEmpty() && label.length()<=2;
        }).count()>=2;
    }

    private boolean atBoundary() {
        if(pending==null || pending.containsKey("year"))return true;
        // A complete but undated item must not acquire the *next* author's publication date.
        return "AUTHOR_YEAR".equals(pending.get("style")) && pending.get("raw").toString().endsWith(".");
    }

    private static boolean authorStart(String text,List<Map<String,Object>> following) {
        // Do not guess a year from the next few lines. An entry can cross columns or pages.
        if(FULL_AUTHOR.matcher(text).find())return true;
        if(text.endsWith(",") && !following.isEmpty()
                && FULL_AUTHOR.matcher(text+" "+following.getFirst().get("text")).find())return true;
        if(!AUTHOR.matcher(text).matches())return false;
        if(YEAR.matcher(text).find())return true;
        return following.stream().limit(4).map(line->Objects.toString(line.get("text"),"")).anyMatch(line->YEAR.matcher(line).find());
    }

    // Resolve only a unique author/year. The exact marker substring is the source anchor.
    void addAuthorMarkers(List<Map<String,Object>> markers) {
        Map<String,List<Map<String,Object>>> byLabel=new HashMap<>();
        for(var ref:references) {
            if("AUTHOR_YEAR".equals(ref.get("style")) && ref.get("year")!=null)
                byLabel.computeIfAbsent(ref.get("label").toString(),key->new ArrayList<>()).add(ref);
        }
        if(byLabel.isEmpty())return;
        for(var block:body) {
            var mention=MENTION.matcher(block.get("text").toString());
            while(mention.find()) {
                String year=mention.group(2)!=null?mention.group(2):mention.group(3);
                String label=mention.group(1)+" "+year;
                var targets=byLabel.get(label);
                if(targets==null || targets.size()!=1)continue;
                markers.add(Map.of("blockId",block.get("id"),"page",block.get("page"),"label",label,
                        "targetReferenceId",targets.getFirst().get("id"),"text",mention.group()));
            }
        }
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
        var arxiv=Pattern.compile("(?i)(?<![\\d.])(?:arxiv\\s*:?\\s*)?(\\d{4}\\.\\d{4,5})(?:v\\d+)?(?!\\d)").matcher(raw);
        if(arxiv.find())reference.put("arxivId",arxiv.group(1));
        var year=YEAR.matcher(raw);
        if("AUTHOR_YEAR".equals(reference.get("style")) && year.find()) {
            reference.put("year",year.group(1));String authors=raw.substring(0,year.start()).strip();
            reference.put("authorText",authors);var names=new ArrayList<>(ScientificAuthorNames.fromReference(raw));
            reference.put("authors",names);reference.put("label",authors.split(",",2)[0]+" "+year.group(1));
            reference.put("metadataStatus","SOURCE_AUTHOR_YEAR_RULES_REVIEW");
            titleCandidate(reference,raw,year.end());
        } else if("AUTHOR_YEAR".equals(reference.get("style"))) {
            var end=TRAILING_YEAR.matcher(raw);
            if(FULL_AUTHOR.matcher(raw).find() && end.find()) {
                reference.put("year",end.group(1));
                reference.put("label",raw.substring(0,raw.indexOf(','))+" "+end.group(1));
                reference.put("metadataStatus","SOURCE_AUTHOR_YEAR_RULES_REVIEW");
            }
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
