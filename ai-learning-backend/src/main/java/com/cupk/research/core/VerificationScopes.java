package com.cupk.research.core;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.*;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/**
 * Freeze S0, then run the approved local verification steps. Existing receipts
 * for preparation-only tasks remain readable, without implicit re-execution.
 */
@Service
public class VerificationScopes {
    public static final String TASK = "verify_scope";
    private static final String PLAN = "verification_plan";
    private static final String CLAIM = "verification_claim";
    private static final Map<String,Object> LOCAL_ONLY = Map.of(
            "externalSearch",false,"generation",List.of(),"embedding",List.of(),"ocr",List.of());
    public static boolean isVerification(Map<String,Object> input) {
        return "VERIFY".equalsIgnoreCase(Objects.toString(input.get("goal"), "").strip())
                || !Collections.disjoint(input.keySet(), Set.of("planId","planRev","scopeId","grants","versions",
                "claims","claimId","claimRev","origins","parentRunId","replacePlanId","expectedPlanRev"))
                || ResearchOperations.stringList(input.get("steps")).contains("future");
    }

    private final ResearchStore store;
    private final ResearchTasks tasks;
    private final FrozenSources sources;
    private final VerificationEngine engine;

    public VerificationScopes(ResearchStore store, ResearchTasks tasks, FrozenSources sources) {
        this.store=store;
        this.tasks=tasks;
        this.sources=sources;
        this.engine=new VerificationEngine(store,sources);
    }

    @PostConstruct void register() {
        tasks.register(TASK,this::prepare);
    }

    /** Use the project row as a transaction lock, including across simultaneous application instances. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> submit(int owner, String project, String operation, String key, Map<String,Object> input) {
        return once(owner,project,operation,key,input,()->switch(operation) {
            case "claims" -> saveClaim(project,input);
            case "plans" -> preview(project,input);
            case "runs" -> confirm(owner,project,input);
            default -> throw invalid("未知核验动作");
        });
    }

    /** Every caller runs inside its enclosing write transaction. */
    Map<String,Object> once(int owner,String project,String operation,String key,Map<String,Object> input,
                            java.util.function.Supplier<Map<String,Object>> action) {
        store.lockProject(project,owner);
        if (key==null || key.isBlank() || key.length()>128) throw invalid("请提交有效的 Idempotency-Key");
        String receiptId=UUID.nameUUIDFromBytes((owner+"/"+project+"/"+operation+"/"+key).getBytes(StandardCharsets.UTF_8)).toString();
        String digest=sources.digest(input);
        var old=store.find(project,"verification_receipt",receiptId);
        if (old!=null) {
            if (!digest.equals(old.get("requestDigest")))
                throw new VerificationProblem(409,"KEY_CONFLICT","操作键已对应不同请求");
            return map(old,"response");
        }
        var response=action.get();
        store.put(project,"verification_receipt",receiptId,Map.of("requestDigest",digest,"response",response));
        return response;
    }

    private Map<String,Object> saveClaim(String project,Map<String,Object> body) {
        only(body,"text","claimType","quantifier","conditions","origins","previous");
        var text=required(body,"text");
        if (text.codePointCount(0,text.length())>4000) throw invalid("问题不能超过 4000 个字符");
        String type=required(body,"claimType"),quantifier=required(body,"quantifier");
        if (!Set.of("EXISTS","VALUE","EFFECT","EFFICIENCY","RELATION").contains(type)
                || !Set.of("ANY","NAMED","GROUP","ALL").contains(quantifier)) throw invalid("命题类型或量词无效");
        var conditions=map(body,"conditions");
        only(conditions,"object","method","workType","baseline","dataset","split","configuration",
                "metric","direction","unit","target","precision","environment","workload",
                "relationType","versionIds","efficiencyType","tableNumber");
        var missing = missingFields(type,quantifier,conditions);
        var origins=rows(body,"origins").stream().map(a->sources.resolve(project,a)).toList();
        if (origins.isEmpty()) throw invalid("至少确认一条原文");
        String id=null;
        if (body.containsKey("previous")) id=required(resolveClaim(project,map(body,"previous")),"id");
        var data=new LinkedHashMap<>(body);
        data.put("origins",origins);
        data.put("missingFields",missing);
        var saved=store.put(project,CLAIM,id,data);
        return Map.of("claimId",saved.get("id"),"claimRev",saved.get("revision"),"missingFields",missing,
                "quotes",origins.stream().map(a->a.get("quote")).toList());
    }

