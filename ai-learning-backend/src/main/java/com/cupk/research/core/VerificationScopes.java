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
    private final LocalPlan local;
    @org.springframework.beans.factory.annotation.Value("${research.plan-confirmation-seconds:1800}")
    private long confirmationSeconds=1800;

    @org.springframework.beans.factory.annotation.Autowired
    void enableSupplement(SupplementSearch worker) { engine.enableSupplement(worker); }

    public VerificationScopes(ResearchStore store, ResearchTasks tasks, FrozenSources sources) {
        this.store=store;
        this.tasks=tasks;
        this.sources=sources;
        this.engine=new VerificationEngine(store,sources);
        this.local=new LocalPlan(sources);
    }

    @PostConstruct void register() {
        tasks.register(TASK,this::prepare);
        tasks.register(LocalPlan.TASK,this::prepare);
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
        // The engine copies origin anchors into date and evidence records. Keep reference
        // translations separate and rejoin them only for this revision's public snapshot.
        var origins=new ArrayList<Map<String,Object>>();
        var translations=new LinkedHashMap<String,String>();
        for(var origin:rows(body,"origins")) {
            var anchor=new LinkedHashMap<>(origin);
            if(anchor.containsKey("translation")) {
                String translation=required(anchor,"translation");
                if(translation.codePointCount(0,translation.length())>4000)
                    throw invalid("每段参考译文不能超过 4000 个字符，请缩短选段");
                translations.put(Integer.toString(origins.size()),translation);
                anchor.remove("translation");
            }
            origins.add(sources.resolve(project,anchor));
        }
        if (origins.isEmpty()) throw invalid("至少确认一条原文");
        String id=null;
        if (body.containsKey("previous")) id=required(resolveClaim(project,map(body,"previous")),"id");
        var data=new LinkedHashMap<>(body);
        data.put("origins",origins);
        if(!translations.isEmpty())data.put("referenceTranslations",translations);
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
        only(input,"goal","objective","claims","versions","grants","parentRunId","replacePlanId","expectedPlanRev","supplementClaims");
        String goal=required(input,"goal");
        boolean verify=goal.equals("VERIFY"), workbench=input.containsKey("objective");
        if(!workbench && (!verify || !LOCAL_ONLY.equals(input.get("grants")))) throw invalid("请填写研究目标并核对授权");
        String objective=workbench?LocalPlan.objective(input):"";
        var steps=LocalPlan.steps(goal);
        var grants=map(input,"grants");
        LocalPlan.checkGrants(goal,grants);
        var requested=rows(input,"versions");
        if(goal.equals("COMPARE") && (requested.size()<2 || requested.size()>30))
            throw invalid("多文对比需要 2–30 份明确选定的版本");
        var manifest=sources.freeze(project,requested,null);
        var refs=verify || input.containsKey("claims")?rows(input,"claims"):List.<Map<String,Object>>of();
        if(!verify && !refs.isEmpty())throw invalid("请为当前目标重新确认选文");
        var claims=verify?checkClaims(project,refs,manifest):List.<Map<String,Object>>of();
        var snapshot=new LinkedHashMap<String,Object>();
        if (input.containsKey("parentRunId")) {
            var parent=required(input,"parentRunId");
            managed(project,parent);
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
        if (snapshot.containsKey("parentRunId")) view.put("parentRunId",snapshot.get("parentRunId"));
        view.put("planRev",revision);
        view.put("expiresAt",java.time.Instant.now().plusSeconds(Math.max(1,confirmationSeconds)).toString());
        view.put("scopeId",UUID.randomUUID().toString());
        view.put("versions",manifest.versions());
        view.put("preparation",manifest.preparation());
        view.put("claims",refs);
        view.put("grants",grants);
        if(workbench){
            view.put("objective",objective);
            view.put("goal",goal);
            view.put("limits",LocalPlan.limits(grants,requested.size()));
        }
        if(input.containsKey("supplementClaims"))view.put("supplementClaims",input.get("supplementClaims"));
        int ceiling=externalCeiling(view);
        view.put("maxExternalCalls",ceiling);
        view.put("steps",steps);
        var warnings=new ArrayList<String>();
        if(ceiling>0)warnings.add("仅对指定命题的证据缺口发送对应检索词，下载授权来源的开放全文。新增版本将与全部命题核对，写稿仍需另行确认。");
        else {
            warnings.add("只查所选版本。当前采用本地关键词和原文规则，未启用向量查询、外部补查或自动写稿。");
            if(Boolean.TRUE.equals(grants.get("externalSearch"))) warnings.add(view.containsKey("supplementClaims")
                    ?"已达 100 份版本上限，跳过外部补检。":"仅记录本次补检授权。本地执行不会发送查询，也不把授权用于后续任务。");
        }
        if(!verify) warnings.add("逐篇提取原文作为候选，未核准实验条件前不做排名，不直接写入草稿。");
        if(manifest.preparation().stream().anyMatch(v->"PARTIAL".equals(v.get("status"))))
            warnings.add("存在未完整解析的版本，请补识别关键页。本次仅使用可读原文。");
        if(claims.stream().anyMatch(c->"EFFICIENCY".equals(c.get("claimType"))
                && "THEORY".equals(map(c,"conditions").get("efficiencyType"))))
            warnings.add("理论复杂度需要人工复核推导、变量定义和适用条件。实测耗时、吞吐或显存不能证明复杂度。");
        view.put("warnings",warnings);
        snapshot.put("goal",goal);
        snapshot.put("rules",verify?VerificationEngine.RULES:LocalPlan.RULES);
        snapshot.putAll(view);
        snapshot.put("fingerprints",manifest.fingerprints());
        snapshot.put("claimSnapshots",claims);
        store.put(project,PLAN,id,snapshot);
        return view;
    }

    // Legacy saved grants were explicitly described as non-executing. Only a new,
    // per-expression binding to a frozen claim can enable an external request.
    private static int externalCeiling(Map<String,Object> plan) {
        if(!plan.containsKey("supplementClaims"))return 0;
        var grants=map(plan,"grants");
        if(!Boolean.TRUE.equals(grants.get("externalSearch"))
                || !(plan.get("supplementClaims") instanceof List<?> bindings)
                || bindings.size()!=ResearchOperations.stringList(grants.get("queries")).size()
                || bindings.stream().anyMatch(id->!(id instanceof String)
                    || rows(plan,"claims").stream().noneMatch(c->id.equals(c.get("claimId")))))
            throw invalid("每条补检式须绑定本次核验中的一条命题");
        if(rows(plan,plan.containsKey("initialScopeId")?"initialVersions":"versions").size()>=100)return 0;
        return 2*(bindings.size()*ResearchOperations.stringList(grants.get("sources")).size()+5);
    }

    void revalidate(String project,Map<String,Object> plan) {
        String goal=(String)plan.getOrDefault("goal","VERIFY");
        LocalPlan.checkGrants(goal,map(plan,"grants"));
        if(!LocalPlan.steps(goal).equals(plan.get("steps")) || !Integer.valueOf(externalCeiling(plan)).equals(plan.get("maxExternalCalls")))throw stale();
        var manifest=sources.freeze(project,rows(plan,"versions"),map(plan,"fingerprints"));
        if(goal.equals("VERIFY")) checkClaims(project,rows(plan,"claims"),manifest);
    }

    private Map<String,Object> confirm(int owner,String project,Map<String,Object> input) {
        only(input,"planId","planRev","confirmed");
        if (!Boolean.TRUE.equals(input.get("confirmed"))) throw invalid("请确认核验范围");
        String id=required(input,"planId");
        var plan=store.get(project,PLAN,id);
        if (!Objects.equals(positive(input,"planRev"),plan.get("planRev"))) throw stale();
        if (plan.containsKey("receipt")) return map(plan,"receipt");
        // Only the unused preview expires. An accepted receipt remains replayable.
        if(!(plan.get("expiresAt") instanceof String expiry) || !java.time.Instant.parse(expiry).isAfter(java.time.Instant.now()))
            throw new VerificationProblem(409,"PLAN_EXPIRED","计划确认期限已过，请重新预览并核对授权");
        boolean verify="VERIFY".equals(plan.getOrDefault("goal","VERIFY"));
        if (!(verify?VerificationEngine.RULES:LocalPlan.RULES).equals(plan.get("rules"))) throw stale();
        revalidate(project,plan);
        var task=tasks.submit(project,owner,verify?TASK:LocalPlan.TASK,Map.of("planId",id,"planRev",plan.get("planRev"),"scopeId",plan.get("scopeId")));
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
        if(LocalPlan.RULES.equals(plan.get("rules"))) {
            revalidate(project,plan);
            return local.run(ctx,plan);
        }
        try {
            revalidate(project,plan);
            return engine.run(ctx,plan,()->revalidate(project,plan));
        } catch (VerificationProblem | ResponseStatusException stale) {
            throw new ResearchInputRequired("原句或文献版本已变化，请新建关联执行并确认范围");
        }
    }

    private Map<String,Object> managed(String project,String runId) {
        var t=store.get(project,"task",runId);
        if(!TaskEvents.managed(t)) throw new ResponseStatusException(NOT_FOUND);
        return t;
    }

    private Map<String,Object> confirmedPlan(String project, Map<String,Object> task) {
        var input=map(task,"input");
        var plan=store.get(project,PLAN,required(input,"planId"));
        if(!task.get("id").equals(map(plan,"receipt").get("runId"))
                || !Objects.equals(input.get("scopeId"),plan.get("scopeId"))
                || !Objects.equals(input.get("planRev"),plan.get("planRev"))) throw stale();
        return plan;
    }

    private HistoryRerun history(String project,String id) {
        var task=managed(project,id);
        return HistoryRerun.inspect(project,task,publishedPlan(project,task),sources);
    }

    public Map<String,Object> previewRerun(String project,String id,Map<String,Object> body) {
        only(body);
        return history(project,id).view();
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> rerun(int owner,String project,String id,String key,Map<String,Object> body) {
        return once(owner,project,"rerun/"+id,key,body,()->{
            only(body,"previewHash","confirmed");
            if (!Boolean.TRUE.equals(body.get("confirmed")))throw invalid("请先核对版本和范围变化");
            var source=history(project,id);
            if (!required(body,"previewHash").equals(source.view().get("previewHash")))throw stale();
            if (!Boolean.TRUE.equals(source.view().get("canRun")))throw invalid("原始条件不能直接重用，请重新选择原文和范围");
            var request=new LinkedHashMap<String,Object>();
            request.put("goal",source.view().get("goal"));
            var objective=Objects.toString(source.view().get("objective"),"");
            if (!objective.isBlank())request.put("objective",objective);
            request.put("parentRunId",id);
            request.put("grants",LOCAL_ONLY);
            request.put("versions",source.versions());
            var refs=new ArrayList<Map<String,Object>>();
            for (var input:source.questions()) {
                var claim=saveClaim(project,input);
                refs.add(Map.of("claimId",claim.get("claimId"),"claimRev",claim.get("claimRev")));
            }
            if (!refs.isEmpty())request.put("claims",refs);
            var plan=preview(project,request);
            return confirm(owner,project,Map.of("planId",plan.get("planId"),"planRev",plan.get("planRev"),"confirmed",true));
        });
    }

    public Map<String,Object> execution(String project,String id) {
        var t=managed(project,id);
        var plan=confirmedPlan(project,t);
        var out=new LinkedHashMap<String,Object>();
        for(String k:List.of("planId","planRev","parentRunId","scopeId","objective","versions","preparation",
                "grants","steps","warnings","supplementClaims","maxExternalCalls")) if(plan.containsKey(k)) out.put(k,plan.get(k));
        out.put("goal",plan.getOrDefault("goal","VERIFY"));
        out.put("runId",id);
        out.put("limits",LocalPlan.limits(map(plan,"grants"),rows(plan,"versions").size()));
        out.put("budget",t.getOrDefault("budget",LocalPlan.budget(plan)));
        out.put("attempt",tasks.attempt(t));
        out.put("events",t.getOrDefault("events",List.of()));
        out.put("lastSeq",t.getOrDefault("lastSeq",0));
        for(String k:List.of("status","step","progress","pendingId","actions","deadline","errorCode"))
            if(t.containsKey(k))out.put(k,t.get(k));
        if ("PLAN_STALE".equals(t.get("errorCode")) || "INPUT_REQUIRED".equals(t.get("errorCode"))
                || Boolean.TRUE.equals(t.get("externalPending")))
            out.put("retryable",false);
        if(TASK.equals(t.get("type"))) {
            var view=snapshot(project,id);
            for(String k:List.of("summary","decisions","missingVersionIds","scopeValid","readOnly","artifactRev",
                    "initialScopeId","initialVersions","scopeId","versions","preparation","supplement",
                    "externalCalls","screenedClaimIds","recheckedClaimIds","retainedClaimIds"))
                if(view.containsKey(k))out.put(k,view.get(k));
        } else {
            var result=map(t,"result");
            if(result.isEmpty() && "WAITING_INPUT".equals(t.get("status"))) result=map(map(t,"artifacts"),"s3");
            if(!result.isEmpty()) {
                try {
                    revalidate(project,plan);
                    out.put("result",result);
                } catch(VerificationProblem e) {
                    out.put("readOnly",true);
                    out.put("errorCode","PLAN_STALE");
                    out.put("error","原文或权限已变更，请重新确认版本。");
                }
            }
        }
        return out;
    }

    public List<Map<String,Object>> eventsAfter(String project,String id,long cursor) {
        var t=managed(project,id);
        if(cursor<0 || cursor>((Number)t.getOrDefault("lastSeq",0)).longValue())
            throw new VerificationProblem(409,"EVENT_GAP","请重新读取任务快照");
        if(!t.containsKey("events"))return List.of();
        return rows(t,"events").stream().filter(e->((Number)e.get("seq")).longValue()>cursor).toList();
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> act(int owner,String project,String id,String action,String key,Map<String,Object> body) {
        return once(owner,project,"runs/"+id+"/"+action,key,body,()->{
            synchronized(tasks) {
                var t=managed(project,id);
                if(positive(body,"attempt")!=tasks.attempt(t))
                    throw new VerificationProblem(409,"STATE_CONFLICT","该次尝试已结束，请刷新");
                boolean abandon="resume".equals(action) && "ABANDON_SUPPLEMENT".equals(body.get("decision"));
                if("resume".equals(action)) {
                    if(abandon)only(body,"attempt","pendingId","confirmed","decision","planRev");
                    else only(body,"attempt","pendingId","confirmed");
                    if(!Boolean.TRUE.equals(body.get("confirmed"))) throw invalid("请先核对待办");
                } else only(body,"attempt");
                if(!"cancel".equals(action)) {
                    var plan=confirmedPlan(project,t);
                    if(abandon && (!Objects.equals(positive(body,"planRev"),plan.get("planRev"))
                            || !VerificationEngine.RULES.equals(plan.get("rules"))
                            || !plan.containsKey("supplementClaims")))throw stale();
                    revalidate(project,plan);
                }
                Map<String,Object> updated;
                try {
                    updated=switch(action) {
                        case "resume" -> abandon ? tasks.abandonSupplement(project,id,required(body,"pendingId"))
                                : tasks.continueRun(project,id,required(body,"pendingId"));
                        case "cancel" -> tasks.cancel(project,id);
                        case "retry" -> tasks.retry(project,id);
                        default -> throw invalid("未支持的任务动作");
                    };
                } catch(IllegalArgumentException e) {
                    throw new VerificationProblem(409,"STATE_CONFLICT","任务正在切换状态，请刷新后重试");
                }
                return Map.of("runId",id,"status",updated.get("status"),"attempt",tasks.attempt(updated));
            }
        });
    }

    private Map<String,Object> task(String project,String runId) {
        var task=store.get(project,"task",runId);
        if (!TASK.equals(task.get("type"))) throw new ResponseStatusException(NOT_FOUND);
        return task;
    }

    private Map<String,Object> publishedPlan(String project,Map<String,Object> task) {
        var initial=confirmedPlan(project,task);
        var result=map(task,"result");
        if(!result.containsKey("expandedPlanId"))return initial;
        var expanded=store.get(project,PLAN,required(result,"expandedPlanId"));
        if(!Objects.equals(initial.get("scopeId"),expanded.get("initialScopeId"))
                || !Objects.equals(initial.get("id"),expanded.get("planId"))
                || !Objects.equals(result.get("scopeId"),expanded.get("scopeId"))
                || !Objects.equals(task.get("id"),map(expanded,"receipt").get("runId")))throw stale();
        return expanded;
    }

    public Map<String,Object> evidence(String project,String id) {
        var record=store.get(project,VerificationEngine.EVIDENCE,id);
        var payload=map(record,"payload");
        var task=task(project,required(record,"runId"));
        String scope=required(payload,"scopeId");
        if(!id.equals(payload.get("evidenceId")))throw new ResponseStatusException(NOT_FOUND);
        boolean original=scope.equals(map(task,"input").get("scopeId"));
        var plan=original?confirmedPlan(project,task):publishedPlan(project,task);
        if(!scope.equals(plan.get("scopeId")) || !VerificationEngine.readableRules(plan.get("rules")))
            throw new ResponseStatusException(NOT_FOUND);
        var initial=store.find(project,"verification_review",VerificationEngine.reviewKey(
                scope,original?"INITIAL":"FINAL",required(plan,"rules"),VerificationEngine.reviewRevision(task)));
        if(initial==null)throw new ResponseStatusException(NOT_FOUND);
        var decision=rows(initial,"decisions").stream()
                .filter(d->ResearchOperations.stringList(d.get("evidenceIds")).contains(id))
                .findFirst().orElseThrow(()->new ResponseStatusException(NOT_FOUND));
        try {
            return VerificationEngine.checkedExcerpt(record,sources,required(task,"id"),scope,required(decision,"claimId"),id);
        } catch(VerificationProblem invalid) {
            throw new ResponseStatusException(NOT_FOUND);
        }
    }

    public Map<String,Object> snapshot(String project,String runId) {
        var task=task(project,runId);
        var plan=publishedPlan(project,task);
        var view=new LinkedHashMap<String,Object>();
        for (String field:List.of("planId","planRev","scopeId","parentRunId","versions","preparation","claims","grants","warnings"))
            if (plan.containsKey(field)) view.put(field,plan.get(field));
        view.put("runId",runId);
        view.put("status",task.get("status"));
        view.put("stage",map(task,"result").getOrDefault("stage","PREPARE"));
        view.put("attempt",tasks.verificationAttempt(task));
        view.put("lastSeq",task.getOrDefault("lastSeq",0));
        view.put("externalCalls",map(task,"budget").getOrDefault("requests",0));
        if(task.containsKey("supplement"))view.put("supplement",task.get("supplement"));
        for(String k:List.of("initialScopeId","initialVersions","supplementClaims"))
            if(plan.containsKey(k))view.put(k,plan.get(k));
        for(String k:List.of("screenedClaimIds","recheckedClaimIds","retainedClaimIds","supplement"))
            if(map(task,"result").containsKey(k))view.put(k,map(task,"result").get(k));
        view.put("decisions",List.of());
        view.put("batches",map(task,"result").getOrDefault("batches",List.of()));
        view.put("origins",rows(plan,"claimSnapshots").stream().map(VerificationScopes::publicClaim).toList());
        if ("WAITING_INPUT".equals(task.get("status"))) view.put("waitingFor",task.get("step"));
        if(VerificationEngine.RULES.equals(plan.get("rules"))){
            boolean expired="INPUT_REQUIRED".equals(task.get("errorCode"));
            boolean valid=!expired && !"WAITING_INPUT".equals(task.get("status"));
            if(expired)view.put("readOnly",true);
            if (VerificationEngine.published(task)) {
                try { revalidate(project,plan); }
                catch (VerificationProblem | ResponseStatusException stale) { valid=false; }
                catch (org.springframework.dao.TransientDataAccessException unavailable) {
                    // Only this view may fall back to a published review. Execution,
                    // publication and adoption still require successful validation.
                    valid=false;
                    view.put("readOnly",true);
                    view.put("scopeValidationReason","REVALIDATION_UNAVAILABLE");
                    view.put("scopeValidationMessage","暂时无法复查冻结范围，仅展示历史结果，当前不可采用。请稍后刷新重试。");
                }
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
        var translations=map(frozen,"referenceTranslations");
        var origins=new ArrayList<Map<String,Object>>();
        for(var source:rows(frozen,"origins")) {
            var location=new LinkedHashMap<String,Object>();
            for (String field:List.of("versionId","parseRev","blockId","page","start","end","quote"))
                if (source.containsKey(field)) location.put(field,source.get(field));
            if(translations.get(Integer.toString(origins.size())) instanceof String translation)
                location.put("translation",translation);
            origins.add(location);
        }
        view.put("origins",origins);
        return view;
    }
}
