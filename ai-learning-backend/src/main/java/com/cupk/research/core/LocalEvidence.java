package com.cupk.research.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extract auditable observations from a single pinned document. An observation
 * is not a verdict. Version identity, chronology and quantifiers are evaluated
 * outside this class. No generated text is searched.
 */
public final class LocalEvidence {
    private LocalEvidence() {}

    private static final String DECIMAL = "(?<![\\w.])[-+−]?\\d+(?:\\.\\d+)?(?![\\d.]*\\d)";
    private static final Pattern NUMBER = Pattern.compile(DECIMAL);
    private static final Pattern LINES = Pattern.compile("[^\\r\\n]+");
    private static final Pattern EXCLUDE = rx(
            "尚无(?:实验|数据)|未来|计划|拟验证|拟开展|有待|将检验|预计|预期|是否|假设|可能改善|未(?:能)?(?:开展|完成|进行|提供|验证|测试|报告|采用)"
            + "|不(?:提供|报告|包含)|没有(?:实验|进行|报告|采用)|先前研究|已有研究|他人(?:实验|报告)|文献\\s*\\[\\d+\\]|据报道"
            + "|\\b(?:future work|propos(?:e|ed) to|plan(?:ned)? to|aim to|intend to|will (?:study|test|evaluate)|"
            + "expected|previous (?:studies|work)|prior work|reported by|et al\\.|not (?:tested|evaluated|measured|reported)|"
            + "no experiments?|did not|do not|never tested|hypothesize|remains open)\\b");
    // For EXISTS, scope non-use to the named method. No improvement still implies
    // an experiment if that method has its own measured result.
    private static final Pattern NEGATED_USE=rx("(?:不|未|没(?:有)?)(?:曾|能|再|被|实际|直接|真正|明确)*(?:采用|使用|启用|应用|引入|选用|包含|用到|用|含|带)"
            +"|\\b(?:without|(?:did not|do not|does not|never) (?:use|adopt|include|implement|employ)"
            +"|(?:not|never) (?:using|adopting|including|implementing|employing)"
            +"|(?:(?:was|is|were) )?(?:not|never) (?:used|adopted|included|implemented|employed))\\b");
    private static final Pattern ABSENT_METHOD=rx("(?:无|没有|非|\\b(?:no(?:\\s+form\\s+of)?|not|non))\\s*$");
    private static final Pattern NO_GAIN=rx("\\b(?:did|do) not (?:improve|outperform|reduce|increase|decrease)\\b");
    // Identifying a citation and attributing an observation are different tests.
    // Only an explicit local experiment can disambiguate a method citation.
    private static final String NUMERIC_CITE="[\\[［]\\s*\\d+(?:\\s*[,，、–—-]\\s*\\d+)*\\s*[\\]］]";
    private static final Pattern CITATION=rx(NUMERIC_CITE
            +"|\\bet\\s+al\\.|[（(](?:[^)（(。;；\\n]{1,65}?[，, ]\\s*)?(?:19|20)\\d{2}[a-z]?[)）]");
    private static final Pattern SECONDARY=rx("转述|援引|综述|相关工作|以往(?:研究|工作)|其他(?:研究|论文)|他人(?:论文|研究)"
            +"|前人|背景引用|据(?:文献|原文)|\\b(?:related work|according to|as reported in|literature review|"
            +"earlier studies|other authors|previous research|prior studies)\\b");
    private static final Pattern BACKGROUND=rx("相关工作|研究背景|文献(?:回顾|综述)|相关研究"
            +"|\\b(?:related work|prior work|literature review|background)\\b");
    private static final Pattern OWN_MEASUREMENT=rx("(?:(?:我们|本文|本研究)(?:采用|使用|基于)\\s*"
            +NUMERIC_CITE+"[^。；;.!?]{0,80}(?:实测|测得|独立完成|开展了|进行了)"
            +"|\\bwe (?:use|adopt|used|adopted)\\s*"+NUMERIC_CITE
            +"[^。；;.!?]{0,80}\\b(?:measured|evaluated|tested|conducted)\\b)");
    private static final Pattern METRICS = rx(
            "NLL|accuracy|precision|recall|perplexity|PSNR|SSIM|MAE|RMSE|MSE|AUC|F1(?:.score)?|IoU|BLEU|"
            + "loss|error|latency|throughput|runtime|time|memory|负对数似然|准确率|正确率|精确率|召回率|"
            + "误差|交并比|相关系数|损失|精度|耗时|延迟|显存|吞吐量|时延|得分|错误率");
    private static final Pattern REPORTED = rx("测试|实验|观测|评测|结果|测量|实测|"
            + "\\b(?:experiment\\w*|evaluat\\w+|tested|test set|benchmark\\w*|measured|achieved|obtained|results?)\\b");
    private static final Pattern IMAGE = rx("图像|图象|图像建模|图片|image|CIFAR(?:-?10|100)?|vision");
    private static final Pattern AUDIO = rx("声音|语音|音频|声学|audio|speech|sound");
    private static final Pattern VIDEO = rx("视频|video");
    private static final Pattern SET = rx("\\b(?:[A-Za-z][A-Za-z0-9-]*(?:Set|Image|Audio|Video)(?:-[\\w-]+)?|CIFAR-?\\d+|ImageNet)\\b");
    private static final Pattern SPLIT = rx("\\bsplit[-_][\\w-]+\\b");
    private static final Pattern LAYERS = rx("(?:[一二三四五六七八九十百两\\d]+\\s*层|\\d+[- ]layers?\\b)");
    private static final String UNIT = "(?:bits?/(?:dim|d(?:imension)?|sample|pixel)|bpd|%|％|[mμnu]?s\\b|"
            + "[KMGT]i?B\\b|(?:samples|tokens|images)/s\\b|毫秒|秒|分钟)";
    private static final Pattern AMBIGUOUS_VALUE = rx(
            "或\\s*[-+\\d]|\\bor\\s+[-+\\d]|\\bbits?/dim\\s+per\\s+\\w+|"
            + "\\d\\s*[-~至到]\\s*\\d+(?:\\.\\d+)?\\s*"+UNIT);
    private static final Pattern DEVICE=rx("(?<![a-z0-9])(?:(?:GPU|CPU|TPU)[-_:=][a-z0-9_-]+|[AHV]\\d{2,3}[a-z]?|RTX[- ]?\\d{4})(?![a-z0-9])");
    private static final Pattern LOAD=rx("(?:batch(?:[ _-]?size)?|批量(?:大小)?|工作量)\\s*(?:[=:：]|为)?\\s*\\d+");
    private static final Pattern BAD_COMPARISON = rx("预算不同|评测协议不同|划分不同|不同(?:的)?(?:训练预算|评测协议|数据划分)|"
            + "different (?:training budgets?|protocols?|splits?)");
    private static final Set<String> SKIP = Set.of("heading","header","footer","biography","reference","bibliography",
            "title","caption","table_caption","translated","translation","summary");
    private static final Pattern MEASURE = rx("("+DECIMAL+")\\s*("+UNIT+")?");
    private static final Pattern PREDICATE = rx("^(?:\\s|[:=：，,]|"
            + "的|为|达到|取得|得到|测试集|验证集|报告|分别|得分|峰值|测得|结果|值|"
            + "is\\b|of\\b|was\\b|has\\b|achieve[sd]?\\b|scored?\\b|obtained\\b|"
            + "test\\b|validation\\b|with\\b|an?\\b|using\\b|on\\b)*$");
    private static Pattern rx(String expression) { return Pattern.compile(expression, Pattern.CASE_INSENSITIVE); }

