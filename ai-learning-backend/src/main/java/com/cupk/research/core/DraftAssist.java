package com.cupk.research.core;

import com.cupk.research.documents.ProtectedTranslation;

import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.*;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/** P10.01 builds a preview only. Saving it still requires a separate draft request. */
@Service
public class DraftAssist {
    private final ResearchStore store;
    private final VerificationScopes scopes;
    private final FrozenSources sources;
    private final ResearchModel model;

    public DraftAssist(ResearchStore store, VerificationScopes scopes, FrozenSources sources, ResearchModel model) {
        this.store=store;
        this.scopes=scopes;
        this.sources=sources;
        this.model=model;
    }

    public Map<String,Object> preview(int owner,String project,Map<String,Object> input) {
        store.requireProject(project,owner);
        var mode=required(input,"mode");
        if("REVIEW".equals(mode) || "REVIEW_PLAN".equals(mode)) {
            if("REVIEW".equals(mode))only(input,"scopeId","mode","idea","abstract","confirmed","allowRemote","outlineId");
            else only(input,"scopeId","mode","idea","abstract","confirmed","allowRemote");
            if(input.containsKey("allowRemote") && !Boolean.FALSE.equals(input.get("allowRemote")))
                throw invalid("综述仅使用冻结范围内的本地材料");
        } else only(input,"scopeId","mode","idea","abstract","body","confirmed","allowRemote");
        if(!Boolean.TRUE.equals(input.get("confirmed")))throw invalid("请先确认生成草稿预览");
        var scope=required(input,"scopeId");
        var idea=optional(input,"idea",6000);
        var summary=optional(input,"abstract",3000);
        var plan=store.list(project,"verification_plan").stream()
                .filter(p->scope.equals(p.get("scopeId")) && map(p,"receipt").containsKey("runId"))
                .findFirst().orElseThrow(()->new ResponseStatusException(NOT_FOUND));
        return switch(mode) {
            case "REVIEW_PLAN","REVIEW" -> {
                var confirmation="REVIEW".equals(mode)?required(input,"outlineId"):"";
                var snapshot=writingSnapshot(project,plan);
                yield new DraftReview(store,sources,project,plan,snapshot).propose(mode,idea,summary,confirmation);
            }
            case "OUTLINE" -> outline(project,plan,idea,summary);
            case "ENGLISH" -> translate(input);
            default -> throw invalid("请选择综述、论文框架或学术英译");
        };
    }

    private Map<String,Object> writingSnapshot(String project,Map<String,Object> plan) {
        String run=required(map(plan,"receipt"),"runId");
        var snapshot=scopes.snapshot(project,run);
        if(!required(plan,"scopeId").equals(snapshot.get("scopeId")))throw stale();
        // A supplemented execution keeps the original public planId for replay.
        // DraftProof needs the record that owns the published scope, just as a saved draft does.
        var binding=new LinkedHashMap<>(snapshot);
        binding.put("planId",required(plan,"id"));
        return binding;
    }

    private static String optional(Map<String,Object> input,String key,int limit) {
        if(!input.containsKey(key))return "";
        if(!(input.get(key) instanceof String value) || value.codePointCount(0,value.length())>limit)
            throw invalid(("idea".equals(key)?"研究想法":"摘要")+"须为 "+limit+" 字以内的文本");
        return value.strip();
    }

    private static Map<String,Object> result(String mode,String body,List<Map<String,Object>> refs,int calls) {
        return Map.of("mode",mode,"body",body,"references",refs,"status","UNVERIFIED","externalCalls",calls);
    }

