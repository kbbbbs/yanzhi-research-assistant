package com.cupk.research.documents;

import com.cupk.research.core.ResearchChronology;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

import static com.cupk.research.documents.ComparisonEvidence.*;

/** File-level evidence and comparison conditions. No model output is a source. */
public final class ResearchComparison {
    private ResearchComparison() {}
    private static final Map<String,String> LABELS=Map.of("task","任务","dataset","数据集","split","样本划分",
            "method","方法","metric","指标","limitations","局限");
    private static final Pattern UNIT=Pattern.compile("(?i)bits?/(?:dim|pixel|sample|token)|bpd|%|％|毫秒|秒|(?<![a-z])(?:ms|s|[KMGT]i?B)\\b");
    private static final Pattern PAIR=Pattern.compile("(?i)([a-z][a-z0-9_.-]{0,40})\\h*(?:为|:|：|=|scored|achieved)\\h*(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern NUMBER=Pattern.compile("(?<![a-zA-Z\\d.-])-?\\d+(?:\\.\\d+)?");
    private static final Pattern DIRECTION=Pattern.compile("(?i)(?:相较|相比|相对|较|比|versus|vs\\.?)\\h*(基线|对照|[a-z][\\w.-]*)\\h*"
            +"(提高|提升|增加|上升|下降|减少|降低|increased|decreased)");
    private static final Pattern NON_RESULT=Pattern.compile("不是|并非|目标|假设|预计|若|未报告|未公布|未说明|未给出|未披露|计划|未达到|不超过|不高于|至少|至多|大约|区间|范围|或|[<>≈~～±]|[0-9]\\h*[-–—至]\\h*[0-9]|\\b(?:not|planned|target|hypothetical|expected)\\b",Pattern.CASE_INSENSITIVE);
    private record Metric(String key,List<String> baseline,int direction,boolean usable,boolean measured) {}
    private record Trial(Map<String,Object> paper,String work,Experiment data,Metric metric) {
        String id() {return paper.get("id").toString();}
        String value(String name) {return data.value(name);}
        String normalized(String name) {return normalize(value(name));}
        Map<String,Object> source(String key) {return data.fields.get(key).source();}
    }

    public static Map<String,Object> compare(List<Map<String,Object>> papers,String topic) {
        if(papers==null || papers.size()<2 || papers.size()>30)throw invalid("请选择 2 至 30 份文件进行比较");
        var ids=new HashSet<String>();
        for(var paper:papers) {
            if(paper==null || !(paper.get("id") instanceof String id) || id.isBlank() || !ids.add(id))
                throw invalid("比较范围含空文件或重复版本");
        }
        String request=Objects.requireNonNullElse(topic,"").strip();
        if(request.length()>4000)throw invalid("请输入 4000 字以内的比较主题");
        var groups=group(papers);
        var trials=new ArrayList<Trial>();
        for(var paper:papers) {
            var data=extract(paper,request);
            trials.add(new Trial(paper,groups.get(paper.get("id")),data,metric(data.value("metric"))));
        }
        int workCount=new HashSet<>(groups.values()).size();
        var differences=new LinkedHashSet<String>();
        for(String column:COLUMNS) {
            if(trials.stream().map(t->t.normalized(column)).distinct().count()>1)differences.add(column);
        }
        var reasons=new LinkedHashSet<String>();
        var conflicts=new ArrayList<Map<String,Object>>();
        for(int i=0;i<trials.size();i++)for(int j=i+1;j<trials.size();j++) {
            var a=trials.get(i);var b=trials.get(j);
            if(a.work.equals(b.work))continue;
            if(ResearchChronology.conflictingIdentity(a.paper,b.paper)) {
                reasons.add("文献标识冲突，请先核对版本归属");
                continue;
            }
            if(!compatible(a,b,reasons,differences))continue;
            if(a.metric.direction*b.metric.direction<0 && sameMethod(a,b)) {
                conflicts.add(Map.of("versionIds",List.of(a.id(),b.id()),"reason","相同条件和对照下，两份原文报告的指标变化方向相反",
                        "sources",List.of(a.source("metric"),b.source("metric"))));
            }
        }
        if(workCount==1)reasons.add("所选文件属于同一项研究，保留各版本原文，不作独立研究间排名");
        boolean rank=reasons.isEmpty() && conflicts.isEmpty();
        String status=workCount==1?"SAME_WORK":!conflicts.isEmpty()?"CONFLICT":rank?"COMPARABLE":"INCOMPARABLE";
        if(!conflicts.isEmpty())reasons.add("存在同条件反向结果，请分别核查两份原文，不能据此判优");
        if(!rank && workCount>1 && conflicts.isEmpty())reasons.add("保留逐格对照，不判定优劣");
        var result=new LinkedHashMap<String,Object>();
        result.put("type","comparison");result.put("topic",request);
        result.put("status",status);result.put("canRank",rank);
        result.put("fileCount",papers.size());result.put("workCount",workCount);
        result.put("rows",trials.stream().map(t->row(t,differences)).toList());
        result.put("differences",List.copyOf(differences));result.put("reasons",List.copyOf(reasons));
        result.put("conflicts",conflicts);
        return result;
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,reason);
    }