    private record Span(String blockId, Integer page, String text, int start, int end, boolean background, boolean reference, boolean table, boolean unverified) {
        String quote() { return text.substring(start,end); }
        Map<String,Object> located(Map<String,Object> paper,String role) {
            var anchor=new LinkedHashMap<String,Object>();
            anchor.put("versionId",paper.get("id"));
            anchor.put("parseRev",paper.get("parseRevision"));
            anchor.put("blockId",blockId);
            anchor.put("start",text.codePointCount(0,start));
            anchor.put("end",text.codePointCount(0,end));
            if(page!=null && page>0) anchor.put("page",page);
            var row=new LinkedHashMap<String,Object>();
            row.put("anchor",anchor);
            row.put("role",role);
            row.put("quote",quote());
            return row;
        }
    }

    private record NumberAt(BigDecimal value, String unit, int position) {
        String display() { return value.toPlainString() + (unit.isEmpty() ? "" : " "+unit); }
    }

    private static String get(Map<?,?> row,String key) { return Objects.toString(row.get(key),"").strip(); }
    private static Pattern term(String value) {
        String quoted=Pattern.quote(value.strip()).replace(" ","\\E\\s+\\Q");
        return rx((value.matches("^[A-Za-z0-9].*")?"(?<![A-Za-z0-9_-])":"")+quoted+
                (value.matches(".*[A-Za-z0-9]$")?"(?![A-Za-z0-9_-])":""));
    }

    private static boolean contains(String text,String expected) {
        return !expected.isBlank() && term(expected).matcher(text).find();
    }

    private static boolean objectMatches(String text,String object) {
        return switch (object.toLowerCase(Locale.ROOT)) {
            case "图像","图像建模","图像任务","图片","image","image modeling","image modelling" -> IMAGE.matcher(text).find();
            case "语音","音频","音频建模","音频任务","声音","audio","audio modeling" -> AUDIO.matcher(text).find();
            case "视频","视频建模","视频任务","video","video modeling" -> VIDEO.matcher(text).find();
            default -> contains(text,object);
        };
    }

    // A word boundary alone also matches the tail of “non-local attention”.
    private static final Pattern LOCAL_ATTENTION=rx("(?<!非)局部(?:自)?注意力|(?<![-‐‑‒–—−])\\blocal\\s+(?:self[- ])?attention\\b");
    private static Pattern methodTerm(String method) {
        return Set.of("局部注意力","local attention").contains(method.toLowerCase(Locale.ROOT))
                ? LOCAL_ATTENTION : term(method);
    }

    private static boolean methodMatches(String text,String method) {
        return !method.isBlank() && methodTerm(method).matcher(text).find();
    }

    private static String first(Pattern pattern,String text) {
        Matcher match=pattern.matcher(text);
        return match.find() ? match.group() : "";
    }

    private static boolean mixedModalities(String text) {
        int count=0;
        for(Pattern modality:List.of(IMAGE,AUDIO,VIDEO))if(modality.matcher(text).find())count++;
        return count>1;
    }

    private static boolean conflicting(Pattern pattern,String text,String expected) {
        Matcher match=pattern.matcher(text);
        String first=expected;
        while(match.find()){
            if(first.isEmpty())first=match.group();
            else if(!first.equalsIgnoreCase(match.group()))return true;
        }
        return false;
    }

    private static boolean usableContext(String previous,String current) {
        // Suppress modality bleed. A method description may supply the setting
        // of the following result, never a missing result or baseline value.
        // The caller only retains a previous span after its exclusion checks.
        if(previous.length()>1600 || hasMetricAndNumber(previous)) return false;
        for(Pattern modality:List.of(IMAGE,AUDIO,VIDEO))
            if(modality.matcher(current).find() && !modality.matcher(previous).find()) return false;
        return true;
    }

    private static boolean hasMetricAndNumber(String text) {
        return METRICS.matcher(text).find() && NUMBER.matcher(text).find();
    }

    // Only use frozen blocks. The derived section outline is not a pinned input.
    private static final Pattern HEADING_LEVEL=rx("^\\s*(?:(\\d+(?:\\.\\d+)*)\\.?|(#{1,6}))\\s+");
    private static int headingLevel(String title) {
        var prefix=HEADING_LEVEL.matcher(title);
        if(!prefix.find())return 1;
        return prefix.group(1)==null ? prefix.group(2).length() : prefix.group(1).split("\\.").length;
    }

