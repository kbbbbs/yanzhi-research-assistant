package com.cupk.research.core;

import java.util.*;
import java.util.regex.Pattern;

/** P13.05–06. Preflight and the file renderer use the same ordered selection.
 * The caller must reload authorized evidence and check revisions before each call. */
final class DraftExport {
    private DraftExport() {}

    private record Paragraph(String id, String text, boolean caption, List<Integer> numbers, String reviewReason, Map<String,Object> figure) {}
    private record Reference(int number, List<Map<String,Object>> excerpts) {}
    private record Selection(List<Paragraph> included, List<Map<String,String>> excluded,
                             Map<String,Reference> works, boolean hasBody) {}

    static Map<String,Object> preview(List<Map<String,Object>> lines, String mode) {
        var selection = select(lines,mode);
        return Map.of("included",selection.included().stream().map(Paragraph::id).toList(),
                "excluded",selection.excluded(),
                "referenceIds",List.copyOf(selection.works().keySet()),
                "downloadable",selection.hasBody());
    }

    private static Selection select(List<Map<String,Object>> lines, String mode) {
        boolean work = "WORK".equals(mode);
        if (!work && !"VERIFIED".equals(mode)) throw new IllegalArgumentException("未知稿件类型");
        var included = new ArrayList<Paragraph>();
        var excluded = new ArrayList<Map<String,String>>();
        var seen = new HashMap<String,Map<String,Object>>();
        var works = new LinkedHashMap<String,Reference>();
        boolean hasBody = false;
        for (var line : lines) {
            String id = value(line,"lineId"), text = value(line,"text");
            String status = value(line,"status");
            var sources = "VERIFIED".equals(status) ? support(line) : List.<Map<String,Object>>of();
            if (text.isBlank() || (!work && sources.isEmpty())) {
                String reason = text.isBlank() ? "EMPTY" : "VERIFIED".equals(status) ? "SOURCE_INVALID" : status;
                excluded.add(Map.of("lineId",id,"reason",reason));
                continue;
            }
            // Number only the references of included paragraphs. A revised paper
            // shares its work's number but keeps its own quote and exact location.
            var cites = new LinkedHashSet<Integer>();
            for (var src : sources) {
                String workId = value(src,"workId");
                var ref = works.computeIfAbsent(workId,k -> new Reference(works.size()+1,new ArrayList<>()));
                cites.add(ref.number());
                var previous = seen.putIfAbsent(value(src,"evidenceId"),src);
                if (previous == null) ref.excerpts().add(src);
                else if (!previous.equals(src)) throw new IllegalArgumentException("同一证据编号对应不同材料");
            }
            String reason = work && "INVALIDATED".equals(status)
                    ? value(DraftProof.reviewIssue(line), "message") : "";
            included.add(new Paragraph(id,text,"CAPTION".equals(line.get("kind")),List.copyOf(cites),reason,ResearchOperations.map(line,"figure")));
            if ("BODY".equals(line.getOrDefault("kind","BODY"))) hasBody = true;
        }
        return new Selection(included,List.copyOf(excluded),works,hasBody);
    }

    /** Live editor and snapshots use the renderer's exact first-citation order and evidence filter. */
    static List<Map<String,Object>> bibliography(List<Map<String,Object>> lines) {
        var result=new ArrayList<Map<String,Object>>();
        select(lines,"WORK").works().forEach((work,reference)->{
            var first=reference.excerpts().getFirst();
            var title=value(first,"title");
            if(title.isBlank())title=Objects.toString(first.get("filename"),work);
            var locations=new ArrayList<Map<String,Object>>();
            for(var source:reference.excerpts()){
                var location=new LinkedHashMap<String,Object>();
                var anchor=(Map<?,?>)source.get("anchor");
                for(String key:List.of("versionId","parseRev","blockId","page","start","end","cell"))
                    if(anchor.get(key)!=null)location.put(key,anchor.get(key));
                location.put("evidenceId",source.get("evidenceId"));
                location.put("quote",source.get("quote"));
                locations.add(location);
            }
            result.add(Map.of("workId",work,"title",title,"locations",locations));
        });
        return List.copyOf(result);
    }

    private static String value(Map<?,?> row, String key) {
        return Objects.toString(row.get(key),"");
    }

    private static int number(Map<?,?> row, String key) {
        return row.get(key) instanceof Number n ? n.intValue() : -1;
    }