    private static Map<String,String> group(List<Map<String,Object>> papers) {
        var groups=new ArrayList<List<Map<String,Object>>>();
        for(var paper:papers) {
            var target=groups.stream().filter(g->g.stream().allMatch(other->ResearchChronology.sameWork(paper,other))).findFirst();
            if(target.isPresent())target.get().add(paper);
            else groups.add(new ArrayList<>(List.of(paper)));
        }
        var work=new HashMap<String,String>();
        for(var group:groups) {
            var id=group.stream().map(p->Objects.toString(p.get("workId"),"")).filter(x->!x.isBlank())
                    .min(String::compareTo).orElse(group.getFirst().get("id").toString());
            for(var paper:group)work.put(paper.get("id").toString(),id);
        }
        return work;
    }

    private static Map<String,Object> row(Trial trial,Set<String> differences) {
        var cells=new LinkedHashMap<String,Object>();
        for(String key:COLUMNS) {
            var value=trial.value(key);
            cells.put(key,Map.of("reported",!value.isBlank(),"value",value.isBlank()?"未报告":value,"different",differences.contains(key),
                    "sources",value.isBlank()?List.of():List.of(trial.source(key))));
        }
        var row=new LinkedHashMap<String,Object>();
        row.put("conditions",trial.data.settings.values().stream()
                .map(field->Map.of("value",field.value(),"source",field.source())).toList());
        row.put("cells",cells);row.put("versionId",trial.id());row.put("paperId",trial.id());row.put("workId",trial.work);
        row.put("parseRev",trial.paper.getOrDefault("parseRevision",1));
        row.put("title",ScholarlyStructureParser.printedTitle(Objects.toString(trial.paper.get("title"),trial.id())));
        for(String key:List.of("documentVersion","sourceVersion","sha256","indexVersion"))
            if(trial.paper.get(key)!=null)row.put(key,trial.paper.get(key));
        return row;
    }

    private static boolean sameMethod(Trial a,Trial b) {
        if(a.normalized("method").equals(b.normalized("method")))return true;
        if(a.metric.baseline.size()!=2 || !a.metric.baseline.equals(b.metric.baseline))return false;
        // A vs B and B vs A have an identical contrast. Preserve the actual order in each cell.
        for(Trial trial:List.of(a,b)) {
            var names=Arrays.stream(trial.normalized("method").split("\\h*(?:与|和|\\bvs\\b\\.?|\\bversus\\b|\\band\\b)\\h*"))
                    .sorted().toList();
            if(!names.equals(a.metric.baseline))return false;
        }
        return true;
    }

    private static boolean compatible(Trial a,Trial b,Set<String> reasons,Set<String> differences) {
        boolean ok=true;
        for(String key:List.of("task","dataset","split","method")) {
            String x=a.normalized(key),y=b.normalized(key);
            // Two fully named, opposite measurements can contradict on a specified dataset
            // and split. Missing task labels never grant permission to rank.
            if(key.equals("task") && x.isBlank() && y.isBlank() && a.metric.baseline.size()==2
                    && a.metric.direction*b.metric.direction<0 && sameMethod(a,b))continue;
            if(x.isBlank() || y.isBlank()) {
                reasons.add(LABELS.get(key)+"未报告或缺少可定位的原句");ok=false;
            } else if(!key.equals("method") && !x.equals(y)) {
                reasons.add(LABELS.get(key)+"不同");ok=false;
            }
        }
        if(!a.data.settings.keySet().equals(b.data.settings.keySet()) || a.data.unsafe || b.data.unsafe) {
            differences.add("method");reasons.add("实验配置、噪声、训练预算或评测协议未对齐");ok=false;
        }
        if(!a.metric.usable || !b.metric.usable) {
            reasons.add("缺少可核对的单项指标及其测量值");ok=false;
        } else if(!a.metric.key.equals(b.metric.key)) {
            reasons.add("指标或单位不同");ok=false;
        } else if(!a.metric.baseline.equals(b.metric.baseline)) {
            reasons.add("两份原文使用的对照不同");ok=false;
        } else if(!a.metric.measured || !b.metric.measured) {
            reasons.add("只有变化方向，缺少具体测量值，不能判优");
        }
        return ok;
    }

    private static Metric metric(String text) {
        var names=new LinkedHashSet<String>();
        var found=METRIC.matcher(text);
        while(found.find())names.add(normalize(found.group()));
        var units=new LinkedHashSet<String>();
        var unit=UNIT.matcher(text);
        while(unit.find())units.add(normalize(unit.group()).replace('％','%'));
        String key=String.join("/",names)+" "+String.join("/",units);
        boolean valid=names.size()==1 && units.size()<=1 && !NON_RESULT.matcher(text).find();
        long numbers=NUMBER.matcher(text).results().limit(3).count();
        var pairs=new TreeMap<String,BigDecimal>();
        var named=PAIR.matcher(text);
        while(named.find())pairs.put(normalize(named.group(1)),new BigDecimal(named.group(2)));
        if(pairs.size()==2) {
            int sign=pairs.firstEntry().getValue().compareTo(pairs.lastEntry().getValue());
            return new Metric(key,List.copyOf(pairs.keySet()),sign,valid && numbers==2,true);
        }
        var relative=DIRECTION.matcher(text);
        if(relative.find()) {
            int sign=Set.of("提高","提升","增加","上升","increased").contains(normalize(relative.group(2)))?1:-1;
            return new Metric(key,List.of(normalize(relative.group(1))),sign,valid && numbers<=1,numbers==1);
        }
        return new Metric(key,List.of(),0,valid && numbers==1 && pairs.size()<2,numbers==1);
    }
}