    private static String exclusion(Span span) {
        return exclusion(span,false);
    }

    private static String exclusion(Span span,boolean existence) {
        String text=span.quote();
        if(span.background || SECONDARY.matcher(text).find())return "REFERENCE_ONLY";
        String intent=existence ? NO_GAIN.matcher(NEGATED_USE.matcher(text).replaceAll(" ")).replaceAll(" ") : text;
        if(EXCLUDE.matcher(intent).find() || !existence && NEGATED_USE.matcher(text).find())return "EXCLUDED_INTENT";
        var citation=CITATION.matcher(text);
        if(citation.find() && (!OWN_MEASUREMENT.matcher(text).find() || citation.find()))return "REFERENCE_ONLY";
        return "";
    }

    private static List<Span> lines(Map<String,Object> paper,boolean includeReferences) {
        return lines(paper,includeReferences,false);
    }

    private static List<Span> lines(Map<String,Object> paper,boolean includeReferences,boolean includeTables) {
        var spans=new ArrayList<Span>();
        if(!(paper.get("blocks") instanceof List<?> blocks)) return spans;
        Set<Integer> unverifiedPages=new HashSet<>();
        if(paper.get("pages") instanceof List<?> pages)for(var item:pages)
            if(item instanceof Map<?,?> p && p.get("page") instanceof Number n &&
                    ("DEEPSEEK_OCR".equals(p.get("method")) || Boolean.TRUE.equals(p.get("needsReview"))))
                unverifiedPages.add(n.intValue());
        int backgroundLevel=0;
        for(Object entry:blocks) {
            if(!(entry instanceof Map<?,?> b) || get(b,"id").isEmpty() || !(b.get("text") instanceof String raw)) continue;
            String kind=get(b,"type").toLowerCase(Locale.ROOT);
            if(kind.equals("heading")) {
                int level=headingLevel(raw);
                if(level<=backgroundLevel)backgroundLevel=0;
                if(backgroundLevel==0 && BACKGROUND.matcher(raw).find())backgroundLevel=level;
            }
            boolean background=backgroundLevel>0 || Set.of("background","citation","related_work").contains(kind);
            boolean reference=kind.equals("reference") || kind.equals("bibliography");
            if(SKIP.contains(kind) && !(includeReferences && reference)
                    && !(includeTables && (kind.equals("table_caption") || kind.equals("caption")))) {
                spans.add(null);
                continue;
            }
            Integer page=b.get("page") instanceof Number p ? p.intValue() : null;
            boolean unverified=Boolean.TRUE.equals(b.get("needsReview")) || "OCR_UNVERIFIED".equals(b.get("status"))
                    || unverifiedPages.contains(page);
            Matcher lines=LINES.matcher(raw);
            while(lines.find()){
                int start=lines.start(), end=lines.end();
                while(start<end && Character.isWhitespace(raw.charAt(start))) start++;
                while(end>start && Character.isWhitespace(raw.charAt(end-1))) end--;
                if(start<end)spans.add(new Span(get(b,"id"),page,raw,start,end,background,reference,kind.equals("table"),unverified));
            }
        }
        return spans;
    }

    public static List<Map<String,Object>> find(Map<String,Object> claim, Map<String,Object> paper) {
        if(!(claim.get("conditions") instanceof Map<?,?> c) || get(paper,"id").isBlank()
                || !(paper.get("parseRevision") instanceof Number))return List.of();
        String type=get(claim,"claimType");
        if(type.equals("RELATION")) return relation(c,paper);
        if(c.get("versionIds") instanceof List<?> ids && !ids.isEmpty() && !ids.contains(paper.get("id")))return List.of();
        List<Map<String,Object>> result=new ArrayList<>();
        Span previous=null;
        boolean numeric=Set.of("VALUE","EFFICIENCY","EFFECT").contains(type);
        boolean peak=type.equals("EFFICIENCY") && "MEMORY".equals(c.get("efficiencyType"))
                && rx("峰值|最大|peak|max(?:imum)? (?:GPU )?memory").matcher(get(claim,"text")+" "+get(c,"metric")).find();
        var spans=lines(paper,false);
        for(int i=0;i<spans.size();i++) {
            Span current=spans.get(i);
            if(current!=null) {
                if(current.table && numeric){
                    int start=i;
                    while(i+1<spans.size() && spans.get(i+1)!=null && current.blockId.equals(spans.get(i+1).blockId))i++;
                    var finding=type.equals("VALUE") ? tableFinding(c,paper,spans.subList(start,i+1))
                            : mark(current.located(paper,"LIMITATION"),"CONTEXT","TABLE_REVIEW_REQUIRED","LIMITATION");
                    if(finding!=null)result.add(finding);
                    previous=null;
                    continue;
                }
                String row=current.quote();
                if(numeric && !TableObservation.tableMatches(row,get(c,"tableNumber"))){
                    previous=null;
                    continue;
                }
                String excluded=exclusion(current,type.equals("EXISTS"));
                if(current.unverified)excluded="TABLE_REVIEW_REQUIRED";
                if(peak && excluded.isEmpty()){
                    String match=get(claim,"text").contains("显存") || get(c,"metric").contains("显存")
                        ? "峰值显存|显存峰值|最大显存|peak (?:GPU memory|VRAM)|max(?:imum)? GPU memory"
                        : "峰值(?:显存|内存)|(?:显存|内存)峰值|最大(?:显存|内存)|(?:peak|max(?:imum)?) (?:GPU )?(?:memory|VRAM)";
                    if(!rx(match).matcher(row).find() || rx("平均|均值|average|mean").matcher(row).find())
                        excluded="NO_RESOURCE_MEASUREMENT";
                }
                boolean usePrevious=excluded.isEmpty() && previous!=null && get(c,"tableNumber").isEmpty()
                        && usableContext(previous.quote(),row);
                Map<String,Object> found=inspect(type,c,paper,current,null,excluded);
                if(usePrevious && (found==null || "CONTEXT".equals(found.get("signal")))) {
                    var combined=inspect(type,c,paper,current,previous,"");
                    if(combined!=null)found=combined;
                }
                if(found!=null)result.add(found);
                // A cited method cannot supply missing settings for the next result.
                previous=excluded.isEmpty()?current:null;
            } else previous=null;
        }
        if(type.equals("EXISTS"))addExperiment(c,paper,result);
        return result;
    }

