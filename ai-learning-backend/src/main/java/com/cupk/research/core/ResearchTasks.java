package com.cupk.research.core;

import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiFunction;

@Service
public class ResearchTasks {
    private final ResearchStore store;
    private final ResearchAuth auth;
    private final Map<String,BiFunction<TaskContext,Map<String,Object>,Map<String,Object>>> handlers = new ConcurrentHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final String workerId = UUID.randomUUID().toString();
    private boolean restored;

    public ResearchTasks(ResearchStore store, ResearchAuth auth) { this.store = store; this.auth = auth; }

    public void register(String type, BiFunction<TaskContext,Map<String,Object>,Map<String,Object>> action) { handlers.put(type, action); }

    public Map<String,Object> submit(String project, int owner, String type, Map<String,Object> input,
                                    BiFunction<TaskContext,Map<String,Object>,Map<String,Object>> action) {
        register(type, action); return submit(project, owner, type, input);
    }

    public synchronized Map<String,Object> submit(String project, int owner, String type, Map<String,Object> input) {
        store.requireProject(project, owner); auth.requireActive(owner);
        if (!handlers.containsKey(type)) throw new IllegalArgumentException("Unsupported task type");
        for (var task : store.list(project, "task")) {
            if (Objects.equals(task.get("type"), type) && Objects.equals(task.get("input"), input)
                    && Set.of("QUEUED", "RUNNING").contains(task.get("status"))) return task;
        }
        String id=UUID.randomUUID().toString();
        var task=new LinkedHashMap<String,Object>(Map.of("id",id,"type",type,"ownerId",owner,"status","QUEUED",
                "step","等待处理","progress",0,"input",input,"attempts",0));
        if (TaskEvents.managed(task)) {
            task.put("attempt",1);
            TaskEvents.transition(task);
        }
        return store.put(project,"task",id,task);
    }

    public int attempt(Map<String,Object> task) { return TaskEvents.attempt(task); }

    public int verificationAttempt(Map<String,Object> task) { return TaskEvents.verificationAttempt(task); }

    private static Instant deadline(Map<String,Object> task, String field) {
        return task.containsKey(field) ? Instant.parse(task.get(field).toString()) : Instant.EPOCH;
    }

    private Map<String,Object> save(Map<String,Object> task) {
        return store.put(task.get("projectId").toString(),"task",task.get("id").toString(),task);
    }

    private Map<String,Object> transition(Map<String,Object> task, String status, String detail) {
        task.put("status",status);
        task.put("step",detail);
        AnswerJournal.terminal(task);
        if(TaskEvents.managed(task)) TaskEvents.transition(task);
        return save(task);
    }

    private Map<String,Object> requeue(Map<String,Object> task, String reason) {
        var managed=TaskEvents.managed(task);
        if(managed) task.put("attempt",attempt(task)+1);
        if("translate".equals(task.get("type")))task.remove("result");
        if("ask".equals(task.get("type"))){
            task.remove("result");
            task.remove(AnswerJournal.KEY);
            task.remove("firstDeltaMs");
            task.remove("streamMode");
        }
        task.remove("error");
        task.remove("errorCode");
        task.put("progress",0);
        return transition(task,"QUEUED",reason);
    }

    private Map<String,Object> expire(Map<String,Object> task) {
        task.put("errorCode","INPUT_REQUIRED");
        if(ResearchOperations.map(task,"result").isEmpty() && TaskEvents.PLAN.equals(task.get("type"))) {
            var outline=ResearchOperations.map(ResearchOperations.map(task,"artifacts"),"s3");
            if("OUTLINE".equals(outline.get("kind")) && outline.get("hits") instanceof Number hits && hits.intValue()>0)
                task.put("result",outline);
        }
        boolean usable=!ResearchOperations.map(task,"result").isEmpty() || VerificationEngine.hasUsableInitial(store,task);
        return transition(task, usable?"PARTIAL":"FAILED","等待确认已超时，请复查已保存的结果");
    }

