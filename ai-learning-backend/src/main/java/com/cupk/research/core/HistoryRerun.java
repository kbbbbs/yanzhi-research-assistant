package com.cupk.research.core;

import java.util.*;
import org.springframework.web.server.ResponseStatusException;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.*;

/** Rebuild a local-only request from one published execution. Never substitute preferred versions. */
record HistoryRerun(Map<String,Object> view,List<Map<String,Object>> versions,
                    List<Map<String,Object>> questions) {
    static HistoryRerun inspect(String project,Map<String,Object> task,Map<String,Object> plan,FrozenSources sources) {
        String goal=Objects.toString(plan.getOrDefault("goal","VERIFY"));
        var view=new LinkedHashMap<String,Object>();
        var kept=new ArrayList<Map<String,Object>>();
        var changed=new ArrayList<Map<String,Object>>();
        var unavailable=new ArrayList<Map<String,Object>>();
        var pins=new ArrayList<Map<String,Object>>();
        var fingerprints=new TreeMap<String,String>();
        var titles=new HashMap<String,String>();
        var reasons=new LinkedHashSet<String>();
        if (!Set.of("SUCCEEDED","PARTIAL","FAILED","CANCELLED").contains(task.get("status")))
            throw invalid("请在原执行结束后再新建执行");
        if(plan.get("preparation") instanceof List<?>)
            for(var row:rows(plan,"preparation"))titles.put(required(row,"versionId"),Objects.toString(row.get("title"),""));
        for(var old:rows(plan,"versions")){
            String id=required(old,"versionId");
            var item=new LinkedHashMap<String,Object>();
            item.put("versionId",id);
            item.put("title",titles.getOrDefault(id,id));
            item.put("previous",old);
            FrozenSources.Current current;
            try {
                current=sources.inspect(project,id);
            } catch (ResponseStatusException missing) {
                if(missing.getStatusCode().value()!=404)throw missing;
                item.put("reason","历史文件已不可用");
                unavailable.add(item);
                continue;
            } catch (VerificationProblem stale) {
                item.put("reason","文件已归档或原文与索引未就绪");
                unavailable.add(item);
                continue;
            }
            var now=current.pin();
            item.put("current",now);
            item.put("title",current.title());
            if(!Objects.equals(old.get("sha256"),now.get("sha256"))){
                item.put("reason","原件已变化，不能替换历史文件");
                unavailable.add(item);
                continue;
            }
            pins.add(now);
            fingerprints.put(id,current.fingerprint());
            var changes=new ArrayList<String>();
            if(!Objects.equals(old.get("parseRev"),now.get("parseRev")))changes.add("解析修订");
            if(!Objects.equals(old.get("indexRev"),now.get("indexRev")))changes.add("索引");
            if(!Objects.equals(old.get("workRev"),now.get("workRev")) ||
                    !Objects.equals(old.get("workId"),now.get("workId")))changes.add("作品分组");
            if(!current.fingerprint().equals(map(plan,"fingerprints").get(id)))changes.add("资料内容");
            if(changes.isEmpty())kept.add(item);
            else {
                item.put("reason",String.join("、",changes)+"有变化");
                changed.add(item);
            }
        }
        if(pins.isEmpty())reasons.add("没有可用版本，请重新选文。");
        if(goal.equals("COMPARE") && pins.size()<2)reasons.add("对比至少需要两份可用文献。");
        var inputs=new ArrayList<Map<String,Object>>();
        if(goal.equals("VERIFY")){
            var frozen=rows(plan,"claimSnapshots");
            if(frozen.isEmpty())reasons.add("历史命题不完整，请重新确认原句。");
            for(var claim:frozen){
                var input=new LinkedHashMap<String,Object>();
                for(String k:List.of("text","claimType","quantifier","conditions"))input.put(k,claim.get(k));
                var ids=map(claim,"conditions").get("versionIds");
                if(ids instanceof List<?> list && !fingerprints.keySet().containsAll(list))
                    reasons.add("命题限定的版本不可用，请重新确认范围。");
                var anchors=new ArrayList<Map<String,Object>>();
                var translations=map(claim,"referenceTranslations");
                for(var frozenOrigin:rows(claim,"origins")){
                    String id=required(frozenOrigin,"versionId");
                    var anchor=new LinkedHashMap<String,Object>();
                    for(String k:List.of("versionId","parseRev","page","blockId","start","end"))
                        if(frozenOrigin.containsKey(k))anchor.put(k,frozenOrigin.get(k));
                    if(!fingerprints.containsKey(id))reasons.add("原始依据不可用，请改选原文。");
                    else {
                        try {
                            var resolved=sources.resolve(project,anchor);
                            if(!required(resolved,"quote").equals(frozenOrigin.get("quote")))throw stale();
                        } catch(VerificationProblem mismatch) {
                            reasons.add("原句或解析修订已变化，请重新定位并确认原文。");
                        }
                    }
                    if(translations.get(String.valueOf(anchors.size())) instanceof String text)anchor.put("translation",text);
                    anchors.add(anchor);
                }
                if(anchors.isEmpty())reasons.add("原始依据缺失，请重新选择原文。");
                input.put("origins",anchors);
                inputs.add(input);
            }
        }
        view.put("runId",task.get("id"));
        view.put("scopeId",plan.get("scopeId"));
        view.put("goal",goal);
        view.put("objective",plan.getOrDefault("objective",""));
        view.put("planRev",plan.get("planRev"));
        view.put("questions",inputs.stream().map(c->c.get("text")).toList());
        view.put("kept",kept);
        view.put("changed",changed);
        view.put("unavailable",unavailable);
        view.put("blockers",List.copyOf(reasons));
        view.put("canRun",reasons.isEmpty());
        view.put("externalSearch",false);
        var digest=sources.digest(List.of(project,view,inputs,pins,fingerprints,task.get("revision")));
        view.put("previewHash",digest);
        return new HistoryRerun(view,pins,inputs);
    }
}