    // Existence alone: a methods paragraph and the authors' measured row can be
    // on separate pages. Never promote a joint reading to a numerical or causal claim.
    private static final Pattern OWN_METHOD=rx("\\bwe\\s+(?:implement|mask|apply|use|train|employ|adopt|develop|evaluate)\\b");
    private static final Pattern CAPTION=rx("^table\\s+[0-9]+[.: ]");
    private static final Pattern MEASURED_ROW=rx("^ours\\s+([1-9]d)\\s+local\\b[^\\r\\n]*?\\s[0-9]+\\s+\\d+\\.\\d+(?:\\s|$)");

    private record Box(double left,double right,double baseline) {
        static Box read(Object value) {
            if(!(value instanceof List<?> points) || points.size()!=4
                    || !(points.get(0) instanceof Number x) || !(points.get(1) instanceof Number y)
                    || !(points.get(2) instanceof Number r) || !(points.get(3) instanceof Number b))return null;
            double left=x.doubleValue(),top=y.doubleValue(),right=r.doubleValue(),bottom=b.doubleValue();
            return left>=0 && left<right && right<=1 && top>=0 && top<bottom && bottom<=1
                    ? new Box(left,right,bottom) : null;
        }
        boolean under(Box title){
            return left>=title.left-.015 && right<=title.right+.015
                    && baseline>title.baseline && baseline-title.baseline<=.32;
        }
    }

    // A PDF row may consist of separate model, parameter and score callbacks.
    // Join only for matching. Quotes and offsets always belong to the original blocks.
    private record ExperimentRow(List<Span> cells, String text) {}
    private static ExperimentRow experimentRow(List<Span> lines,int index,Map<String,Box> boxes,Span caption){
        Span first=lines.get(index);
        Box title=boxes.get(caption.blockId), start=boxes.get(first.blockId);
        if(title==null && start==null)return new ExperimentRow(List.of(first),first.quote());
        if(title==null || start==null)return new ExperimentRow(List.of(first),"");
        if(!start.under(title))return new ExperimentRow(List.of(first),"");
        var cells=new ArrayList<Span>();
        cells.add(first);
        double right=start.right;
        boolean valid=true;
        for(int i=index+1;i<lines.size();i++){
            var next=lines.get(i);
            if(next==null || !first.page.equals(next.page) || CAPTION.matcher(next.quote()).find())break;
            Box b=boxes.get(next.blockId);
            if(b==null || !b.under(title) || Math.abs(b.baseline-start.baseline)>.003)break;
            if(b.left<right-.002 || next.unverified || !exclusion(next).isEmpty())valid=false;
            cells.add(next);
            right=b.right;
        }
        return new ExperimentRow(cells,valid ? String.join(" ",cells.stream().map(Span::quote).toList()) : "");
    }

    private static boolean alignedMeasurement(ExperimentRow header,ExperimentRow row,Map<String,Box> boxes){
        if(header.cells.size()==1 && row.cells.size()==1)return true;
        // Multi-level layouts require a separate parameter heading. NLL may span datasets.
        var parameters=header.cells.stream().filter(s->s.quote().matches("(?i)bsize|window")).toList();
        if(parameters.size()!=1 || row.cells.size()<3)return false;
        Box model=boxes.get(header.cells.getFirst().blockId);
        Box parameter=boxes.get(parameters.getFirst().blockId);
        Box label=boxes.get(row.cells.getFirst().blockId);
        if(model==null || parameter==null || label==null || Math.abs(model.left-label.left)>.012
                || label.baseline<=model.baseline || label.right>=parameter.left)return false;
        var size=row.cells.get(1);
        var value=row.cells.get(2);
        Box sizeBox=boxes.get(size.blockId), valueBox=boxes.get(value.blockId);
        return sizeBox!=null && valueBox!=null && size.quote().matches("[0-9]+")
                && Math.abs(sizeBox.left-parameter.left)<=.012 && sizeBox.right<=parameter.right+.009
                && valueBox.left>parameter.right+.003 && value.quote().matches("[0-9]+\\.[0-9]+");
    }