    /** Renew only leases belonging to this executor. A fresh instance must not steal a live attempt. */
    private void supervise(Map<String,Object> task, Instant now) {
        if (!TaskEvents.managed(task)) {
            if (!restored && "RUNNING".equals(task.get("status"))) transition(task,"QUEUED","服务恢复，等待续跑");
            return;
        }
        if ("WAITING_INPUT".equals(task.get("status"))) {
            if (!task.containsKey("deadline")) {
                TaskEvents.transition(task);
                save(task);
            } else if (!deadline(task,"deadline").isAfter(now)) expire(task);
        } else if ("RUNNING".equals(task.get("status"))) {
            var until=task.containsKey("leaseUntil")?deadline(task,"leaseUntil"):
                    deadline(task,"updatedAt").plusSeconds(30);
            if (workerId.equals(task.get("leaseOwner")) && active.contains(task.get("id"))) {
                if (!until.isAfter(now.plusSeconds(20))) {
                    task.put("leaseUntil",now.plusSeconds(30).toString());
                    save(task);
                }
            } else if (!until.isAfter(now)) {
                if (Boolean.TRUE.equals(task.get("externalPending")))
                    transition(task,"WAITING_INPUT","上次外部操作结果未知，请先核对，系统不会自动重发");
                else requeue(task,"服务恢复，复核同一范围的已完成步骤");
            }
        }
    }

    @Scheduled(fixedDelay = 1000) public synchronized void dispatch() {
        Map<String,Object> next=null;
        var now=Instant.now();
        for (var task : store.all("task")) {
            boolean queued="QUEUED".equals(task.get("status"));
            try {
                supervise(task,now);
            } catch (ResponseStatusException conflict) {
                if (conflict.getStatusCode().value()==409) continue;
                throw conflict;
            }
            if (next==null && "QUEUED".equals(task.get("status")) && handlers.containsKey(task.get("type").toString()))
                next=queued ? task : store.get(task.get("projectId").toString(),"task",task.get("id").toString());
        }
        restored=true;
        if (next==null || !active.isEmpty()) return;
        var item=next;
        active.add(item.get("id").toString());
        worker.submit(() -> execute(item));
    }

    private synchronized boolean begin(TaskContext ctx, Map<String,Object> initial) {
        var task=store.get(ctx.project,"task",ctx.task);
        if (!"QUEUED".equals(task.get("status")) || !Objects.equals(task.get("revision"),initial.get("revision")))return false;
        if (TaskEvents.managed(task)) {
            task.put("attempt",ctx.attempt);
            task.put("leaseOwner",workerId);
            task.put("leaseUntil",Instant.now().plusSeconds(30).toString());
        }
        // Verification review revisions count only actual starts, never queue entries.
        task.put("attempts",((Number) task.get("attempts")).intValue()+1);
        AnswerJournal.start(task);
        transition(task,"RUNNING","开始处理");
        return true;
    }

