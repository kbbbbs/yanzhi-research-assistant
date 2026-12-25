package com.cupk.research.core;

import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.*;

/** E04: only the selected versions which actually report a claim can date it. */
public final class ResearchChronology {
    private ResearchChronology() {}

    private static final Pattern LABEL = Pattern.compile(
            "(?iU)(?:年份|公开日期|发表日期|出版日期|发布日期|出版年份|发表年份|year|date of publication|publication date|published(?: online)?)" +
            "(?:\\s*[:：]\\s*|\\s+|(?=\\d)|$)");
    private static final Pattern DATE = Pattern.compile(
            "(\\d{4})(?:(?:[-/年])(\\d{1,2})(?:(?:[-/月])(\\d{1,2})日?|月)?|年)?");
    private static final Pattern STAMP = Pattern.compile(
            "(?iU)^arxiv\\s*:\\s*(\\d{4}\\.\\d{4,5}v\\d+)(?:\\s*\\[[^]]{1,30}])?\\s+(\\d{1,2} [a-z]{3} \\d{4})(?:\\s|$)");
    private static final DateTimeFormatter ENGLISH_DAY = new DateTimeFormatterBuilder()
            .parseCaseInsensitive().appendPattern("d MMM uuuu").toFormatter(Locale.ENGLISH)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern END_HEADER = Pattern.compile(
            "(?iu)^(?:abstract|introduction|references|bibliography|摘要|引言|参考文献|正文|方法|实验结果)(?:\\s|[:：]|$)");
    private static final Pattern DOI = Pattern.compile("10\\.\\d{4,9}/[^\\s]+");
    private static final Pattern ARXIV = Pattern.compile("(\\d{4}\\.\\d{4,5}|[a-z.-]+/\\d{7})(?:v[1-9]\\d*)?");

    private static String text(Map<?,?> data, String key) {
        return Objects.toString(data.get(key),"").strip();
    }

    private static Map<?,?> metadata(Map<String,Object> paper) {
        return paper.get("metadata") instanceof Map<?,?> m ? m : Map.of();
    }

    private static List<?> blocks(Map<String,Object> paper) {
        return paper.get("blocks") instanceof List<?> list ? list : List.of();
    }

    private static boolean reference(Map<?,?> block) {
        return text(block,"type").equalsIgnoreCase("reference")
                || text(block,"text").matches("(?iu)^(?:references|bibliography|参考文献)[:：]?$");
    }

    private static String clean(String line) {
        // Match printed Latin ligatures for chronology only. Do not conflate 10² with 102
        // or change stored source text, offsets, or the exact selection check.
        return line.replace("ﬀ","ff").replace("ﬁ","fi").replace("ﬂ","fl")
                .replace("ﬃ","ffi").replace("ﬄ","ffl").replace("ﬅ","st").replace("ﬆ","st")
                .replaceAll("(?U)\\s+"," ").strip();
    }

    public static boolean containsOrigin(Map<String,Object> paper, String quote) {
        if (quote == null || quote.isBlank()) return false;
        String needle=clean(quote);
        for (var value:blocks(paper)) {
            if (!(value instanceof Map<?,?> block)) continue;
            if (reference(block)) break;
            if (clean(text(block,"text")).contains(needle)) return true;
        }
        return false;
    }

    private record Range(LocalDate start, LocalDate end, String reported, String basis) {
        Map<String,Object> fields() {
            return Map.of("start",start.toString(),"end",end.toString(),
                    "reportedDate",reported,"dateBasis",basis);
        }
    }

    // Parse the entire field. An invalid day must not be reinterpreted as a valid year.
    private static Range range(String value, String basis) {
        try {
            if (value.contains("T")) value=OffsetDateTime.parse(value).toLocalDate().toString();
            Matcher m=DATE.matcher(value);
            if (!m.matches()) return null;
            int y=Integer.parseInt(m.group(1));
            if (y < 1) return null;
            if (m.group(2)==null) return new Range(LocalDate.of(y,1,1),LocalDate.of(y,12,31),m.group(1),basis);
            var month=YearMonth.of(y,Integer.parseInt(m.group(2)));
            if (m.group(3)==null) return new Range(month.atDay(1),month.atEndOfMonth(),month.toString(),basis);
            var day=month.atDay(Integer.parseInt(m.group(3)));
            return new Range(day,day,day.toString(),basis);
        } catch (DateTimeException ignored) {
            return null;
        }
    }