    private static void addExperiment(Map<?,?> c,Map<String,Object> paper,List<Map<String,Object>> results){
        if(!Set.of("局部注意力","local attention").contains(get(c,"method").toLowerCase(Locale.ROOT))
                || !Set.of("实验","实验报告","experiment","experiments","empirical","实证","实证实验")
                    .contains(get(c,"workType").toLowerCase(Locale.ROOT))
                || !objectMatches("image",get(c,"object"))
                || c.keySet().stream().anyMatch(k->!Set.of("method","workType","object","dataset","versionIds").contains(k)))
            return;
        var methods=new HashMap<String,Span>();
        Span caption=null;
        ExperimentRow header=null;
        var boxes=new HashMap<String,Box>();
        if(paper.get("blocks") instanceof List<?> blocks)for(var obj:blocks)if(obj instanceof Map<?,?> block){
            var box=Box.read(block.get("bbox"));
            if(box!=null)boxes.put(get(block,"id"),box);
        }
        int distance=0;
        var source=lines(paper,false,true);
        for(int i=0;i<source.size();i++){
            Span line=source.get(i);
            if(line==null || line.unverified || line.background || line.page==null){
                caption=null;
                header=null;
                continue;
            }
            String raw=line.quote();
            if(CAPTION.matcher(raw).find()){
                header=null;
                caption=null;
                distance=0;
                String dataset=get(c,"dataset");
                if(exclusion(line).isEmpty() && IMAGE.matcher(raw).find() && !mixedModalities(raw)
                        && (dataset.isEmpty() || contains(raw,dataset) && !conflicting(SET,raw,dataset))
                        && rx("\\b(?:test|validation)\\b").matcher(raw).find()
                        && rx("\\bbits?/dim\\b").matcher(raw).find())caption=line;
                continue;
            }
            if(!exclusion(line).isEmpty())continue;
            if(!line.table && OWN_METHOD.matcher(raw).find() && methodMatches(raw,get(c,"method"))
                    && !mixedModalities(raw) && !AUDIO.matcher(raw).find() && !VIDEO.matcher(raw).find()){
                Matcher dim=rx("\\b(?:([1-9]d)\\s+and\\s+)?([1-9]d)\\s+local\\b").matcher(raw);
                while(dim.find())for(int group=1;group<=2;group++)
                    if(dim.group(group)!=null)methods.put(dim.group(group).toLowerCase(Locale.ROOT),line);
            }
            if(caption==null || !line.page.equals(caption.page) || ++distance>24)continue;
            var physical=experimentRow(source,i,boxes,caption);
            i+=physical.cells.size()-1;
            if(rx("\\bNLL\\b").matcher(physical.text).find() && rx("^\\s*(?:model|method)\\b").matcher(physical.text).find()){
                header=physical;
                continue;
            }
            if(header==null)continue;
            var row=MEASURED_ROW.matcher(physical.text);
            if(!row.find() || !alignedMeasurement(header,physical,boxes))continue;
            Span method=methods.get(row.group(1).toLowerCase(Locale.ROOT));
            if(method==null || method.page>line.page || line.page-method.page>3)continue;
            var proof=line.located(paper,"EXPERIMENT");
            var parts=new ArrayList<Map<String,Object>>();
            parts.add(method.located(paper,"METHOD"));
            parts.add(caption.located(paper,"METHOD"));
            for(var cell:header.cells)parts.add(cell.located(paper,"METHOD"));
            for(var cell:physical.cells)if(cell!=line)parts.add(cell.located(paper,"EXPERIMENT"));
            proof.put("evidenceParts",parts);
            proof.put("conditions",c);
            proof.put("observation",get(c,"object")+"的"+get(c,"method")+"实验已有报告。");
            results.add(mark(proof,"FOR","DIRECT_SUPPORT","EXPERIMENT"));
            return;
        }
    }

    private static Map<String,Object> tableFinding(Map<?,?> c,Map<String,Object> paper,List<Span> lines){
        Span first=lines.getFirst();
        String title=first.quote(), number=get(c,"tableNumber");
        var unresolved=mark(first.located(paper,"LIMITATION"),"CONTEXT","TABLE_REVIEW_REQUIRED","LIMITATION");
        if(!TableObservation.tableMatches(title,number))return null;
        if(number.isEmpty() || !contains(title,get(c,"dataset")) || !objectMatches(title,get(c,"object"))
                || mixedModalities(title) || lines.stream().anyMatch(s->s.unverified || !exclusion(s).isEmpty()))
            return unresolved;
        // Controls outside the configuration columns must be explicit in this caption.
        for(String key:List.of("split","environment","workload")){
            String expected=get(c,key);
            if(!expected.isBlank() && !contains(title,expected))return unresolved;
        }
        if(conflicting(SPLIT,title,"") || conflicting(DEVICE,title,"") || conflicting(LOAD,title,"")
                || conflicting(SET,title,"") || BAD_COMPARISON.matcher(title).find())return unresolved;
        // Multi-level, merged and inferred headers require an explicit human check.
        var measured=TableObservation.align(lines.stream().map(Span::quote).toList(),c);
        if(measured.isEmpty())return unresolved;
        var cell=measured.get();
        Span row=lines.get(cell.line());
        String method=get(c,"method");
        if(!method.isEmpty() && !methodMatches(row.quote()+" "+title,method))return unresolved;
        var result=row.located(paper,"RESULT");
        result.put("evidenceParts",List.of(first.located(paper,"METHOD"),lines.get(1).located(paper,"METHOD")));
        var actual=new LinkedHashMap<String,Object>();
        for(String key:List.of("object","dataset","split","environment","workload","configuration","method","metric","tableNumber"))
            if(!get(c,key).isEmpty())actual.put(key,get(c,key));
        result.put("conditions",actual);
        return measuredValue(c,get(c,"metric"),cell.unit(),new NumberAt(cell.value(),cell.unit(),0),actual,result);
    }