    @SuppressWarnings("unchecked") private void execute(Map<String,Object> initial) {
        String project = initial.get("projectId").toString(), id = initial.get("id").toString();
        int owner = ((Number) initial.get("ownerId")).intValue();
        var context = new TaskContext(project, owner, id, attempt(initial),TaskEvents.managed(initial));
        try {
            if (!begin(context,initial)) return;
            store.beginWork(context::cancelled);
            try {
                context.checkpoint("开始处理", 1);
                var result = handlers.get(initial.get("type").toString()).apply(context, (Map<String,Object>) initial.get("input"));
                if ("ask".equals(initial.get("type")) && "FAILED".equals(result.get("status"))) {
                    String message=Objects.toString(result.get("answer"),"回答生成失败，请重试。");
                    finish(context,"FAILED",message,Map.of("error",message,"result",result));
                    return;
                }
                String status = "PARTIAL".equals(result.get("status")) ? "PARTIAL" : "SUCCEEDED";
                if ("translate".equals(initial.get("type")) && "PARTIAL".equals(status)) {
                    if (!result.containsKey("fileRef") && result.get("data") instanceof Map<?,?> data
                            && data.get("completedSegments") instanceof Number done
                            && data.get("totalSegments") instanceof Number total && total.longValue()>0) {
                        int progress=(int)Math.min(99,100L*done.longValue()/total.longValue());
                        finish(context,status,"部分段落未通过核对，未生成译文文件，可重试",Map.of("progress",progress,"result",result));
                    } else if (requiresTranslationReview(result)) {
                        var data=(Map<?,?>)result.get("data");
                        boolean missing=data.get("failedPages") instanceof Number pages && pages.intValue()>0;
                        String detail=(missing?"原文有缺页，":"")+"译稿已保存，"+data.get("reviewSegments")+" 段保留原文待复核";
                        finish(context,status,detail,Map.of("progress",100,"result",result));
                    } else {
                        finish(context,status,"原文解析不完整，仅生成部分译文",Map.of("progress",100,"result",result));
                    }
                    return;
                }
                finish(context,status,"处理完成",Map.of("progress",100,"result",result));
            } catch (CancellationException ignored) {
                finish(context,"CANCELLED","已取消",Map.of());
            } catch (ResearchInputRequired missing) {
                finish(context,"WAITING_INPUT",context.managed?TaskEvents.safeDetail(missing.getMessage()):missing.getMessage(),Map.of());
            } catch (VerificationProblem problem) {
                String message = "PLAN_STALE".equals(problem.code()) ? "版本已变更，请重新预览计划" : "任务校验未通过";
                finish(context,"FAILED",message,Map.of("error",message,"errorCode",problem.code()));
            } catch (Exception failure) {
                String message=context.managed ? "处理失败，请核对任务范围和已完成步骤后重试" :
                        Objects.toString(failure.getMessage(),failure.getClass().getSimpleName());
                finish(context,"FAILED","处理失败，可重试",Map.of("error",message.substring(0,Math.min(400,message.length()))));
            }
        } finally { store.endWork(); active.remove(id); }
    }

    private synchronized void finish(TaskContext context, String status, String detail, Map<String,Object> changes) {
        var task=store.get(context.project,"task",context.task);
        if (!context.owns(task)) return;
        task.putAll(changes);
        transition(task,status,detail);
    }

    public synchronized Map<String,Object> update(String project, String id, Map<String,Object> changes) {
        var task=store.get(project,"task",id);
        if ((TaskEvents.managed(task) || "ask".equals(task.get("type"))) && "CANCELLED".equals(task.get("status"))) return task;
        task.putAll(changes);
        if(TaskEvents.managed(task) && changes.containsKey("status")) TaskEvents.transition(task);
        return save(task);
    }

    private static VerificationProblem conflict() {
        return new VerificationProblem(409,"STATE_CONFLICT","任务状态已变化，请刷新后重试");
    }

    public synchronized Map<String,Object> cancel(String project, String id) {
        var task=store.get(project,"task",id);
        if (!Set.of("QUEUED", "RUNNING", "WAITING_INPUT").contains(task.get("status"))) {
            if(TaskEvents.managed(task)) {
                if("CANCELLED".equals(task.get("status"))) return task;
                throw conflict();
            }
            throw new IllegalArgumentException("该任务已经结束");
        }
        if (VerificationScopes.TASK.equals(task.get("type")) && "QUEUED".equals(task.get("status"))
                && ((Number)task.get("attempts")).intValue()==0) task.put("firstConfirmationCancelled",true);
        return transition(task,"CANCELLED","已取消");
    }

    private static boolean requiresTranslationReview(Object output) {
        return output instanceof Map<?,?> result && result.containsKey("fileRef")
                && result.get("data") instanceof Map<?,?> data && Boolean.TRUE.equals(data.get("reviewRequired"))
                && data.get("reviewSegments") instanceof Number n && n.intValue()>0;
    }

