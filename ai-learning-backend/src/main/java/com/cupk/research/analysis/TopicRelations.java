package com.cupk.research.analysis;

import java.util.*;
import java.util.regex.Pattern;
import static com.cupk.research.analysis.CitationGraph.*;

/** Optional lexical reading cues. Only phrases actually present in both sources are shown. */
final class TopicRelations {
    private TopicRelations() {}
    private static final Pattern TOKEN=Pattern.compile("\\p{IsHan}{4,}|[A-Za-z]{5,}");
    private static final Pattern HEADER=Pattern.compile("^(?:题名|标题|作者|年份|发布日期|【|\\[\\d+]|(?:title|authors?|year)\\s*[:：]).*",Pattern.CASE_INSENSITIVE);
    private static final Set<String> STOP=Set.of("their","these","there","using","which","would","could","where","other","study",
            "based","between","about","because","paper","authors","results","approach","during","through","including","references","abstract","method","shown");
    // Split on common discourse boundaries instead of cutting overlapping n-grams
    // out of clauses. A label must remain readable in isolation on the graph.
    private static final Pattern BOUNDARY=Pattern.compile(
            "文献|参考资料|依照|根据|参见|参考|前人工作|已有研究|相关研究|相关工作|研究结果|"
            +"未来工作|未来|后续|我们|本文|本研究|有待|研究表明|是否|能否|如何|用于|基于|采用|使用|关注|围绕|验证|检验|探讨|考察|分析|比较|给出|提出|"
            +"降低|提高|提升|减少|增加|改进|实现|解决|以及|通过|进行|架构|方法|方案|实验|[中的与和将为]");
    private static final int MAX_TERMS=480;
    private static Set<String> terms(CitationWorks.Work work) {
        var terms=new LinkedHashSet<String>();
        for(var paper:work.versions()) {
            for(var block:maps(paper.get("blocks"))) {
                if(Set.of("reference","header","footer","heading").contains(text(block,"type")))continue;
                String line=text(block,"text").strip();
                if(line.isEmpty() || line.equals(text(paper,"title")) || HEADER.matcher(line).matches())continue;
                collect(terms,line);
                if(terms.size()>=MAX_TERMS)break;
            }
            if(terms.size()>=MAX_TERMS)break;
        }
        if(terms.isEmpty()) collect(terms,text(work.versions().getFirst(),"title"));
        return terms;
    }
    private static void collect(Set<String> terms,String line) {
        var matcher=TOKEN.matcher(line);
        while(terms.size()<MAX_TERMS && matcher.find()) {
            String token=matcher.group().toLowerCase(Locale.ROOT);
            if(Character.UnicodeScript.of(token.codePointAt(0))==Character.UnicodeScript.HAN) {
                for(String phrase:BOUNDARY.split(token)) {
                    int length=phrase.codePointCount(0,phrase.length());
                    if(length>=4 && length<=16)terms.add(phrase);
                    if(terms.size()>=MAX_TERMS)break;
                }
            } else if(!STOP.contains(token) && token.length()<=40)terms.add(token);
        }
    }
    static List<Map<String,Object>> relate(List<CitationWorks.Work> works,List<Set<Integer>> links) {
        var sets=works.stream().map(TopicRelations::terms).toList();
        var frequency=new HashMap<String,Integer>();
        for(var set:sets) for(String term:set) frequency.merge(term,1,Integer::sum);
        var result=new ArrayList<Map<String,Object>>();
        for(int i=0;i<works.size();i++)for(int j=i+1;j<works.size();j++) {
            if(links.get(i).contains(j) || links.get(j).contains(i)) continue;
            var shared=new ArrayList<String>();
            for(String term:sets.get(i)) if(frequency.get(term)<=Math.max(3,sets.size()/2) && sets.get(j).contains(term))
                shared.add(term);
            shared.sort(Comparator.<String>comparingInt(frequency::get)
                    .thenComparingInt(t->-t.length()).thenComparing(Comparator.naturalOrder()));
            var selected=new ArrayList<String>();
            for(String term:shared) {
                if(selected.stream().noneMatch(t->t.contains(term))) selected.add(term);
                if(selected.size()==3)break;
            }
            if(selected.isEmpty() || selected.size()==1 && selected.getFirst().matches("[a-z]+")) continue;
            result.add(Map.of("id","related-"+i+"-"+j,"source",works.get(i).id(),"target",works.get(j).id(),
                    "relation","RELATED","reason","共同词组 “"+String.join("”、“",selected)+"”","phrases",selected));
        }
        return result;
    }
}