    private static Map<String,Object> inspect(String type,Map<?,?> c,Map<String,Object> paper,Span line,
                                               Span context,String excluded) {
        String row=line.quote(), text=context==null ? row : context.quote()+" "+row;
        String object=get(c,"object"), method=get(c,"method"), baseline=get(c,"baseline");
        if(!objectMatches(text,object) || (!method.isBlank() && !methodMatches(text,method)))return null;
        if(context!=null && !hasMetricAndNumber(row))return null;
        var result=line.located(paper,"EXPERIMENT");
        if(context!=null)result.put("evidenceParts",List.of(context.located(paper,"METHOD")));
        if(mixedModalities(text))
            return mark(result,"CONTEXT","AMBIGUOUS_MODALITY","LIMITATION");
        if(!excluded.isEmpty())return mark(result,"CONTEXT",excluded,"LIMITATION");

        var actual=new LinkedHashMap<String,Object>();
        actual.put("object",object);
        if(!get(c,"tableNumber").isEmpty())actual.put("tableNumber",get(c,"tableNumber"));
        if(!method.isEmpty())actual.put("method",method);
        result.put("conditions",actual);
        boolean differs=false;
        for(String field:List.of("dataset","split","configuration","environment","workload")) {
            String expected=get(c,field);
            String seen=switch(field){
                case "dataset" -> first(SET,text);
                case "split" -> first(SPLIT,text);
                case "configuration" -> first(LAYERS,text);
                default -> "";
            };
            if(!expected.isEmpty()){
                if(field.equals("configuration") && LAYERS.matcher(expected).matches() && conflicting(LAYERS,text,expected))
                    differs=true;
                else if(field.equals("split") && conflicting(SPLIT,text,expected))
                    differs=true;
                else if(contains(text,expected))seen=expected;
                else if(seen.isEmpty() || field.equals("configuration") && !LAYERS.matcher(expected).matches())
                    return mark(result,"CONTEXT","CONDITION_NOT_FOUND","LIMITATION");
                else differs=true;
            }
            if(!seen.isEmpty())actual.put(field,seen);
        }
        String metric=get(c,"metric"),unit=get(c,"unit");
        if(!metric.isEmpty() && !contains(text,metric))return mark(result,"CONTEXT","METRIC_NOT_FOUND","LIMITATION");
        if(!metric.isEmpty())actual.put("metric",metric);
        if(type.equals("EXISTS")) {
            if(differs)return mark(result,"CONTEXT","CONDITION_MISMATCH","LIMITATION");
            String work=get(c,"workType");
            if(!Set.of("实验","实验报告","experiment","experiments","empirical","实证","实证实验").contains(work.toLowerCase(Locale.ROOT)))
                return mark(result,"CONTEXT","WORK_TYPE_NOT_VERIFIED","LIMITATION");
            if(!REPORTED.matcher(text).find() || !hasResult(text,text.length()-row.length(),c))
                return mark(result,"CONTEXT","NO_DIRECT","LIMITATION");
            actual.put("workType",work);
            result.put("observation",object+"的"+method+"实验已有报告。");
            return mark(result,"FOR","DIRECT_SUPPORT","EXPERIMENT");
        }
        if(type.equals("VALUE")) {
            if(AMBIGUOUS_VALUE.matcher(row).find() || conflicting(METRICS,row,""))
                return mark(result,"CONTEXT","AMBIGUOUS_MEASUREMENT","LIMITATION");
            if(differs)return mark(result,"CONTEXT","CONDITION_MISMATCH","LIMITATION");
            return value(c,row,metric,unit,actual,result);
        }
        if(type.equals("EFFICIENCY")) {
            if(conflicting(DEVICE,text,"") || conflicting(LOAD,text,""))
                return mark(result,"INCOMPARABLE","CONDITION_MISMATCH","LIMITATION");
            String resource=get(c,"efficiencyType");
            String pattern=switch(resource) {
                case "MEMORY" -> "显存|内存|memory|VRAM";
                case "TIME" -> "耗时|时延|延迟|时间|latency|runtime|time";
                case "THROUGHPUT" -> "吞吐|throughput|samples/s|tokens/s";
                default -> "";
            };
            if(pattern.isEmpty() || !rx(pattern).matcher(row).find())
                return mark(result,"CONTEXT","NO_RESOURCE_MEASUREMENT","LIMITATION");
            actual.put("efficiencyType",resource);
            metric=first(rx(pattern),row);
            actual.put("metric",metric);
        } else if(!type.equals("EFFECT"))return null;
        if(method.isEmpty() || baseline.isEmpty() || method.equalsIgnoreCase(baseline) || !contains(row,baseline))
            return mark(result,"CONTEXT","NO_BASELINE","LIMITATION");
        if(type.equals("EFFICIENCY")){
            // Require a common setup before both methods, or explicit identical controls for each.
            var left=term(method).matcher(row);
            var right=term(baseline).matcher(row);
            if(!left.find() || !right.find())return mark(result,"CONTEXT","NO_DIRECT","LIMITATION");
            int start=Math.min(left.start(),right.start());
            String setting=(context==null?"":context.quote()+" ")+row.substring(0,start);
            for(String key:List.of("environment","workload")){
                String expected=get(c,key);
                if(expected.isEmpty() || (!contains(setting,expected) && term(expected).matcher(row).results().count()!=2))
                    return mark(result,"CONTEXT","CONDITION_NOT_FOUND","LIMITATION");
            }
        }
        if(AMBIGUOUS_VALUE.matcher(row).find() || conflicting(METRICS,row,""))
            return mark(result,"CONTEXT","AMBIGUOUS_MEASUREMENT","LIMITATION");
        if(conflicting(LAYERS,text,"") || conflicting(SPLIT,text,""))differs=true;
        actual.put("baseline",baseline);
        NumberAt subject=assigned(row,method,metric), reference=assigned(row,baseline,metric);
        if(subject==null || reference==null || subject.position==reference.position)
            return mark(result,"CONTEXT",reference==null?"NO_BASELINE":"NO_DIRECT","LIMITATION");
        if(type.equals("EFFICIENCY") && (subject.unit.isEmpty() || reference.unit.isEmpty()))
            return mark(result,"CONTEXT","UNIT_MISMATCH","LIMITATION");
        if(!compatible(subject,unit) || !compatible(reference,unit) || !subject.unit.equals(reference.unit))
            return mark(result,"INCOMPARABLE","UNIT_MISMATCH","LIMITATION");
        if(!subject.unit.isEmpty())actual.put("unit",subject.unit);
        if(differs || BAD_COMPARISON.matcher(text).find())return mark(result,"INCOMPARABLE","CONDITION_MISMATCH","RESULT");
        String direction=get(c,"direction");
        if(!Set.of("LOWER","HIGHER","EQUAL").contains(direction))
            return mark(result,"CONTEXT","MISSING_DIRECTION","LIMITATION");
        BigDecimal delta=subject.value.subtract(reference.value);
        result.put("delta",delta.toPlainString());
        String observed=delta.signum()<0?"LOWER":delta.signum()>0?"HIGHER":"EQUAL";
        actual.put("direction",observed);
        result.put("observation",setting(actual)+"的 "+metric+" 观测值为 "+method+" "+subject.display()+
                "，"+baseline+" "+reference.display()+"。");
        return direction.equals(observed) ? mark(result,"FOR","DIRECT_SUPPORT","RESULT")
                : mark(result,"AGAINST","DIRECT_COUNTER","COUNTER");
    }

