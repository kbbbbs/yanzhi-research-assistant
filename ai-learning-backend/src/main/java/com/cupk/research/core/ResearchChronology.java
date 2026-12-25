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

    private static String cleanGlyph(String line) {
        // Match printed Latin ligatures for chronology only. Do not conflate 10² with 102
        // or change stored source text, offsets, or the exact selection check.
        return line.replace("ﬀ","ff").replace("ﬁ","fi").replace("ﬂ","fl")
                .replace("ﬃ","ffi").replace("ﬄ","ffl").replace("ﬅ","st").replace("ﬆ","st");
    }

    private static String clean(String line) {
        return cleanGlyph(line).replaceAll("(?U)\\s+"," ").strip();
    }

    private static final Pattern UNSAFE_PREFIX = Pattern.compile(
            "(?iu)(?:不(?!仅|同)|未(?!来)|否认|并非|无意|取消|放弃|转述|已有研究|前人|没有|"
            +"\\[\\d+(?:\\s*[,–-]\\s*\\d+)*]|\\b(?:not|never|no|without|neither|prior work|according to)\\b)"
            +"[^。！？；;.!?]{0,80}$");
    private static final Pattern GLYPH = Pattern.compile("(?U)\\s+|.");

    private static boolean word(int c) {
        return c>0 && c<128 && (Character.isLetterOrDigit(c) || c=='_');
    }

    private static boolean readable(Map<String,Object> paper,Map<?,?> block) {
        boolean incomplete="PARTIAL".equals(paper.get("status"))
                || paper.get("failedPages") instanceof Number n && n.intValue()>0;
        if(!(block.get("page") instanceof Number at) || !(paper.get("pages") instanceof List<?> pages))
            return !incomplete;
        boolean found=false;
        for(var entry:pages) {
            if(!(entry instanceof Map<?,?> page) || !(page.get("page") instanceof Number p)
                    || p.intValue()!=at.intValue())continue;
            if(page.get("error")!=null || !Set.of("READY","TEXT_READY","OCR_READY").contains(text(page,"status")))
                return false;
            found=true;
        }
        return found || !incomplete && !paper.containsKey("pageCount");
    }

    /** Map a normalized match back to the exact original code-point interval.
     * Do not accept partial ligatures or a fragment of another number or word. */
    private static Optional<Map<String,Object>> match(Map<String,Object> paper,String quote,boolean requireAnchor) {
        if(quote==null || quote.isBlank())return Optional.empty();
        String needle=clean(quote);
        if(needle.isEmpty())return Optional.empty();
        for(var item:blocks(paper)) {
            if(!(item instanceof Map<?,?> b))continue;
            if(reference(b))break;
            if(Set.of("summary","translation","translated","bibliography","citation","related_work","background")
                    .contains(text(b,"type").toLowerCase(Locale.ROOT)))continue;
            if(requireAnchor && (text(paper,"id").isEmpty() || !(paper.get("parseRevision") instanceof Number)
                    || text(b,"id").isEmpty()))continue;
            String raw=Objects.toString(b.get("text"),"");
            String normalized=clean(raw);
            int at=normalized.indexOf(needle);
            if(at<0 || !readable(paper,b))continue;
            // Map only matching blocks. Leading whitespace is stripped by clean().
            var offsets=new int[normalized.length()+1];
            Arrays.fill(offsets,-1);
            var glyph=GLYPH.matcher(raw);
            int pos=0;
            while(glyph.find() && pos<normalized.length()) {
                var piece=glyph.group();
                boolean space=Character.isWhitespace(piece.codePointAt(0)) || Character.isSpaceChar(piece.codePointAt(0))
                        || piece.charAt(0)=='\u0085';
                if(space && pos==0)continue;
                offsets[pos]=glyph.start();
                pos+=space ? 1 : cleanGlyph(piece).length();
                if(pos<=normalized.length())offsets[pos]=glyph.end();
            }
            for(;at>=0;at=normalized.indexOf(needle,at+1)) {
                int end=at+needle.length();
                int a=offsets[at], z=offsets[end];
                if(a<0 || z<=a)continue;
                if(a>0 && word(raw.codePointBefore(a)) && word(raw.codePointAt(a)))continue;
                if(z<raw.length() && word(raw.codePointBefore(z)) && word(raw.codePointAt(z)))continue;
                if(UNSAFE_PREFIX.matcher(normalized.substring(Math.max(0,at-100),at)).find())continue;
                String original=raw.substring(a,z);
                if(!clean(original).equals(needle))continue;
                var result=new LinkedHashMap<String,Object>();
                result.put("versionId",paper.get("id"));
                result.put("parseRev",paper.get("parseRevision"));
                result.put("blockId",b.get("id"));
                if(b.get("page") instanceof Number n && n.intValue()>0)result.put("page",n.intValue());
                result.put("start",raw.codePointCount(0,a));
                result.put("end",raw.codePointCount(0,z));
                result.put("quote",original);
                return Optional.of(result);
            }
        }
        return Optional.empty();
    }

    public static Optional<Map<String,Object>> locateOrigin(Map<String,Object> paper,String quote) {
        return match(paper,quote,true);
    }

    public static boolean containsOrigin(Map<String,Object> paper,String quote) {
        return match(paper,quote,false).isPresent();
    }

    private static final Pattern HEADER_ID=Pattern.compile("(?i)^arxiv:(\\d{4}\\.\\d{4,5}v[1-9]\\d*)$");
    private static final Pattern MARGIN_ID=Pattern.compile("(?i)^arxiv:(\\d{4}\\.\\d{4,5}v[1-9]\\d*)"
            +"\\[([a-z][a-z0-9.-]{0,29})](\\d{1,2})([a-z]{3})(\\d{4})$");
    private static final Pattern LINE=Pattern.compile("[^\\r\\n]+");

    /** A first-line identifier or a standalone, dated page-one stamp. Body
     * mentions, citations and later pages do not establish document identity. */
    public static Map<String,Object> firstPageIdentity(String raw) {
        if(raw==null || raw.isBlank())return Map.of();
        var lines=LINE.matcher(raw);
        boolean first=true;
        Map<String,Object> result=Map.of();
        while(lines.find()) {
            String line=lines.group().strip();
            if(line.isEmpty())continue;
            if(line.matches("(?iu)^(?:references|bibliography|参考文献)[:：]?$"))break;
            boolean leading=first;
            first=false;
            if(line.length()>200 || !line.regionMatches(true,0,"a",0,1))continue;
            var part=LINE.matcher(raw).region(lines.start(),Math.min(raw.length(),lines.start()+240));
            StringBuilder compact=new StringBuilder();
            while(part.find()) {
                compact.append(part.group().replaceAll("(?U)\\s+",""));
                String chunk=compact.toString().toLowerCase(Locale.ROOT);
                if(!"arxiv:".startsWith(chunk) && !chunk.startsWith("arxiv:"))break;
                var id=HEADER_ID.matcher(chunk);
                var dated=MARGIN_ID.matcher(chunk);
                String version, day="";
                if(dated.matches()){
                    version=dated.group(1);
                    try {
                        day=LocalDate.parse(dated.group(3)+" "+dated.group(4)+" "+dated.group(5),ENGLISH_DAY).toString();
                    } catch(DateTimeException invalid) {break;}
                } else if(leading && part.end()==lines.end() && id.matches())version=id.group(1);
                else continue;
                if(!result.isEmpty() && !version.equals(result.get("version")))return Map.of();
                int start=raw.codePointCount(0,lines.start());
                result=Map.of("version",version,"page",1,"start",start,
                        "end",start+raw.codePointCount(lines.start(),part.end()),"quote",raw.substring(lines.start(),part.end()),
                        "date",day);
                break;
            }
        }
        return result;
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

    // Publication notices can be below the abstract. Require the whole formal
    // notice on page one; a venue mention, volume or copyright alone is insufficient.
    private static final Pattern CONFERENCE=Pattern.compile(
            "(?iU)^Proceedings of the [1-9]\\d{0,2} ?(?:st|nd|rd|th) International Conference on "
            +"[\\p{L} &'\\-]{2,100}(?:, [\\p{L} .’'\\-]{2,60}){1,3}, PMLR [1-9]\\d{0,4}, "
            +"((?:19|20)\\d{2})\\. Copyright (?:© ?|\\(c\\) ?)?((?:19|20)\\d{2})"
            +"(?: by the author(?:s|\\(s\\))?)?\\.?$");
    private static final Pattern PUBLICATION_EXCLUSION=Pattern.compile(
            "(?iU)^(?:\\d+(?:\\.\\d+)*\\.?\\s+)?(?:references|bibliography|related work|background|"
            +"literature review|参考文献|研究背景|相关工作|文献综述)\\s*[:：]?$");
    private static final Pattern ATTRIBUTION_LEAD=Pattern.compile(
            "(?iU)(?:\\baccording to\\b|\\bas (?:reported|cited) in\\b|\\bet al\\.|"
            +"文献|转述|\\[\\d+(?:[-,， ]+\\d+)*])[^。！？.!?]{0,80}[:：,，]?$");
    private static final Set<String> VENUE_BLOCKS=Set.of("","paragraph","text","header","footer","footnote","publication","copyright");

    /** False denotes an ambiguous formal notice, not merely an absent notice. */
    private static boolean proceedings(Map<String,Object> paper,List<Range> dates) {
        StringBuilder notice=new StringBuilder();
        var locations=new LinkedHashSet<String>();
        boolean attributed=false;
        int blockNo=0;
        String matched="";
        for(var entry:blocks(paper)) {
            blockNo++;
            if(!(entry instanceof Map<?,?> block))continue;
            if(block.get("page") instanceof Number n && n.intValue()>1)break;
            String kind=text(block,"type").toLowerCase(Locale.ROOT);
            String body=text(block,"text");
            if(reference(block) || PUBLICATION_EXCLUSION.matcher(body).matches())break;
            if(!(block.get("page") instanceof Number page) || page.intValue()!=1 || !VENUE_BLOCKS.contains(kind)
                    || Boolean.TRUE.equals(block.get("needsReview")) || !readable(paper,block)) {
                notice.setLength(0);
                attributed=Set.of("citation","related_work","background","bibliography").contains(kind);
                continue;
            }
            String location="段 "+blockNo+(text(block,"id").isEmpty()?"":" ("+text(block,"id")+")");
            for(String raw:body.split("\\R")) {
                String line=raw.strip();
                if(line.isEmpty())continue;
                if(PUBLICATION_EXCLUSION.matcher(line).matches())return true;
                boolean cited=attributed;
                attributed=ATTRIBUTION_LEAD.matcher(line).find();
                if(line.regionMatches(true,0,"Proceedings",0,11)) {
                    notice.setLength(0);
                    locations.clear();
                    if(cited)continue;
                } else if(notice.isEmpty())continue;
                if(notice.length()+line.length()>420) {
                    notice.setLength(0);
                    continue;
                }
                if(!notice.isEmpty())notice.append('\n');
                notice.append(line);
                locations.add(location);
                String normalized=clean(notice.toString());
                var footer=CONFERENCE.matcher(normalized);
                if(!footer.matches())continue;
                if(!footer.group(1).equals(footer.group(2)) || !matched.isEmpty() && !matched.equals(normalized))
                    return false;
                if(matched.isEmpty()) {
                    matched=normalized;
                    dates.add(range(footer.group(1),"第 1 页 · "+String.join(" → ",locations)+" · "+notice));
                }
                notice.setLength(0);
            }
        }
        return true;
    }

    public static Map<String,Object> date(Map<String,Object> paper) {
        List<Range> found=new ArrayList<>();
        if(metadata(paper).get("arxivStamp") instanceof Map<?,?> stamp) {
            var verified=firstPageIdentity(Objects.toString(stamp.get("quote"),""));
            if(!verified.isEmpty() && text(paper,"sourceVersion").equals(verified.get("version"))) {
                var day=range(text(verified,"date"),"第 1 页 · "+text(stamp,"quote"));
                if(day!=null)found.add(day);
            }
        }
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
        int headerCount=found.size();
        if(!proceedings(paper,found))return Map.of();
        if (found.isEmpty() || found.size()>headerCount) {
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

    private static String arxiv(Map<String,Object> paper,String key) {
        String id=normalized(paper,key).replaceFirst("^(?:https?://(?:www\\.)?arxiv\\.org/(?:pdf|abs)/|arxiv:\\s*)","")
                .replaceFirst("\\.pdf$","");
        Matcher m=ARXIV.matcher(id);
        return m.matches()?m.group(1):"";
    }

    public static boolean inconsistentArxiv(Map<String,Object> paper) {
        String original=arxiv(paper,"sourceVersion"), imported=arxiv(paper,"arxivId");
        return !original.isEmpty() && !imported.isEmpty() && !original.equals(imported);
    }

    private static String arxiv(Map<String,Object> paper) {
        if(inconsistentArxiv(paper))return "";
        String original=arxiv(paper,"sourceVersion");
        return original.isEmpty()?arxiv(paper,"arxivId"):original;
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
        if(inconsistentArxiv(a) || inconsistentArxiv(b)) {
            if(!aDoi.isEmpty() && aDoi.equals(bDoi))return Identity.CONFLICT;
            for(String key:List.of("sourceVersion","arxivId")){
                String id=arxiv(a,key);
                if(!id.isEmpty() && (id.equals(arxiv(b,"sourceVersion")) || id.equals(arxiv(b,"arxivId"))))
                    return Identity.CONFLICT;
            }
            return Identity.DISTINCT;
        }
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
