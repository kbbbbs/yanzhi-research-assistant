package com.cupk.research.core;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.*;

/** Local, extractive E06 suggestions. A suggested group is never itself a verification result. */
final class IdeaExtractor {
    private static final Pattern SENTENCE=Pattern.compile("[。！？!?]+|(?<!\\d)\\.(?=\\s|$)|(?<=\\d)\\.(?!\\d)(?=\\s|$)|\\R+|\\z");
    private static final Pattern STAGE=Pattern.compile(
        "结论|讨论|局限|展望|未来|后续|conclusions?|discussion|limitations?|future work",Pattern.CASE_INSENSITIVE);
    private static final Pattern PROPOSAL=Pattern.compile(
        "(?:未来|后续|今后)(?:(?:工作|研究)(?:中|方向)?[，,\\s]*)?(?:将|拟|可|应|需|计划|打算|包括|考虑|尝试|探索)|"+
        "(?:我们|本文|本研究)(?:计划|拟|将进一步|建议|打算)|计划(?:检验|探索|验证|研究)|"+
        "\\b(?:we (?:plan|intend|aim|hope|propose) to|we will|future (?:work|studies|research) (?:may|might|could|should|can|will|would|includes?)|"+
        "we leave .{1,180} for future work)\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern OPEN=Pattern.compile(
        "有待|尚待|亟待|仍待|仍需(?:验证|研究|探索|检验)|尚不清楚|尚未明确|未解(?:决)?(?:的)?问题|"+
        "\\b(?:remains? (?:an? )?(?:open|unresolved|unclear|unknown|to be (?:seen|tested|verified))|"+
        "(?:is|are) (?:still )?(?:an? )?(?:open question|unknown|unresolved))\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern LIMITATION=Pattern.compile(
        "局限(?:性|是|在|为)|不足之处|仍有不足|尚未(?:探索|验证|考虑)|\\b(?:limitation of|limited to|we did not)\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTED=Pattern.compile(
        "其他(?:作者|研究者|学者)|他人|前人|已有研究|先前研究|(?:文献|引自)\\s*\\[\\d|等(?:人)?(?:提出|指出|认为|计划|建议)|"+
        "\\bet al\\.|\\b(?:other authors|previous work|prior studies|according to|they (?:suggest|plan|propose))\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern FINISHED=Pattern.compile(
        "已(?:经)?(?:完成|实现|证实|验证|进行了|测试了)|实验(?:结果)?(?:表明|显示|证明)|"+
        "\\b(?:already (?:been )?(?:completed|tested|shown)|we (?:have )?(?:evaluated|completed|tested|demonstrated))\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern AMBIGUOUS=Pattern.compile("不|未能|否定|并非|无须|除非|\\b(?:not|never|without|except|unless)\\b|[<>≥≤]");
    private static final int MAX_RECORDS=1000;
    private static final int MAX_EXCLUDED=300;
    private final FrozenSources sources;
    private final Map<List<String>,List<Map<String,Object>>> buckets=new LinkedHashMap<>();
    private final List<Map<String,Object>> excluded=new ArrayList<>();
    private final List<String> fallback=new ArrayList<>();
    private int count,omitted;

    IdeaExtractor(FrozenSources sources) { this.sources=sources; }

    private static String text(Map<String,Object> object,String field) {
        return Objects.toString(object.get(field),"");
    }
    private static String normalize(String input) {
        // Width folding only. Preserve superscripts, minus signs, units and decimal separators.
        StringBuilder out=new StringBuilder();
        input.codePoints().forEach(c -> out.appendCodePoint(c>=0xff01&&c<=0xff5e?c-0xfee0:c));
        return Normalizer.normalize(out.toString(),Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
            .replaceAll("(?U)\\s+"," ").strip();
    }

    void add(Map<String,Object> paper) {
        var blocks=rows(paper,"blocks");
        var date=ResearchChronology.date(paper);
        var preferred=new ArrayList<Integer>();
        var rest=new ArrayList<Integer>();
        boolean priority=false,hasHeadings=false;
        int end=blocks.size();
        for(int i=0;i<blocks.size();i++) {
            var block=blocks.get(i);
            String type=text(block,"type").toLowerCase(Locale.ROOT);
            String raw=text(block,"text").strip();
            if(raw.matches("(?iu)^(?:参考文献|references|bibliography)\\s*[:：]?$")) { end=i; break; }
            if(Set.of("reference","bibliography","header","footer","equation","table","figure").contains(type))continue;
            if(Set.of("heading","section","section_heading").contains(type)) {
                hasHeadings=true;
                priority=STAGE.matcher(raw).find();
                continue;
            }
            if(!raw.isEmpty()) (priority?preferred:rest).add(i);
        }
        if(!hasHeadings)fallback.add(required(paper,"id"));
        var candidates=new ArrayList<Map<String,Object>>();
        // Search the likely sections first, then the remaining text. Return the original block order.
        preferred.addAll(rest);
        int limit=end;
        for(int index:preferred)scan(paper,date,blocks,index,limit,candidates);
        candidates.sort(Comparator.comparingInt(m->(int)m.get("blockOrder")));
        for(var item:candidates) {
            if(item.containsKey("reason")) {
                if(excluded.size()<MAX_EXCLUDED)excluded.add(item);else omitted++;
                continue;
            }
            var key=profile(item);
            buckets.computeIfAbsent(key,k->new ArrayList<>()).add(item);
        }
    }

    private void scan(Map<String,Object> paper,Map<String,Object> date,List<Map<String,Object>> blocks,int index,int limit,
                      List<Map<String,Object>> output) {
        var block=blocks.get(index);
        String raw=text(block,"text");
        var matcher=SENTENCE.matcher(raw);
        int from=0;
        while(matcher.find()) {
            int begin=from,end=from=matcher.end();
            while(begin<end && Character.isWhitespace(raw.charAt(begin)))begin++;
            while(end>begin && Character.isWhitespace(raw.charAt(end-1)))end--;
            if(begin==end)continue;
            String quote=raw.substring(begin,end);
            boolean future=PROPOSAL.matcher(quote).find(),open=OPEN.matcher(quote).find();
            String reason=null;
            if(!future && !open) {
                if(LIMITATION.matcher(quote).find())reason="一般局限，可作延伸问题";
                else if(FINISHED.matcher(quote).find())reason="已完成工作";
                else continue;
            } else if(ATTRIBUTED.matcher(quote).find())reason="转述他人观点，需核对原始来源";
            else if(FINISHED.matcher(quote).find())reason="同时记载已完成工作，请人工核对";
            if(quote.codePointCount(0,quote.length())>4000) {omitted++;continue;}
            if(reason!=null && excluded.size()+output.size()>=MAX_EXCLUDED) {omitted++;continue;}
            if(reason==null && ++count>MAX_RECORDS)throw invalid("设想候选超过 1000 条，请缩小文献范围分批发现");
            var origin=new LinkedHashMap<String,Object>();
            origin.put("versionId",paper.get("id"));
            origin.put("parseRev",paper.get("parseRevision"));
            origin.put("blockId",block.get("id"));
            origin.put("start",raw.codePointCount(0,begin));
            origin.put("end",raw.codePointCount(0,end));
            if(block.get("page") instanceof Number n && n.intValue()>0)origin.put("page",n.intValue());
            var resolved=sources.excerpt(paper,origin);
            var item=new LinkedHashMap<String,Object>();
            item.put("id",sources.digest(origin));
            item.put("origin",origin);
            item.put("quote",resolved.get("quote"));
            item.put("title",paper.getOrDefault("title","未命名文献"));
            item.put("workId",paper.getOrDefault("workId",paper.get("id")));
            item.put("blockOrder",index);
            item.put("date",date.getOrDefault("reportedDate","时间待核"));
            item.put("dateEvidence",date);
            item.put("context",context(blocks,index,limit,begin,end));
            if(reason!=null)item.put("reason",reason);
            else item.put("intent",open?"未解问题":"作者建议");
            output.add(item);
        }
    }

    private String context(List<Map<String,Object>> blocks,int index,int limit,int begin,int end) {
        var result=new StringJoiner("\n");
        for(int i=Math.max(0,index-1);i<=Math.min(limit-1,index+1);i++) {
            var block=blocks.get(i);
            if(text(block,"type").equalsIgnoreCase("reference"))continue;
            String line=text(block,"text");
            if(i==index) {
                int a=Math.max(0,begin-180),z=Math.min(line.length(),end+180);
                if(a>0 && Character.isLowSurrogate(line.charAt(a)))a--;
                if(z<line.length() && Character.isLowSurrogate(line.charAt(z)))z++;
                result.add(line.substring(a,z));
            } else if(line.length()<=360)result.add(line);
            else if(i<index)result.add("…"+line.substring(line.offsetByCodePoints(line.length(),-170)));
            else result.add(line.substring(0,line.offsetByCodePoints(0,170))+"…");
        }
        return result.toString();
    }

    private static boolean has(String value,String regex) { return Pattern.compile(regex).matcher(value).find(); }
    private static String choose(boolean a,String first,boolean b,String next) {
        return a==b?"":a?first:next;
    }

    /** Keys require exact residual constraints. Unknown fields cannot bridge two other groups. */
    private List<String> profile(Map<String,Object> item) {
        String raw=text(item,"quote"),s=normalize(raw);
        String domain=choose(has(s,"图像|图象|\\bimage[s]?\\b"),"图像",has(s,"音频|\\baudio\\b"),"音频");
        String method=has(s,"(?<!非)局部注意力|(?<!non[- ])\\blocal attention\\b")?"局部注意力":"";
        boolean memory=has(s,"显存|\\bgpu memory\\b"),accuracy=has(s,"精度|准确率|\\baccuracy\\b");
        String direction=choose(has(s,"降低|减少|减小|下降|\\b(?:reduce|lower|decrease)\\b"),"LOWER",
            has(s,"增加|提升|提高|上升|\\b(?:increase|raise|improve)\\b"),"HIGHER");
        String target=choose(memory,"显存",accuracy,"精度");
        boolean ambiguous=AMBIGUOUS.matcher(s).find();
        boolean exists=!memory && !accuracy && has(s,"用于|适用|可用|applicab|app[l]?y") && !ambiguous;
        String task=has(s,"推理|\\binference\\b")?"推理":has(s,"分类|classification")?"分类":has(s,"建模|modeling|modelling")?"建模":"";
        String object=domain.isEmpty()?"":domain+task;
        String type=memory&&!accuracy?"EFFICIENCY":accuracy&&!memory?"EFFECT":"EXISTS";
        String goal=target.isEmpty()?(exists?"适用性":"待核对"):(direction.isEmpty()||ambiguous?"待核对":direction.equals("LOWER")?"降低":"提高")+target;
        var conditions=new LinkedHashMap<String,Object>();
        if(!object.isEmpty())conditions.put("object",object);
        if(!method.isEmpty())conditions.put("method",method);
        if(type.equals("EXISTS"))conditions.put("workType","实验");
        if(type.equals("EFFICIENCY"))conditions.put("efficiencyType","MEMORY");
        if(type.equals("EFFECT"))conditions.put("metric","精度");
        if(!type.equals("EXISTS") && !ambiguous && !direction.isEmpty())conditions.put("direction",direction);
        String rest=s
            .replaceFirst("^(?:未来|后续|今后)?(?:将|拟|计划)?(?:检验|验证|考察|评估|探索)","")
            .replaceAll("局部注意力|图像|音频|能否|是否|显存使用|显存|精度|准确率|降低|减少|减小|增加|提高|提升","")
            .replace("推理中","推理").replaceAll("[。?！!]+$","").strip();
        item.put("object",object.isEmpty()?"待确认":object);
        item.put("method",method.isEmpty()?"待确认":method);
        item.put("goal",goal);
        item.put("constraints",rest.isBlank()?"未注明":rest);
        item.put("claimType",type);
        item.put("conditions",conditions);
        item.put("question",raw.replaceFirst("^(?:未来|后续|今后)?(?:将|拟|计划)?(?:检验|验证|考察|评估|探索)","")
            .replaceFirst("[。.!！?？]+$","")+"？");
        if(ambiguous || method.isEmpty() || domain.isEmpty() || target.isEmpty() || direction.isEmpty() || task.isEmpty())
            return List.of(text(item,"id"));
        return List.of(object,method,goal,rest);
    }

    static Map<String,Object> group(List<Map<String,Object>> members,String state) {
        var first=members.getFirst();
        var out=new LinkedHashMap<String,Object>();
        out.put("id",UUID.randomUUID().toString());
        out.put("state",state);
        out.put("category","OPEN");
        out.put("members",members);
        out.put("origins",members.stream().map(m->m.get("origin")).toList());
        out.put("sourceCount",members.size());
        out.put("versionCount",members.stream().map(item->map(item,"origin").get("versionId")).distinct().count());
        var evidence=ResearchChronology.earliest(members.stream().map(m->map(m,"dateEvidence")).toList());
        out.put("earliestDate",evidence.getOrDefault("reportedDate","时间待核"));
        out.put("dateEvidence",evidence);
        out.put("dateIncomplete",members.stream().anyMatch(m->map(m,"dateEvidence").isEmpty()));
        for(String key:List.of("question","claimType","conditions"))out.put(key,first.get(key));
        out.put("quantifier","EXISTS".equals(first.get("claimType"))?"ANY":"GROUP");
        out.put("gaps",gaps(out));
        return out;
    }

    static List<String> gaps(Map<String,Object> group) {
        var fields=map(group,"conditions");
        var gaps=new ArrayList<String>();
        if(!fields.containsKey("object"))gaps.add("请核对研究对象");
        if(!fields.containsKey("method"))gaps.add("请核对研究方法");
        switch(required(group,"claimType")) {
            case "EFFICIENCY" -> gaps.add("核对基线、运行环境及相同推理或训练负载");
            case "EFFECT" -> gaps.add("核对基线、数据划分及实验配置");
            default -> gaps.add("需在时间合格的研究中查找独立方法或实验记录");
        }
        if(Boolean.TRUE.equals(group.get("dateIncomplete")))gaps.add("请补充可验证的原文公开日期");
        return gaps;
    }

    Map<String,Object> result() {
        var result=new LinkedHashMap<String,Object>();
        result.put("groups",buckets.values().stream().map(items->group(items,"SUGGESTED")).toList());
        result.put("excluded",excluded);
        result.put("fallbackVersionIds",fallback);
        result.put("omittedCount",omitted);
        return result;
    }
}