    private static void fromMetadata(Map<?,?> source, List<Range> candidates) {
        var basis=text(source,"dateBasis");
        if (basis.isBlank()) basis=text(source,"dateSource");
        if (basis.isBlank() || basis.matches("(?iu).*(?:上传|补录|猜测|unknown|user|manual|upload|createdAt|updatedAt).*")) return;
        for (var key:List.of("publicationDate","published","publishedAt","year")) {
            var value=text(source,key);
            if (!value.isBlank()) {
                Range parsed=range(value,"出版信息 "+key+"="+value+" · "+basis);
                if (parsed!=null) candidates.add(parsed);
                break;
            }
        }
    }

    /** Accept a labelled source line or a labelled segment of a merged title block. */
    private static void header(String line, String location, List<Range> candidates) {
        Matcher stamp=STAMP.matcher(line);
        if (stamp.find()) {
            try {
                LocalDate day=LocalDate.parse(stamp.group(2),ENGLISH_DAY);
                candidates.add(new Range(day,day,day.toString(),location+" · "+stamp.group().strip()));
            } catch (DateTimeException ignored) { }
            return;
        }
        Matcher label=LABEL.matcher(line);
        if (!label.find()) return;
        if (label.start()>0 && (!line.matches("(?iu)^(?:题名|标题|作者|title|author|版本|version).*")
                || !Character.isWhitespace(line.charAt(label.start()-1)))) return;
        var rest=line.substring(label.end());
        Matcher date=DATE.matcher(rest);
        if (!date.lookingAt()) return;
        var suffix=rest.substring(date.end());
        if (!suffix.isBlank() && !suffix.matches("(?iU)^\\s*(?:【|版本|version\\b|作者|author\\b|doi\\b|arxiv\\b).*")) return;
        var result=range(date.group(),location+" · "+line.substring(label.start(),label.end()+date.end()));
        if (result!=null) candidates.add(result);
    }

    public static Map<String,Object> date(Map<String,Object> paper) {
        List<Range> found=new ArrayList<>();
        String pending="", previousLocation="";
        int number=0;
        scan: for (var entry:blocks(paper)) {
            if (!(entry instanceof Map<?,?> block)) continue;
            if (++number>16 || reference(block) || (block.get("page") instanceof Number n && n.intValue()>1)) break;
            String location="第 1 页 · 段 "+number;
            if (!text(block,"id").isBlank()) location+=" ("+text(block,"id")+")";
            for (String raw:text(block,"text").split("\\R",17)) {
                String line=raw.strip();
                if (line.isEmpty()) continue;
                if (END_HEADER.matcher(line).find()) break scan;
                if (!pending.isEmpty()) {
                    header(pending+" "+line,previousLocation+" → "+location,found);
                    pending="";
                }
                if (LABEL.matcher(line).matches()) {
                    pending=line;
                    previousLocation=location;
                } else if (line.length()<=1500) header(line,location,found);
            }
        }
        if (found.isEmpty()) {
            fromMetadata(paper,found);
            fromMetadata(metadata(paper),found);
        }
        if (found.isEmpty()) return Map.of();
        // Contradictory source dates require review. Compatible records retain the higher precision.
        var precise=found.getFirst();
        for (var item:found) {
            if (item.start.isAfter(precise.end) || item.end.isBefore(precise.start)) return Map.of();
            if (item.reported.length()>precise.reported.length()) precise=item;
        }
        return precise.fields();
    }

    public static Map<String,Object> earliest(List<Map<String,Object>> dates) {
        var valid=dates.stream().filter(ResearchChronology::valid).toList();
        if (valid.isEmpty()) return Map.of();
        var byBasis=Comparator.<Map<String,Object>,String>comparing(d->text(d,"dateBasis"));
        var lower=valid.stream().min(Comparator.<Map<String,Object>,String>comparing(d->text(d,"start")).thenComparing(byBasis)).orElseThrow();
        var upper=valid.stream().min(Comparator.<Map<String,Object>,String>comparing(d->text(d,"end")).thenComparing(byBasis)).orElseThrow();
        String from=text(lower,"start"), to=text(upper,"end");
        if (lower==upper) return Map.copyOf(lower);
        return Map.of("start",from,"end",to,"reportedDate",from+" 至 "+to,
                "dateBasis",text(lower,"dateBasis")+" · "+text(upper,"dateBasis"));
    }

    private static boolean valid(Map<String,Object> date) {
        if (date==null || date.isEmpty()) return false;
        try {
            return !LocalDate.parse(text(date,"start")).isAfter(LocalDate.parse(text(date,"end")));
        } catch (DateTimeException ignored) {
            return false;
        }
    }

