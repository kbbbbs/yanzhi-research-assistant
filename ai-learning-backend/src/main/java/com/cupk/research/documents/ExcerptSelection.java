package com.cupk.research.documents;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.regex.Pattern;

/** In narrowly extractive comparisons the model chooses IDs, never rewrites a quotation. */
final class ExcerptSelection {
    static final String INSTRUCTION = "你是文献原句核查员。只选能直接回答问题的原句，各版分别选择。输出一个 JSON 对象，仅有 claims 数组。数组元素为整数，填原文方括号中的编号。不同版本即使原文相同也要保留各自的编号。没有依据就返回空数组。不要输出文字或代码围栏。";
    private static final Pattern KEY = Pattern.compile("(?<!\\w)[a-zA-Z]\\w*_[a-zA-Z0-9]+(?!\\w)");
    private static final Pattern PHRASE = Pattern.compile("[A-Za-z][A-Za-z-]*(?: +[A-Za-z][A-Za-z-]*)+");
    private static final Pattern REFERENCE = Pattern.compile("(?m)^\\[\\d+]\\h+([^\\[\\]]{1,600})");
    private static final Pattern CLAUSE = Pattern.compile("(?m)(?:^|[.!?]\\s+)(We\\s+(?:calculate|compute|compare|multiply|measure|obtain|divide|estimate|derive|evaluate|use|apply|normalize|sum|average)\\s+[^.,;:!?]{5,220})(?=[.,;])");
    private static final Pattern TRAINING = Pattern.compile("(?im)(?:^|[.!?]\\s+)"
            + "(We\\s+trained\\s+[^.!?;]{1,125}?\\s+(?:with|on|using)\\s+\\d+\\s+(?:[a-z]+\\s+)?[a-z]+\\d+[a-z0-9-]*\\s+GPUs?\\.)");
    private static final Pattern WORD = Pattern.compile("[A-Za-z][A-Za-z-]+");

    private enum Kind {
        INDEX("索引列出的条目为"), COUNT("数量原句为"),
        VALUE("原文给出的取值为"), REFERENCE("书目收录了"), METHOD("原文的方法片段为"), HARDWARE("训练设备原文为");
        final String lead;
        Kind(String lead){this.lead=lead;}
    }
    private record Candidate(int id,String paper,String version,String quote) {
        String plain(){return quote.replaceAll("\\s+"," ");}
    }
    private final Map<Integer,Candidate> byId = new LinkedHashMap<>();
    private final Kind kind;
    private ExcerptSelection(Kind kind){this.kind=kind;}

    // Ambiguous hits, incomplete coverage or absent physical coordinates use normal QA.
    static ExcerptSelection prepare(String question,List<String> papers,List<Map<String,Object>> sources) {
        ScientificLookup direct=papers.size()==1 ? ScientificLookup.parse(question) : null;
        if(papers.size()<2 && direct==null)return null;
        var key=KEY.matcher(question);
        var phrases=PHRASE.matcher(question).results().map(r->r.group()).toList();
        Kind kind;
        Pattern needle;
        List<String> names=List.of();
        if(direct!=null){
            kind=direct.index()?Kind.INDEX:Kind.COUNT;
            needle=direct.evidence();
        }else if(key.find() && question.matches("(?s).*(取值|数值|参数值).*")){
            String identifier=key.group();
            if(key.find())return null;
            kind=Kind.VALUE;
            needle=Pattern.compile("(?m)^"+Pattern.quote(identifier)+"\\h*[=:]\\h*[-+]?\\d+(?:\\.\\d+)?(?:[eE][-+]?\\d+)?%?\\.?$");
        }else if(!phrases.isEmpty() && question.matches("(?is).*(书目|参考文献|references).*")){
            var titles=phrases.stream().filter(p->p.split(" +").length>=5).toList();
            if(titles.size()!=1)return null;
            kind=Kind.REFERENCE;
            names=WORD.matcher(question.replace(titles.getFirst(),"")).results().map(r->r.group())
                    .filter(w->!w.matches("(?i)references?|and|by")).toList();
            needle=Pattern.compile("(?i)\\.\\s+"+literalWords(titles.getFirst())+"\\.");
        }else if(!phrases.isEmpty() && question.matches("(?s).*(方法|计算).*") && question.matches("(?s).*(方法句|原句|原文片段).*")){
            kind=Kind.METHOD;
            needle=Pattern.compile("(?i)(?<![\\w-])"+literalWords(phrases.getLast())+"(?![\\w-])");
        }else if(question.matches("(?is)(?=.*训练)(?=.*GPU)(?=.*数量)(?=.*型号).*")
                && !question.matches("(?s).*(耗时|时长|时间|性能|成本|价格|显存|功耗|费用|速度).*")){
            kind=Kind.HARDWARE;
            needle=TRAINING;
        }else return null;
        var plan=new ExcerptSelection(kind);
        var covered=new HashSet<String>();
        for(int i=0;i<sources.size();i++){
            var row=sources.get(i);
            String paper=Objects.toString(row.get("paperId"),"");
            if(!papers.contains(paper))continue;
            String text=Objects.toString(row.get("text"),"");
            var chunks=switch(kind){
                case INDEX, COUNT, VALUE -> needle.matcher(text);
                case REFERENCE -> REFERENCE.matcher(text);
                case METHOD -> CLAUSE.matcher(text);
                case HARDWARE -> TRAINING.matcher(text);
            };
            while(chunks.find()){
                String quote=chunks.group();
                if(kind==Kind.HARDWARE || kind==Kind.INDEX || kind==Kind.COUNT)quote=chunks.group(1);
                else if(kind!=Kind.VALUE){
                    quote=chunks.group(1);
                    var match=needle.matcher(quote);
                    if(!match.find())continue;
                    if(kind==Kind.REFERENCE){
                        String authors=quote.substring(0,match.start());
                        if(names.stream().anyMatch(name->!Pattern.compile("(?i)\\b"+Pattern.quote(name)+"\\b")
                                .matcher(authors).find()))return null;
                        quote=quote.substring(0,match.end());
                    }
                }
                if(!covered.add(paper) || !Objects.equals(row.get("label"),i+1))return null;
                var location=new HashMap<String,Object>();
                location.put("quote",quote);
                QuestionSources.locate(location,row);
                if(!location.containsKey("anchor") && !location.containsKey("readingAnchors"))return null;
                plan.byId.put(i+1,new Candidate(i+1,paper,Objects.toString(row.get("sourceVersion"),""),quote));
            }
        }
        return covered.containsAll(papers)?plan:null;
    }