    private List<String> missingFields(String type,String quantifier,Map<String,Object> conditions) {
        var needed=new LinkedHashSet<>(List.of("object"));
        needed.addAll(switch(type) {
            case "EXISTS" -> List.of("method","workType");
            case "VALUE" -> List.of("versionIds","dataset","configuration","metric","unit","target","precision");
            case "EFFECT" -> List.of("method","baseline","metric","direction","configuration");
            case "RELATION" -> List.of("versionIds","relationType");
            default -> "THEORY".equals(conditions.get("efficiencyType")) ? List.of("efficiencyType","method")
                    : List.of("efficiencyType","method","environment","workload","baseline","direction");
        });
        if (conditions.containsKey("tableNumber")) {
            if (!Set.of("VALUE","EFFICIENCY").contains(type)
                    || !(conditions.get("tableNumber") instanceof String number) || !number.matches("[1-9][0-9]*"))
                throw invalid("表号必须是正整数，且仅用于数值或效率核验");
            needed.add("versionIds");
        }
        if (Set.of("ALL","NAMED").contains(quantifier)) needed.add("versionIds");
        if (conditions.containsKey("precision")) nonnegative(conditions,"precision");
        for (var e:conditions.entrySet()) {
            if (e.getKey().equals("versionIds")) {
                if (!(e.getValue() instanceof List<?> ids) || ids.size()>100 ||
                        ids.stream().anyMatch(i -> !(i instanceof String s) || s.isBlank()) ||
                        new HashSet<>(ids).size()!=ids.size()) throw invalid("目标版本列表无效");
            } else if (!e.getKey().equals("precision") && !(e.getValue() instanceof String)) {
                throw invalid("命题条件格式无效");
            }
        }
        if (conditions.containsKey("direction") && !Set.of("LOWER","HIGHER","EQUAL").contains(conditions.get("direction")))
            throw invalid("指标方向无效");
        if (conditions.containsKey("efficiencyType") && !Set.of("THEORY","TIME","THROUGHPUT","MEMORY").contains(conditions.get("efficiencyType")))
            throw invalid("效率类型无效");
        if (conditions.containsKey("relationType") && !Set.of("CITES","ADOPTS","RESPONDS").contains(conditions.get("relationType")))
            throw invalid("关系类型无效");
        return needed.stream().filter(k -> {
            Object v=conditions.get(k);
            if (v instanceof List<?> ids) return ids.isEmpty() || (type.equals("RELATION") && ids.size()!=2);
            return v==null || v.toString().isBlank();
        }).toList();
    }

    private Map<String,Object> resolveClaim(String project, Map<String,Object> ref) {
        only(ref,"claimId","claimRev");
        var claim=store.get(project,CLAIM,required(ref,"claimId"));
        if (!Objects.equals(positive(ref,"claimRev"),claim.get("revision"))) throw stale();
        return claim;
    }

    private List<Map<String,Object>> checkClaims(String project, List<Map<String,Object>> refs,
                                                 FrozenSources.Manifest manifest) {
        var seen=new HashSet<String>();
        var claims=new ArrayList<Map<String,Object>>();
        if (refs.isEmpty()) throw invalid("请先确认原问题");
        for (var ref:refs) {
            var c=resolveClaim(project,ref);
            if (!seen.add(required(c,"id"))) throw invalid("命题不能重复");
            if (!List.of().equals(c.get("missingFields"))) throw invalid("请补齐命题条件");
            for (var a:rows(c,"origins")) {
                var id=required(a,"versionId");
                if (!manifest.fingerprints().containsKey(id)) throw invalid("原始依据必须在所选范围内");
                if (!Objects.equals(a.get("fingerprint"),manifest.fingerprints().get(id)) ||
                        manifest.versions().stream().noneMatch(p->id.equals(p.get("versionId"))
                                && a.get("parseRev").equals(p.get("parseRev")))) throw stale();
            }
            var ids=map(c,"conditions").get("versionIds");
            if (ids instanceof List<?> list && !manifest.fingerprints().keySet().containsAll(list))
                throw invalid("命题限定的目标版本不在所选范围");
            claims.add(c);
        }
        return claims;
    }

