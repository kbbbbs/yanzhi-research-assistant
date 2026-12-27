package com.cupk.research.core;

import java.util.*;
import java.util.regex.Pattern;
import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.*;

/** Closed, local plans. No model-proposed expression or client-provided step is executed. */
final class LocalPlan {
    static final String TASK="agent_plan";
    static final String RULES="local-workbench-1";
    private final FrozenSources sources;
    LocalPlan(FrozenSources sources) { this.sources=sources; }

    static String objective(Map<String,Object> input) {
        String text=required(input,"objective").strip();
        if (text.codePointCount(0,text.length())>4000) throw invalid("研究目标限 1–4000 个字符");
        return text;
    }

    private static final Pattern PRIVATE_QUERY = Pattern.compile(
            "(?i)(?:^|\\s)(?:[a-z]:/|/|~/|\\.{1,2}/)|\\b(?:bearer\\s+|sk-|(?:token|api[_-]?key|password|secret)\\s*[:=])");

    static void checkGrants(String goal,Map<String,Object> grants) {
        boolean enabled=Boolean.TRUE.equals(grants.get("externalSearch"));
        if (!(grants.get("externalSearch") instanceof Boolean)
                || !List.of().equals(grants.get("generation")) || !List.of().equals(grants.get("embedding"))
                || !List.of().equals(grants.get("ocr"))) throw invalid("本地计划禁止将内容发送给远端处理服务");
        if (!enabled) {
            only(grants,"externalSearch","generation","embedding","ocr");
            return;
        }
        if (!goal.equals("VERIFY")) throw invalid("仅研究进展核验可以申请补检");
        only(grants,"externalSearch","generation","embedding","ocr","queries","sources");
        if (!(grants.get("sources") instanceof List<?> names) || names.isEmpty() || names.size()>2
                || !names.stream().allMatch(v->"arxiv".equals(v)||"openalex".equals(v))
                || new HashSet<>(names).size()!=names.size()) throw invalid("请选择许可来源");
        if (!(grants.get("queries") instanceof List<?> terms) || terms.isEmpty() || terms.size()>2)
            throw invalid("请提供一至两条独立的公开查询式");
        Set<String> seen=new HashSet<>();
        for(Object term:terms) {
            if (!(term instanceof String q) || q.isBlank() || q.length()>240 || q.contains("://")
                    || q.contains("\\") || q.contains("@") || q.matches("(?s).*\\p{Cntrl}.*")
                    || PRIVATE_QUERY.matcher(q).find()
                    || !seen.add(q.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ")))
                throw invalid("请去重并仅使用公开检索词，勿填写路径、地址或私人内容");
        }
    }

    static Map<String,Object> limits(Map<String,Object> grants, int count) {
        boolean enabled=Boolean.TRUE.equals(grants.get("externalSearch")) && count<100;
        return Map.of("rounds",enabled?1:0,"queries",enabled?2:0,"candidates",enabled?5:0,
                "additions",enabled?Math.min(3,100-count):0,"versions",100,"requestSeconds",15,"windowSeconds",90);
    }

    static Map<String,Object> budget(Map<String,Object> plan) {
        int versions=rows(plan,"versions").size();
        var remaining=new LinkedHashMap<>(limits(map(plan,"grants"),versions));
        remaining.keySet().retainAll(Set.of("rounds","queries","candidates","additions"));
        // No network adapter in this local workflow. A ceiling is not a consumed request.
        return Map.of("rounds",0,"queries",0,"candidates",0,"additions",0,"requests",0,
                "remaining",remaining,"versions",versions);
    }

    static List<Map<String,Object>> steps(String goal) {
        if (goal.equals("VERIFY")) return VerificationEngine.steps();
        var tools=switch(goal) {
            case "COMPARE" -> List.of("prepare","retrieve","compare","final");
            case "REVIEW" -> List.of("prepare","retrieve","outline","compose","final");
            default -> throw invalid("请指定可用的研究目标");
        };
        List<Map<String,Object>> result=new ArrayList<>();
        for(int i=0;i<tools.size();i++) {
            String tool=tools.get(i);
            result.add(Map.of("stepId","s"+(i+1),"tool",tool,"dependsOn",i==0?List.of():List.of("s"+i),
                    "inputs",i==0?List.of("versions","objective"):List.of("s"+i+".output"),
                    "when",tool.equals("compose")?"OUTLINE_CONFIRMED":"ALWAYS",
                    "onFailure",tool.equals("prepare")?"STOP":"BLOCK_DEPENDENTS"));
        }
        return result;
    }

    // Match literal phrases or Chinese bigrams. Return original text and pins; never infer a ranking from a score.
    private static final Pattern TOKEN=Pattern.compile("[\\p{IsHan}]+|[\\p{L}\\p{N}]+");
    private static Set<String> terms(String goal) {
        var matcher=TOKEN.matcher(goal.toLowerCase(Locale.ROOT));
        Set<String> words=new LinkedHashSet<>();
        while(matcher.find() && words.size()<64) {
            var s=matcher.group();
            if (s.length()>2 && Character.UnicodeScript.of(s.codePointAt(0))==Character.UnicodeScript.HAN) {
                for(int i=0;i<s.length()-1 && words.size()<64;i++) words.add(s.substring(i,i+2));
            } else if(s.length()>=2) words.add(s);
        }
        return words;
    }

    private List<Map<String,Object>> retrieve(ResearchTasks.TaskContext ctx, Map<String,Object> plan) {
        var words=terms(required(plan,"objective"));
        var items=new ArrayList<Map<String,Object>>();
        for(var pin:rows(plan,"versions")) {
            if(ctx.cancelled())throw new java.util.concurrent.CancellationException();
            var doc=sources.pinned(ctx.projectId(),plan,pin);
            var item=new LinkedHashMap<String,Object>();
            item.put("versionId",pin.get("versionId"));
            item.put("parseRev",pin.get("parseRev"));
            item.put("title",doc.getOrDefault("title","未命名文献"));
            int best=0;
            for(var block:rows(doc,"blocks")) {
                var original=Objects.toString(block.get("text"),"");
                var text=original.toLowerCase(Locale.ROOT);
                if(text.isBlank() || !(block.get("id") instanceof String)) continue;
                int score=0, first=Integer.MAX_VALUE;
                for(String word:words) {
                    int pos=text.indexOf(word);
                    if(pos>=0){ score++;first=Math.min(first,pos); }
                }
                if(score<=best) continue;
                best=score;
                int start=Math.max(0,Math.min(first,original.length())-60);
                if(start>0 && Character.isLowSurrogate(original.charAt(start))) start--;
                int from=original.codePointCount(0,start), to=Math.min(from+260,original.codePointCount(0,original.length()));
                item.put("start",from); item.put("end",to);
                item.put("excerpt",original.substring(start,original.offsetByCodePoints(0,to)));
                item.put("blockId",block.get("id"));
                item.remove("page");
                if(block.get("page") instanceof Number page) item.put("page",page);
            }
            if(best==0) item.put("missing","未找到匹配原句，需人工补充");
            items.add(item);
        }
        return items;
    }

    private void verifyExcerpts(String project,Map<String,Object> plan,List<Map<String,Object>> items) {
        var pins=rows(plan,"versions");
        if (items.size()!=pins.size()) throw stale();
        for(int i=0;i<items.size();i++) {
            var item=items.get(i);
            if(!pins.get(i).get("versionId").equals(item.get("versionId"))) throw stale();
            if(!item.containsKey("excerpt")) continue;
            var anchor=new LinkedHashMap<>(item);
            anchor.keySet().retainAll(Set.of("versionId","parseRev","page","blockId","start","end"));
            var doc=sources.pinned(project,plan,pins.get(i));
            if(!sources.excerpt(doc,anchor).get("quote").equals(item.get("excerpt")))throw stale();
        }
    }

    Map<String,Object> run(ResearchTasks.TaskContext ctx,Map<String,Object> plan) {
        String goal=required(plan,"goal"), scope=required(plan,"scopeId");
        var pins=rows(plan,"versions");
        var current=ctx.current();
        var saved=map(current,"artifacts");
        List<Map<String,Object>> items=List.of();
        boolean review=goal.equals("REVIEW");
        var funds=current.containsKey("budget")?map(current,"budget"):budget(plan);
        var prepared=rows(plan,"preparation");
        boolean gaps=prepared.stream().anyMatch(v->"PARTIAL".equals(v.get("status")));
        List<String> inputs=pins.stream().map(v->required(v,"versionId")).toList();
        for(var node:steps(goal)) {
            String step=required(node,"stepId"),tool=required(node,"tool");
            String id=VerificationEngine.key(ctx.taskId(),scope,step,RULES);
            int progress=Integer.parseInt(step.substring(1))* (review?19:24);
            var old=map(saved,step);
            if(!old.isEmpty()) {
                if(!id.equals(old.get("id")) || !inputs.equals(old.get("inputIds"))) throw stale();
                if(old.containsKey("rows")) items=rows(old,"rows");
                ctx.step(step,"复用当前范围已完成的步骤","REUSED",progress,
                        Map.of("inputIds",inputs,"outputIds",List.of(id),"reusedFrom",old.get("attempt"),"hits",old.get("hits")));
            } else {
                long started=System.nanoTime();
                ctx.step(step,"正在执行已确认的步骤","RUNNING",Math.max(1,progress-(review?19:24)),
                        Map.of("inputIds",inputs,"tool",tool));
                var product=new LinkedHashMap<String,Object>();
                product.put("id",id);product.put("inputIds",inputs);product.put("attempt",ctx.attempt());
                product.put("scopeId",scope);
                String detail=switch(tool) {
                    case "prepare" -> "已复核 "+pins.size()+" 个版本与解析修订";
                    case "retrieve" -> {
                        items=retrieve(ctx,plan);
                        yield "已逐篇检索并保留原文位置";
                    }
                    case "compare" -> "按选文并列研究原句，缺项不排名";
                    case "outline" -> "已按文献组织提纲，请核对后继续";
                    case "compose" -> "按已确认提纲整理摘录，未写入草稿";
                    case "final" -> {
                        verifyExcerpts(ctx.projectId(),plan,items);
                        yield "已逐条复核原文与版本，候选内容须人工审阅";
                    }
                    default -> throw invalid("未知计划步骤");
                };
                int hits=(int)items.stream().filter(row->row.containsKey("excerpt")).count();
                product.put("hits",hits);
                if(!tool.equals("prepare"))product.put("rows",items);
                product.put("kind",tool.equals("outline")?"OUTLINE":tool.equals("final")?goal:tool.toUpperCase(Locale.ROOT));
                product.put("elapsedMs",(System.nanoTime()-started)/1_000_000L);
                ctx.saveStep(step,detail,progress,product,funds);
            }
            if(tool.equals("outline") && current.get("approvedPendingId")==null)
                throw new ResearchInputRequired("请核对已选原文和综述提纲，确认后继续");
            inputs=List.of(id);
        }
        var last=map(map(ctx.current(),"artifacts"),"s"+steps(goal).size());
        boolean partial=gaps||items.stream().anyMatch(row->row.containsKey("missing"));
        var result=new LinkedHashMap<>(last);
        result.put("status",partial?"PARTIAL":"SUCCEEDED");
        result.put("adoptable",false);
        return result;
    }
}