    private static String setting(Map<String,Object> actual) {
        var parts=new ArrayList<String>();
        for(String key:List.of("object","dataset","split","configuration","environment","workload"))
            if(actual.containsKey(key))parts.add(get(actual,key));
        return String.join(" / ",parts);
    }

    private static final Pattern END_RESULT=rx("[。；！？;!?]|\\.(?=\\s|$)");
    private static final Pattern CLAUSE=rx("[,，。；！？;!?]|\\.(?=\\s|$)|而(?=采用|使用|启用|改用)");
    // An ablated component must not inherit the score of the model tested without it.
    private static final Pattern ABLATED=rx("(?:被|已)?(?:禁用|移除|去掉|关闭|剔除|排除)"
            +"|\\b(?:(?:was|were|is)\\s+)?(?:disabl|remov|exclud)(?:e[ds]?|ing)\\b");
    private static final Pattern MENTION_ONLY=rx("讨论|提及|设想|提到|\\b(?:mention|discuss|consider)(?:ed|s)?\\b");
    private static final Pattern MODEL_ALIAS=rx("^\\s*的\\s*[a-z][a-z0-9_-]*\\s+(?=为|达到|取得|[:=：])");
    // Only transparent setup words can connect a method to an unnamed result.
    // An unrecognized intervening subject requires review, even if a value exists.
    private static final Pattern SETUP_WORD=rx("(?:[\\s,，。.:：]|的|方法|模型|独立|完成|开展|进行|使用|网络|图像|音频|视频|声音|"
            +"建模|分类|分割|实验|实测|测得|测量|评测|测试集?|验证集?|结果|平均|绝对|含|每段|时长|"
            +"\\d+\\s*(?:段|幅|张|个|样本|秒|毫秒|像素)|宽|方形块|"
            +"\\b(?:for|on|in|the|a|an|with|image|audio|video|model(?:ing|ling)?|experiments?|test|set|"
            +"evaluation|measured|achieved|obtained|results?|average)\\b)++");
    private static final Pattern LOCAL_MODEL=rx("\\blocal[-_]\\w+\\b");

    private static boolean affirmed(String text,int start,int end) {
        int left=Math.max(0,start-80);
        var breaks=CLAUSE.matcher(text).region(left,start);
        while(breaks.find())left=breaks.end();
        String before=text.substring(left,start);
        if(NEGATED_USE.matcher(before).find() || ABLATED.matcher(before).find() || ABSENT_METHOD.matcher(before).find()
                || MENTION_ONLY.matcher(before).find())return false;
        String after=text.substring(end,Math.min(text.length(),end+50)).stripLeading();
        return !NEGATED_USE.matcher(after).lookingAt() && !ABLATED.matcher(after).lookingAt();
    }

    private static boolean describesMeasurement(String bridge,Map<?,?> c,Pattern method) {
        if(bridge.isBlank())return true;
        for(String field:List.of("object","dataset","split","configuration")) {
            String value=get(c,field);
            if(!value.isBlank())bridge=term(value).matcher(bridge).replaceAll(" ");
        }
        if(method==LOCAL_ATTENTION)bridge=LOCAL_MODEL.matcher(bridge).replaceAll(" ");
        return SETUP_WORD.matcher(bridge).matches();
    }

    private static boolean hasResult(String text,int rowStart,Map<?,?> c) {
        if(get(c,"method").isBlank())return false;
        Pattern method=methodTerm(get(c,"method"));
        Matcher metric=METRICS.matcher(text).region(rowStart,text.length());
        while(metric.find()) {
            int from=metric.end(), limit=Math.min(from+180,text.length());
            var stop=END_RESULT.matcher(text).region(from,limit);
            if(stop.find())limit=stop.start();
            var next=METRICS.matcher(text).region(from,limit);
            if(next.find())limit=next.start();
            var values=MEASURE.matcher(text).region(from,limit).useTransparentBounds(true);
            if(!values.find())continue;
            // A leading method may own a bare metric but not another model's score.
            if(PREDICATE.matcher(text.substring(from,values.start())).matches()) {
                var names=method.matcher(text).region(Math.max(0,metric.start()-180),metric.start()).useTransparentBounds(true);
                while(names.find())if(affirmed(text,names.start(),names.end())
                        && describesMeasurement(text.substring(names.end(),metric.start()),c,method))return true;
            }
            // In a comparison, each number must belong to its own subject. The
            // first number after a shared metric is often the baseline's value.
            int left=from;
            do {
                var names=method.matcher(text).region(left,values.start()).useTransparentBounds(true);
                while(names.find()) {
                    if(!affirmed(text,names.start(),names.end()))continue;
                    String predicate=MODEL_ALIAS.matcher(text.substring(names.end(),values.start())).replaceFirst("");
                    if(PREDICATE.matcher(predicate).matches())return true;
                }
                left=values.end();
            } while(values.find());
        }
        return false;
    }

    /** Bind a number to its local subject, never to a different method in the same paragraph. */
    private static NumberAt assigned(String text,String subject,String metric) {
        if(subject.isEmpty())return null;
        Matcher names=term(subject).matcher(text);
        NumberAt result=null;
        while(names.find()) {
            int start=names.end();
            Matcher number=MEASURE.matcher(text).region(start,Math.min(start+90,text.length()));
            if(!number.find())continue;
            String relation=text.substring(start,number.start());
            if(!metric.isEmpty())relation=term(metric).matcher(relation).replaceAll("");
            if(!PREDICATE.matcher(relation).matches())continue;
            if(result!=null)return null;
            result=measurement(number);
        }
        return result;
    }