    public synchronized Map<String,Object> retry(String project, String id) {
        var task = store.get(project, "task", id);
        if("translate".equals(task.get("type")) && "PARTIAL".equals(task.get("status"))
                && requiresTranslationReview(task.get("result")))
            throw new IllegalArgumentException("已有待核对的译稿，请先对照原件；如需修正解析，请从新修订发起翻译");
        if (!Set.of("FAILED", "PARTIAL", "CANCELLED").contains(task.get("status"))
                || "PLAN_STALE".equals(task.get("errorCode"))
                || TaskEvents.managed(task) && "INPUT_REQUIRED".equals(task.get("errorCode"))
                || Boolean.TRUE.equals(task.get("externalPending"))) {
            if(TaskEvents.managed(task)) throw conflict();
            throw new IllegalArgumentException("只能重试失败、部分完成或取消的任务");
        }
        if (active.contains(id)) throw new IllegalArgumentException("上次执行正在停止，请稍后重试");
        return requeue(task,"等待续跑");
    }

    synchronized Map<String,Object> abandonSupplement(String project,String id,String pendingId) {
        var task=store.get(project,"task",id);
        if(active.contains(id) || !"WAITING_INPUT".equals(task.get("status"))
                || !TaskEvents.awaitingSupplement(task) || !pendingId.equals(task.get("pendingId"))
                || !ResearchOperations.stringList(task.get("actions")).contains("ABANDON_SUPPLEMENT")
                || !deadline(task,"deadline").isAfter(Instant.now()))throw conflict();
        var budget=new LinkedHashMap<>(ResearchOperations.map(task,"budget"));
        budget.put("closed",true);
        var record=new LinkedHashMap<>(ResearchOperations.map(task,"supplement"));
        record.put("budget",budget);
        record.put("reason","ABANDONED");
        record.put("unconfirmedOutcome",true);
        record.put("abandonedAt",Instant.now().toString());
        task.put("budget",budget);
        task.put("supplement",record);
        task.remove("externalPending");
        return requeue(task,"已放弃补查，将按原有范围终检，不重发请求");
    }

    public synchronized Map<String,Object> continueRun(String project, String id, String pendingId) {
        var task=store.get(project,"task",id);
        if (!TaskEvents.PLAN.equals(task.get("type")) || !"WAITING_INPUT".equals(task.get("status"))
                || pendingId==null || !pendingId.equals(task.get("pendingId"))
                || Boolean.TRUE.equals(task.get("externalPending"))
                || !deadline(task,"deadline").isAfter(Instant.now())) throw conflict();
        task.put("approvedPendingId",pendingId);
        return requeue(task,"已确认待办，继续执行原计划");
    }

    public synchronized Map<String,Object> resume(String project, String id, Map<String,Object> input) {
        if (active.contains(id)) throw new IllegalArgumentException("上次执行正在停止，请稍后继续");
        var task = store.get(project, "task", id);
        if (!"WAITING_INPUT".equals(task.get("status"))) throw new IllegalArgumentException("该任务当前未等待补充输入");
        if (TaskEvents.managed(task) || "future".equals(task.get("type"))
                || ResearchOperations.stringList(task.get("plan")).contains("future")
                || ResearchOperations.stringList(ResearchOperations.map(task,"input").get("steps")).contains("future"))
            throw VerificationProblem.stale();
        if (VerificationScopes.isVerification(input) || VerificationScopes.isVerification(ResearchOperations.map(task,"input")))
            throw VerificationProblem.invalid("请先预览核验范围");
        if (task.containsKey("outputs")) task.put("previousOutputs", task.get("outputs"));
        task.remove("outputs"); task.remove("plan"); task.remove("error"); task.remove("result"); task.remove("resolvedSourceVersions");
        task.put("input", new LinkedHashMap<>(input)); task.put("status", "QUEUED"); task.put("step", "已确认新范围，等待继续");
        return store.put(project, "task", id, task);
    }

    @PreDestroy public void close() { worker.shutdownNow(); }

    public final class TaskContext {
        private final String project, task;
        private final int owner, attempt;
        private final boolean managed;
        private final Map<String,Instant> starts = new HashMap<>();
        TaskContext(String project, int owner, String task, int attempt, boolean managed) {
            this.project = project;
            this.owner = owner;
            this.task = task;
            this.attempt=attempt;
            this.managed=managed;
        }
        public String projectId() { return project; }
        public int ownerId() { return owner; }
        public String taskId() { return task; }
        public int attempt() { return attempt; }