    private Map<String,Object> preview(String project, Map<String,Object> input) {
        only(input,"goal","claims","versions","grants","parentRunId","replacePlanId","expectedPlanRev");
        if (!"VERIFY".equals(input.get("goal")) || !LOCAL_ONLY.equals(input.get("grants")))
            throw invalid("本阶段只接受关闭外查及远程服务的范围预览");
        var manifest=sources.freeze(project,rows(input,"versions"),null);
        var refs=rows(input,"claims");
        var claims=checkClaims(project,refs,manifest);
        var snapshot=new LinkedHashMap<String,Object>();
        if (input.containsKey("parentRunId")) {
            var parent=required(input,"parentRunId");
            task(project,parent);
            snapshot.put("parentRunId",parent);
        }
        String id=UUID.randomUUID().toString();
        int revision=1;
        if (input.containsKey("replacePlanId") || input.containsKey("expectedPlanRev")) {
            id=required(input,"replacePlanId");
            var previous=store.get(project,PLAN,id);
            if (previous.containsKey("receipt") || !Objects.equals(previous.get("planRev"),positive(input,"expectedPlanRev")))
                throw stale();
            revision=positive(input,"expectedPlanRev")+1;
        }
        var view=new LinkedHashMap<String,Object>();
        view.put("planId",id);
        view.put("planRev",revision);
        view.put("scopeId",UUID.randomUUID().toString());
        view.put("versions",manifest.versions());
        view.put("preparation",manifest.preparation());
        view.put("claims",refs);
        view.put("grants",LOCAL_ONLY);
        view.put("maxExternalCalls",0);
        view.put("steps",VerificationEngine.steps());
        view.put("warnings",List.of("只查所选版本。当前采用本地关键词和原文规则，未启用向量查询、外部补查或自动写稿。"));
        snapshot.put("rules",VerificationEngine.RULES);
        snapshot.putAll(view);
        snapshot.put("fingerprints",manifest.fingerprints());
        snapshot.put("claimSnapshots",claims);
        store.put(project,PLAN,id,snapshot);
        return view;
    }

    void revalidate(String project,Map<String,Object> plan) {
        var manifest=sources.freeze(project,rows(plan,"versions"),map(plan,"fingerprints"));
        checkClaims(project,rows(plan,"claims"),manifest);
    }

    private Map<String,Object> confirm(int owner,String project,Map<String,Object> input) {
        only(input,"planId","planRev","confirmed");
        if (!Boolean.TRUE.equals(input.get("confirmed"))) throw invalid("请确认核验范围");
        String id=required(input,"planId");
        var plan=store.get(project,PLAN,id);
        if (!Objects.equals(positive(input,"planRev"),plan.get("planRev"))) throw stale();
        if (plan.containsKey("receipt")) return map(plan,"receipt");
        if (!VerificationEngine.RULES.equals(plan.get("rules"))) throw stale();
        revalidate(project,plan);
        var task=tasks.submit(project,owner,TASK,Map.of("planId",id,"planRev",plan.get("planRev"),"scopeId",plan.get("scopeId")));
        var receipt=Map.of("runId",task.get("id"),"scopeId",plan.get("scopeId"),"attempt",1,"status","QUEUED");
        plan.put("scopeConfirmedBy",owner);
        plan.put("scopeConfirmedAt",java.time.Instant.now().toString());
        plan.put("receipt",receipt);
        store.put(project,PLAN,id,plan);
        return receipt;
    }