    private static String literalWords(String phrase){
        return String.join("\\s+",Arrays.stream(phrase.split(" +")).map(Pattern::quote).toList());
    }

    String prompt(String question, Set<String> targets){
        var prompt=new StringBuilder("问题：").append(question).append("\n原句候选：\n");
        for(var c:byId.values())if(targets.contains(c.paper()))
            prompt.append("[").append(c.id()).append("] ").append(c.version()).append(" ").append(c.plain()).append("\n");
        return prompt.toString();
    }

    String comparisonNote(){
        if(kind!=Kind.METHOD)return "";
        return byId.values().stream().map(Candidate::plain).distinct().count()==1
                ? "各版所引片段文字一致。仅凭这些片段，无法判定完整方法是否相同。"
                : "各版所引片段文字有差异。仅凭措辞差异，无法判断完整方法是否改变。";
    }

    ScientificClaimValidator.Result validate(String response,ObjectMapper json,ScientificClaimValidator validator,
                                             List<Map<String,Object>> sources,Set<String> targets,int attempt){
        String raw=Objects.toString(response,"").strip();
        if(raw.startsWith("```") && raw.endsWith("```") && raw.length()>=6)
            raw=raw.substring(3,raw.length()-3).strip().replaceFirst("^json\\s+","");
        JsonNode ids;
        try{
            ids=json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(raw);
        }catch(java.io.IOException invalid){return invalid(attempt);}
        if(ids!=null && ids.isObject() && ids.size()==1)ids=ids.get("claims");
        if(ids==null || !ids.isArray())return invalid(attempt);
        var claims=json.createObjectNode();
        var list=claims.putArray("claims");
        var seen=new HashSet<Integer>();
        for(var id:ids){
            if(!id.isIntegralNumber() || !id.canConvertToInt() || !seen.add(id.intValue()))return invalid(attempt);
            var c=byId.get(id.intValue());
            if(c==null || !targets.contains(c.paper()))return invalid(attempt);
            list.addObject().put("citation",c.id()).put("paperId",c.paper()).put("quote",c.quote())
                    .put("text",kind.lead+"「"+c.plain()+"」");
        }
        var result=validator.validate(claims.toString(),sources,targets,attempt);
        for(var check:result.checks())if(check.containsKey("citation"))check.put("projection",kind==Kind.INDEX?"INDEX_ENTRY":"SOURCE_EXCERPT");
        return result;
    }

    private static ScientificClaimValidator.Result invalid(int attempt){
        return new ScientificClaimValidator.Result(List.of(),List.of(ScientificClaimValidator.reason(
                attempt,"INVALID_SCHEMA","原句选择须为本轮候选中不重复的整数编号")),List.of());
    }
}