    public static String compare(Map<String,Object> originDate, Map<String,Object> reportDate) {
        if (!valid(originDate) || !valid(reportDate)) return "UNCERTAIN";
        if (text(reportDate,"start").compareTo(text(originDate,"end"))>0) return "LATER";
        if (text(reportDate,"end").compareTo(text(originDate,"start"))<0) return "PRIOR";
        return "UNCERTAIN";
    }

    private static String normalized(Map<String,Object> paper,String key) {
        String value=text(paper,key);
        if (value.isBlank()) value=text(metadata(paper),key);
        return value.toLowerCase(Locale.ROOT);
    }

    private static String doi(Map<String,Object> paper) {
        String id=normalized(paper,"doi").replaceFirst("^(?:https?://(?:dx\\.)?doi\\.org/|doi:\\s*)","");
        return DOI.matcher(id).matches()?id:"";
    }

    private static String arxiv(Map<String,Object> paper) {
        for (String key:List.of("sourceVersion","arxivId")) {
            String id=normalized(paper,key).replaceFirst("^(?:https?://(?:www\\.)?arxiv\\.org/(?:pdf|abs)/|arxiv:\\s*)","")
                    .replaceFirst("\\.pdf$","");
            Matcher m=ARXIV.matcher(id);
            if (m.matches()) return m.group(1);
        }
        return "";
    }

    public static Map<String,String> identifiers(Map<String,Object> paper) {
        var ids=new LinkedHashMap<String,String>();
        String doi=doi(paper),arxiv=arxiv(paper);
        if(!doi.isEmpty()) ids.put("doi",doi);
        if(!arxiv.isEmpty()) ids.put("arxivId",arxiv);
        return ids;
    }

    private static boolean independent(Map<String,Object> a,Map<String,Object> b) {
        return "INDEPENDENT".equals(a.get("duplicateDecision")) && !text(b,"id").isEmpty()
                && text(a,"matchedVersionId").equals(text(b,"id"));
    }

    private static boolean confirmed(Map<String,Object> paper) {
        String work=text(paper,"workId");
        return !work.isEmpty() && (!work.equals(text(paper,"id"))
                || (paper.get("workRev") instanceof Number revision && revision.intValue()>1));
    }

    private enum Identity { SAME, DISTINCT, CONFLICT }
    private static Identity identity(Map<String,Object> a, Map<String,Object> b) {
        if (!text(a,"id").isEmpty() && text(a,"id").equals(text(b,"id"))) return Identity.SAME;
        String digest=text(a,"sha256");
        if (digest.matches("(?i)[0-9a-f]{64}") && digest.equalsIgnoreCase(text(b,"sha256"))) return Identity.SAME;
        String left=text(a,"workId"), right=text(b,"workId");
        if (!left.isEmpty() && left.equals(right)) return Identity.SAME;
        if (independent(a,b) || independent(b,a)) return Identity.DISTINCT;
        // S0 fills absent work IDs with each version's own ID. This is not an identity decision.
        if (confirmed(a) && confirmed(b)) return Identity.DISTINCT;
        String aDoi=doi(a), bDoi=doi(b), aArxiv=arxiv(a), bArxiv=arxiv(b);
        boolean bothDoi=!aDoi.isEmpty() && !bDoi.isEmpty();
        boolean bothArxiv=!aArxiv.isEmpty() && !bArxiv.isEmpty();
        boolean doiMatch=bothDoi && aDoi.equals(bDoi);
        boolean arxivMatch=bothArxiv && aArxiv.equals(bArxiv);
        if (bothDoi && bothArxiv && doiMatch!=arxivMatch) return Identity.CONFLICT;
        return doiMatch || arxivMatch ? Identity.SAME : Identity.DISTINCT;
    }

    static boolean incompatibleGroup(Map<String,Object> a,Map<String,Object> b) {
        if (independent(a,b) || independent(b,a)) return true;
        if (confirmed(a) && confirmed(b)) return !text(a,"workId").equals(text(b,"workId"));
        if (sameWork(a,b)) return false;
        return (!doi(a).isEmpty() && !doi(b).isEmpty() && !doi(a).equals(doi(b)))
                || (!arxiv(a).isEmpty() && !arxiv(b).isEmpty() && !arxiv(a).equals(arxiv(b)));
    }

    public static boolean sameWork(Map<String,Object> a, Map<String,Object> b) {
        return identity(a,b)==Identity.SAME;
    }

    public static boolean conflictingIdentity(Map<String,Object> a, Map<String,Object> b) {
        return identity(a,b)==Identity.CONFLICT;
    }
}