    private Map<String,Object> prepare(ResearchTasks.TaskContext ctx,Map<String,Object> input) {
        var project=ctx.projectId();
        ctx.checkpoint("检查所选版本、原句和索引",10);
        var plan=store.get(project,PLAN,required(input,"planId"));
        if (!ctx.taskId().equals(map(plan,"receipt").get("runId")) || !plan.get("scopeId").equals(input.get("scopeId")))
            throw new ResearchInputRequired("计划快照无法对应此任务，请重新预览");
        try {
            revalidate(project,plan);
            return engine.run(ctx,plan,()->revalidate(project,plan));
        } catch (VerificationProblem | ResponseStatusException stale) {
            throw new ResearchInputRequired("原句或文献版本已变化，请新建关联执行并确认范围");
        }
    }

    private Map<String,Object> task(String project,String runId) {
        var task=store.get(project,"task",runId);
        if (!TASK.equals(task.get("type"))) throw new ResponseStatusException(NOT_FOUND);
        return task;
    }

    public Map<String,Object> evidence(String project,String id) {
        var record=store.get(project,VerificationEngine.EVIDENCE,id);
        var payload=map(record,"payload");
        var task=task(project,required(record,"runId"));
        String scope=required(payload,"scopeId");
        if(!scope.equals(map(task,"input").get("scopeId")) || !id.equals(payload.get("evidenceId")))
            throw new ResponseStatusException(NOT_FOUND);
        var plan=store.get(project,PLAN,required(map(task,"input"),"planId"));
        if(!scope.equals(plan.get("scopeId")) || !VerificationEngine.readableRules(plan.get("rules")))
            throw new ResponseStatusException(NOT_FOUND);
        var initial=store.find(project,"verification_review",VerificationEngine.key(scope,"INITIAL",required(plan,"rules")));
        if(initial==null || rows(initial,"decisions").stream().noneMatch(d->ResearchOperations.stringList(d.get("evidenceIds")).contains(id)))
            throw new ResponseStatusException(NOT_FOUND);
        return payload;
    }

    public Map<String,Object> snapshot(String project,String runId) {
        var task=task(project,runId);
        var plan=store.get(project,PLAN,required(map(task,"input"),"planId"));
        var view=new LinkedHashMap<String,Object>();
        for (String field:List.of("planId","planRev","scopeId","parentRunId","versions","preparation","claims","grants","warnings"))
            if (plan.containsKey(field)) view.put(field,plan.get(field));
        view.put("runId",runId);
        view.put("status",task.get("status"));
        view.put("stage",map(task,"result").getOrDefault("stage","PREPARE"));
        view.put("attempt",Math.max(1,((Number)task.get("attempts")).intValue()));
        view.put("lastSeq",task.get("revision"));
        view.put("externalCalls",0);
        view.put("decisions",List.of());
        view.put("batches",map(task,"result").getOrDefault("batches",List.of()));
        view.put("origins",rows(plan,"claimSnapshots").stream().map(VerificationScopes::publicClaim).toList());
        if ("WAITING_INPUT".equals(task.get("status"))) view.put("waitingFor",task.get("step"));
        if(VerificationEngine.RULES.equals(plan.get("rules"))){
            boolean valid=!"WAITING_INPUT".equals(task.get("status"));
            if (VerificationEngine.published(task)) {
                try { revalidate(project,plan); }
                catch (VerificationProblem | ResponseStatusException stale) { valid=false; }
            }
            engine.populate(project,plan,task,view,valid);
        } else if(VerificationEngine.readableRules(plan.get("rules"))){
            view.put("readOnly",true);
            engine.populate(project,plan,task,view,false);
        }
        return view;
    }

    /** Only project fields from the confirmed snapshot. A later claim revision is a different question. */
    private static Map<String,Object> publicClaim(Map<String,Object> frozen) {
        var view=new LinkedHashMap<String,Object>();
        view.put("claimId",frozen.get("id"));
        view.put("claimRev",frozen.get("revision"));
        for (String field:List.of("text","claimType","quantifier","conditions"))
            if (frozen.containsKey(field)) view.put(field,frozen.get(field));
        view.put("origins",rows(frozen,"origins").stream().map(source->{
            var location=new LinkedHashMap<String,Object>();
            for (String field:List.of("versionId","parseRev","blockId","page","start","end","quote"))
                if (source.containsKey(field)) location.put(field,source.get(field));
            return location;
        }).toList());
        return view;
    }
}