    private static NumberAt measurement(Matcher m) {
        return new NumberAt(new BigDecimal(m.group(1).replace('−','-')),Objects.toString(m.group(2),""),m.start());
    }

    private static boolean compatible(NumberAt number,String expected) {
        if(expected.isEmpty())return true;
        if(Set.of("无量纲","unitless","1").contains(expected))return number.unit.isEmpty();
        return number.unit.replace('％','%').equals(expected.replace('％','%'));
    }

    private static Map<String,Object> value(Map<?,?> c,String row,String metric,String unit,
                                            Map<String,Object> actual,Map<String,Object> result) {
        String configuration=get(c,"configuration");
        var match=term(configuration).matcher(row);
        if(configuration.isBlank() || !match.find())
            return mark(result,"CONTEXT","ROW_NOT_ALIGNED","LIMITATION");
        int configEnd=match.end();
        if(match.find())return mark(result,"CONTEXT","ROW_NOT_ALIGNED","LIMITATION");
        var observed=assigned(row,metric,"");
        if(observed==null || configEnd>observed.position)
            return mark(result,"CONTEXT","ROW_NOT_ALIGNED","LIMITATION");
        String prefix=row.substring(configEnd,observed.position);
        if(prefix.matches(".*[。;；].*") || NUMBER.matcher(prefix).find())
            return mark(result,"CONTEXT","ROW_NOT_ALIGNED","LIMITATION");
        return measuredValue(c,metric,unit,observed,actual,result);
    }

    private static Map<String,Object> measuredValue(Map<?,?> c,String metric,String unit,NumberAt observed,
            Map<String,Object> actual,Map<String,Object> result){
        if(!compatible(observed,unit))return mark(result,"CONTEXT","UNIT_MISMATCH","LIMITATION");
        String target=get(c,"target");
        if(!(c.get("precision") instanceof Number p) || p.intValue()<0 || p.intValue()>32
                || !target.matches("[-+−]?\\d+(?:\\.\\d+)?"))return mark(result,"CONTEXT","INVALID_TARGET","LIMITATION");
        int precision=p.intValue();
        if(observed.value.scale()<precision)return mark(result,"CONTEXT","PRECISION_UNKNOWN","LIMITATION");
        BigDecimal expected=new BigDecimal(target.replace('−','-'));
        boolean matches=observed.value.setScale(precision,RoundingMode.HALF_UP).compareTo(expected)==0;
        actual.put("target",observed.value.toPlainString());
        actual.put("precision",observed.value.scale());
        if(!unit.isEmpty())actual.put("unit",unit);
        result.put("observation",setting(actual)+" 的 "+metric+" 报告值为 "+observed.display()+"。");
        return matches ? mark(result,"FOR","DIRECT_SUPPORT","RESULT")
                : mark(result,"AGAINST","DIRECT_COUNTER","COUNTER");
    }

    private static Map<String,Object> mark(Map<String,Object> row,String signal,String reason,String role) {
        row.put("signal",signal);row.put("reason",reason);row.put("role",role);
        return row;
    }

    private static List<Map<String,Object>> relation(Map<?,?> c,Map<String,Object> paper) {
        if(!(c.get("versionIds") instanceof List<?> ids) || ids.size()!=2 || !ids.getFirst().equals(paper.get("id")))
            return List.of();
        String title=get(paper,"relationTargetTitle"), doi=get(paper,"relationTargetDoi");
        String goal=get(c,"relationType");
        var rows=new ArrayList<Map<String,Object>>();
        var markers=new LinkedHashMap<String,Map<String,Object>>();
        var spans=lines(paper,true);
        for(Span line:spans) {
            if(line==null || !line.reference || !matchesReference(line.quote(),title,doi))continue;
            String raw=line.quote();
            Matcher index=Pattern.compile("^\\s*\\[(\\d+)\\]").matcher(raw);
            var ref=line.located(paper,"REFERENCE");
            if(index.find())markers.put(index.group(),ref);
            ref.put("conditions",c);
            if(goal.equals("CITES"))rows.add(mark(ref,"FOR","DIRECT_SUPPORT","REFERENCE"));
            else rows.add(mark(ref,"CONTEXT","REFERENCE_ONLY","REFERENCE"));
        }
        if(goal.equals("CITES"))return rows;
        for(Span line:spans) {
            if(line==null || line.background || line.reference || SECONDARY.matcher(line.quote()).find())continue;
            for(var marker:markers.entrySet()){
                String raw=line.quote();
                if(!raw.contains(marker.getKey()) || raw.startsWith(marker.getKey()) || !contains(raw,get(c,"object"))
                        || EXCLUDE.matcher(raw.replace("文献","")).find())continue;
                String verb=goal.equals("ADOPTS") ? "本文采用|我们采用|本研究采用|we (?:adopt|use)" :
                        goal.equals("RESPONDS") ? "(?:本文|我们|本研究)(?:直接)?回应了?|we (?:directly )?(?:address|respond to)" : "";
                if(verb.isEmpty() || !rx("(?:"+verb+")[^。；，,;.!?]{0,60}"+Pattern.quote(marker.getKey())).matcher(raw).find())continue;
                var support=line.located(paper,"METHOD");
                support.put("conditions",c);
                support.put("evidenceParts",List.of(marker.getValue()));
                rows.add(mark(support,"FOR","DIRECT_SUPPORT","METHOD"));
            }
        }
        return rows;
    }

    private static boolean matchesReference(String raw,String title,String doi) {
        if(!doi.isEmpty() && rx("10\\.\\d{4,9}/").matcher(raw).find())return contains(raw,doi);
        String printed = com.cupk.research.documents.ScholarlyStructureParser.printedTitle(title);
        return !printed.isBlank() && contains(raw,printed);
    }
}