    private static boolean completeCell(Object cell) {
        if (!(cell instanceof Map<?,?> data)) return false;
        for (String key : List.of("table","row","column","configuration","unit","rawValue")) {
            if (value(data,key).isBlank()) return false;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> support(Map<String,Object> line) {
        if (!(line.get("sources") instanceof List<?> sources)
                || !(line.get("evidenceIds") instanceof List<?> ids)) return List.of();
        var direct = new ArrayList<Map<String,Object>>();
        for (var item : sources) {
            if (!(item instanceof Map<?,?> src)) return List.of();
            if (!"FOR".equals(src.get("direction"))) continue;
            String quote = value(src,"quote"), evidence = value(src,"evidenceId");
            if (evidence.isBlank() || !ids.contains(evidence) || value(src,"scopeId").isBlank()
                    || value(src,"workId").isBlank() || quote.isBlank()
                    || !(src.get("anchor") instanceof Map<?,?> a)
                    || value(a,"versionId").isBlank() || value(a,"blockId").isBlank()
                    || number(a,"parseRev")<1 || number(a,"start")<0
                    || number(a,"end")-number(a,"start")!=quote.codePointCount(0,quote.length())
                    || (a.containsKey("page") && number(a,"page")<1)
                    || (a.containsKey("cell") && !completeCell(a.get("cell"))))
                return List.of();
            direct.add((Map<String,Object>)src);
        }
        return direct;
    }

    static String markdown(String title, String scopeId, List<Map<String,Object>> lines, String mode) {
        return markdown(title,scopeId,lines,mode,figure->"");
    }

    static String markdown(String title,String scopeId,List<Map<String,Object>> lines,String mode,
                           java.util.function.Function<Map<String,Object>,String> image) {
        var selection = select(lines,mode);
        if (!selection.hasBody()) throw new IllegalArgumentException("没有可导出的正文");
        var out = new StringBuilder("# ").append(plain(title)).append("\n\n");
        out.append("WORK".equals(mode) ? "工作稿" : "核验稿").append(" · 范围 ").append(plain(scopeId)).append("\n\n");
        for (var paragraph : selection.included()) {
            if (!paragraph.figure().isEmpty()) out.append(image.apply(paragraph.figure()));
            if (paragraph.numbers().isEmpty()) out.append("**【待核】** ");
            if (paragraph.caption()) out.append("**【图注】** ");
            out.append(plain(paragraph.text()));
            for (int n : paragraph.numbers()) out.append(" [").append(n).append(']');
            out.append("\n\n");
            if (!paragraph.reviewReason().isBlank())
                out.append("复核原因：").append(plain(paragraph.reviewReason())).append("\n\n");
        }
        if (!selection.works().isEmpty()) out.append("## 来源\n\n");
        for (var entry : selection.works().entrySet()) {
            out.append('[').append(entry.getValue().number()).append("] ");
            var sources = entry.getValue().excerpts();
            var first = sources.getFirst();
            for (String field : List.of("author","title","year")) {
                String v = value(first,field);
                if (!v.isBlank()) out.append(plain(v)).append(". ");
            }
            out.append("研究 ").append(plain(entry.getKey())).append("\n\n");
            for (var src : sources) {
                if (!scopeId.equals(src.get("scopeId"))) throw new IllegalArgumentException("证据范围不一致");
                appendEvidence(out,src);
            }
        }
        return out.toString();
    }

    private static void appendEvidence(StringBuilder out, Map<String,Object> src) {
        var a = (Map<?,?>)src.get("anchor");
        String filename = value(src,"filename");
        if (!filename.isBlank()) out.append(plain(filename)).append("，");
        out.append("版本 ").append(plain(value(a,"versionId"))).append("，解析修订 ").append(number(a,"parseRev"));
        if (number(a,"page")>0) out.append("，第 ").append(number(a,"page")).append(" 页");
        out.append("，块 ").append(plain(value(a,"blockId"))).append("，码点 [")
                .append(number(a,"start")).append(',').append(number(a,"end")).append(")");
        if (a.get("cell") instanceof Map<?,?> c) {
            out.append("，").append(plain(value(c,"table"))).append("，行 ").append(plain(value(c,"row")))
                    .append("，列 ").append(plain(value(c,"column"))).append("，配置 ").append(plain(value(c,"configuration")))
                    .append("，读数 ").append(plain(value(c,"rawValue"))).append(' ').append(plain(value(c,"unit")));
        }
        out.append("\n\n> ").append(plain(value(src,"quote"))).append("\n\n");
    }

    // All user-supplied fields are plain text, including metadata and PDF excerpts.
    // Escape syntax and block boundaries while keeping measures and decimals readable.
    private static final Pattern SYNTAX = Pattern.compile(
            "[&<>\\[\\]#\\\\*_`~|:$@^\\r\\n\\t\\u2028\\u2029]|(?i)(?<=www)\\.|^[+\\-=](?!\\d)|(?<=^\\d{1,9})[.)](?=\\s)");

    private static String plain(String text) {
        return SYNTAX.matcher(text.strip()).replaceAll(m -> "&#"+m.group().codePointAt(0)+";");
    }
}