        private boolean owns(Map<String,Object> saved) {
            return "RUNNING".equals(saved.get("status")) && (!managed ||
                    (workerId.equals(saved.get("leaseOwner")) && attempt==TaskEvents.attempt(saved)));
        }

        public boolean cancelled() {
            return Thread.currentThread().isInterrupted() || !owns(store.get(project,"task",task));
        }

        public Map<String,Object> current() {
            var saved=store.get(project,"task",task);
            if(Thread.currentThread().isInterrupted() || !owns(saved)) throw new CancellationException();
            auth.requireActive(owner);
            store.requireProject(project,owner);
            return saved;
        }

        public boolean streamsAnswers() { return "ask".equals(current().get("type")); }

        public void answerFrame(String type,String text,int generation) {
            synchronized (ResearchTasks.this) {
                var saved=current();
                AnswerJournal.append(saved,type,text,generation);
                save(saved);
            }
        }

        private void progress(Map<String,Object> saved,String detail,int progress) {
            saved.put("step",managed?TaskEvents.safeDetail(detail):detail);
            saved.put("progress",Math.min(99,Math.max(0,progress)));
        }

        public void checkpoint(String step, int progress) {
            synchronized(ResearchTasks.this) {
                var saved=current();
                progress(saved,step,progress);
                save(saved);
            }
        }

        public void step(String stepId, String detail, String status, int progress) {
            step(stepId,detail,status,progress,Map.of());
        }

        private void recordStep(Map<String,Object> saved,String stepId,String detail,String status,
                                int progress,Map<String,Object> facts) {
            progress(saved,detail,progress);
            var audit=new LinkedHashMap<>(facts);
            if("RUNNING".equals(status)) starts.put(stepId,Instant.now());
            else if(starts.containsKey(stepId))
                audit.putIfAbsent("elapsedMs",java.time.Duration.between(starts.remove(stepId), Instant.now()).toMillis());
            TaskEvents.step(saved,stepId,status,audit);
            save(saved);
        }

        public void step(String stepId, String detail, String status, int progress, Map<String,Object> facts) {
            synchronized(ResearchTasks.this) {
                recordStep(current(),stepId,detail,status,progress,facts);
            }
        }

        /** Persist a request reservation or receipt only while this attempt still owns the run. */
        public void updateSupplement(java.util.function.Consumer<Map<String,Object>> action) {
            synchronized(ResearchTasks.this) {
                var saved=current();
                action.accept(saved);
                save(saved);
            }
        }

        public void decision(String stepId,Map<String,Object> facts) {
            synchronized(ResearchTasks.this) {
                var saved=current();
                TaskEvents.append(saved,"DECISION",stepId,TaskEvents.facts(facts));
                save(saved);
            }
        }

        /** A step receipt, its output and run-scoped budget share a single optimistic write. */
        public void saveStep(String stepId,String detail,int progress,
                             Map<String,Object> artifact,Map<String,Object> budget) {
            synchronized(ResearchTasks.this) {
                var saved=current();
                var outputs=new LinkedHashMap<>(ResearchOperations.map(saved,"artifacts"));
                String output=VerificationProblem.required(artifact,"id");
                if(outputs.containsKey(stepId)) {
                    if (!output.equals(ResearchOperations.map(outputs,stepId).get("id"))) throw conflict();
                    return;
                }
                outputs.put(stepId,artifact);
                saved.put("artifacts",outputs);
                saved.put("budget",budget);
                var facts=new LinkedHashMap<String,Object>();
                facts.put("outputIds",List.of(output));
                facts.put("hits",artifact.getOrDefault("hits",0));
                if (artifact.containsKey("elapsedMs")) facts.put("elapsedMs",artifact.get("elapsedMs"));
                var scopeId=ResearchOperations.map(saved,"input").get("scopeId");
                facts.put("inputIds",artifact.getOrDefault("inputIds",scopeId==null?List.of():List.of(scopeId)));
                recordStep(saved,stepId,detail,"SUCCEEDED",progress,facts);
            }
        }
    }
}