    private Map<String,Object> translate(Map<String,Object> input) {
        if(!Boolean.TRUE.equals(input.get("allowRemote")))
            throw invalid("请确认仅将本次待译正文发送给已配置的生成模型");
        String body=required(input,"body");
        if(!"CONFIGURED_UNVERIFIED".equals(map(model.capabilities(),"generation").get("status")))
            throw new VerificationProblem(503,"MODEL_NOT_CONFIGURED","学术英译模型尚未配置或配置不可用，原稿未修改。");
        // No project metadata, abstract, verification extracts or other documents enter this call.
        String translation;
        try {
            var source=ProtectedTranslation.protect(body);
            String generated=model.generate("仅将用户提交的文本译为学术英语。逐字保留数字、单位符号和型号。"
                    +"每个 RSLITERAL_ 开头到 _END 结尾的标记须原样保留一次。保留术语和结论的限定条件。"
                    +"只返回译文，不添加数据、文献或核验结论。",source.text());
            translation=source.restore(generated,"en");
        } catch(RuntimeException unavailable) {
            throw new VerificationProblem(502,"TRANSLATION_FAILED","英译服务未能完成请求，原稿未修改，请稍后重试。");
        }
        return result("ENGLISH",translation,List.of(),1);
    }

    private Map<String,Object> outline(String project,Map<String,Object> plan,String idea,String summary) {
        if(idea.isBlank() && summary.isBlank())throw invalid("请先填写研究想法或摘要");
        var snapshot=writingSnapshot(project,plan);
        var refs=new ArrayList<Map<String,Object>>();
        var related=new StringBuilder();
        if(Boolean.TRUE.equals(snapshot.get("scopeValid")) && snapshot.containsKey("artifactRev")) {
            var proof=new DraftProof(store,sources,project,snapshot);
            var numbers=new LinkedHashMap<String,Integer>();
            for(var decision:rows(snapshot,"decisions")) {
                if(!Boolean.TRUE.equals(decision.get("adoptable")))continue;
                // Reopen the audited sentence and revalidate every pinned passage. Never
                // infer support from a title, a citation edge or a submitted reference list.
                var line=proof.resolve(decision);
                if(line==null)continue;
                var experiments=rows(line,"sources").stream()
                        .filter(s->Set.of("EXPERIMENT","RESULT").contains(s.get("role"))).toList();
                if(experiments.isEmpty())continue;
                related.append(required(line,"text")).append('\n');
                for(var e:experiments) {
                    String work=required(e,"workId");
                    int number=numbers.computeIfAbsent(work,id->{
                        String title=Objects.toString(e.get("title"),"").strip();
                        if(title.isEmpty())title=Objects.toString(e.get("filename"),id);
                        refs.add(Map.of("workId",id,"title",title));
                        return refs.size();
                    });
                    var anchor=map(e,"anchor");
                    related.append("原文「").append(required(e,"quote")).append("」[").append(number).append(']');
                    if(anchor.get("page") instanceof Number page && page.intValue()>0)
                        related.append(" 第 ").append(page).append(" 页");
                    else related.append(" 段落 ").append(required(anchor,"blockId"));
                    related.append('\n');
                }
            }
        }

        var body=new StringBuilder("摘要\n");
        body.append(summary.isBlank()?"本研究拟考察以下问题。\n"+idea:summary);
        body.append("\n\n引言\n");
        if(!idea.isBlank())body.append(idea).append('\n');
        body.append("本研究将区分已有实验观察与拟验证的假设，明确适用对象和比较条件。");
        body.append("\n\n相关工作\n");
        if(related.isEmpty()) {
            body.append(Boolean.FALSE.equals(snapshot.get("scopeValid"))
                    ?"核验范围已变化，请重新核验后补充相关工作。"
                    :"当前范围尚无可引用的终检实验依据，需补充材料后再核实。");
        } else {
            body.append(related).append("以上为选定资料中的观察，尚需核对其与本研究问题的适用条件。");
        }
        body.append("\n\n研究计划\n");
        body.append("1. 将研究问题拆分为可检验的假设，逐项确定研究对象、方法与对照组。\n");
        body.append(refs.isEmpty()?"2. 补充实验来源，记录数据集、评价指标与计量单位。"
                :"2. 对照上述来源逐项核查数据集、方法配置与评价指标，标明无法直接比较的条件。");
        body.append("\n3. 在同一评测条件下记录结果和反例，依据实际观测判断假设是否成立。");
        if(!refs.isEmpty()) {
            body.append("\n\n参考文献");
            for(int i=0;i<refs.size();i++)body.append("\n[").append(i+1).append("] ").append(refs.get(i).get("title"));
        }
        return result("OUTLINE",body.toString(),refs,0);
    }
}
