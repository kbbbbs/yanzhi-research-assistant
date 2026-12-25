package com.cupk.research.core;

import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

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
        return store.put(project, "task", null, Map.of("type", type, "ownerId", owner, "status", "QUEUED", "step", "等待处理", "progress", 0, "input", input, "attempts", 0));
    }

    @Scheduled(fixedDelay = 1000) public synchronized void dispatch() {
        if (!restored) {
            for (var task : store.all("task")) if ("RUNNING".equals(task.get("status"))) {
                task.put("status", "QUEUED"); task.put("step", "服务恢复，等待续跑");
                store.put(task.get("projectId").toString(), "task", task.get("id").toString(), task);
            }
            restored = true;
        }
        if (!active.isEmpty()) return;
        for (var task : store.all("task")) {
            String id = task.get("id").toString();
            if (!"QUEUED".equals(task.get("status")) || !handlers.containsKey(task.get("type").toString())) continue;
            active.add(id); worker.submit(() -> execute(task)); break;
        }
    }

    @SuppressWarnings("unchecked") private void execute(Map<String,Object> initial) {
        String project = initial.get("projectId").toString(), id = initial.get("id").toString();
        int owner = ((Number) initial.get("ownerId")).intValue();
        var context = new TaskContext(project, owner, id);
        try {
            auth.requireActive(owner); store.requireProject(project, owner);
            if (!begin(project, id, initial)) return;
            store.beginWork(context::cancelled);
            context.checkpoint("开始处理", 1);
            var result = handlers.get(initial.get("type").toString()).apply(context, (Map<String,Object>) initial.get("input"));
            finish(project, id, result);
        } catch (CancellationException ignored) {
            update(project, id, Map.of("status", "CANCELLED", "step", "已取消"));
        } catch (ResearchInputRequired missing) {
            update(project, id, Map.of("status", "WAITING_INPUT", "step", missing.getMessage()));
        } catch (Exception failure) {
            if (context.cancelled()) { update(project, id, Map.of("status", "CANCELLED", "step", "已取消")); return; }
            String message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            update(project, id, Map.of("status", "FAILED", "step", "处理失败，可重试", "error", message.substring(0, Math.min(400, message.length()))));
        } finally { store.endWork(); active.remove(id); }
    }

    private synchronized void finish(String project, String id, Map<String,Object> result) {
        if ("CANCELLED".equals(store.get(project, "task", id).get("status"))) return;
        String status = "PARTIAL".equals(result.get("status")) ? "PARTIAL" : "SUCCEEDED";
        update(project, id, Map.of("status", status, "progress", 100, "step", "处理完成", "result", result));
    }

    private synchronized boolean begin(String project, String id, Map<String,Object> initial) {
        if (!"QUEUED".equals(store.get(project, "task", id).get("status"))) return false;
        update(project, id, Map.of("status", "RUNNING", "attempts", ((Number) initial.get("attempts")).intValue() + 1));
        return true;
    }

    public synchronized Map<String,Object> update(String project, String id, Map<String,Object> changes) {
        var task=store.get(project,"task",id);
        String next=Objects.toString(changes.get("status"),"");
        if(VerificationScopes.TASK.equals(task.get("type"))) {
            if("CANCELLED".equals(task.get("status")))return task;
            if(Set.of("FAILED","WAITING_INPUT","CANCELLED").contains(next)){
                var events=new ArrayList<Object>();
                if(task.get("timeline") instanceof List<?> previous)events.addAll(previous);
                int attempt=Math.max(1,((Number)task.get("attempts")).intValue());
                long finished=events.stream().filter(e->e instanceof Map<?,?> m
                        && Objects.equals(m.get("attempt"),attempt)
                        && ("SUCCEEDED".equals(m.get("status")) || "SKIPPED".equals(m.get("status")))).count();
                events.add(Map.of("stepId","s"+Math.min(finished+1,6),"detail",changes.getOrDefault("step","执行中断"),
                        "status",next,"attempt",attempt,"seq",events.size()+1,"time",java.time.Instant.now().toString()));
                task.put("timeline",events);
            }
        }
        task.putAll(changes);
        return store.put(project,"task",id,task);
    }

    public synchronized Map<String,Object> cancel(String project, String id) {
        if (!Set.of("QUEUED", "RUNNING", "WAITING_INPUT").contains(store.get(project, "task", id).get("status")))
            throw new IllegalArgumentException("该任务已经结束");
        return update(project, id, Map.of("status", "CANCELLED", "step", "正在取消"));
    }

    public synchronized Map<String,Object> retry(String project, String id) {
        if (active.contains(id)) throw new IllegalArgumentException("上次执行正在停止，请稍后重试");
        var task = store.get(project, "task", id);
        if (!Set.of("FAILED", "PARTIAL", "CANCELLED").contains(task.get("status"))) throw new IllegalArgumentException("只能重试失败、部分完成或取消的任务");
        if (VerificationScopes.TASK.equals(task.get("type")) && ((Number)task.get("attempts")).intValue()==0)
            task.put("attempts",1); // A queued cancellation still consumed the first confirmed attempt.
        task.remove("error"); task.put("status", "QUEUED"); task.put("step", "等待续跑");
        return store.put(project, "task", id, task);
    }

    public synchronized Map<String,Object> resume(String project, String id, Map<String,Object> input) {
        if (active.contains(id)) throw new IllegalArgumentException("上次执行正在停止，请稍后继续");
        var task = store.get(project, "task", id);
        if (!"WAITING_INPUT".equals(task.get("status"))) throw new IllegalArgumentException("该任务当前未等待补充输入");
        if (VerificationScopes.TASK.equals(task.get("type")) || "future".equals(task.get("type"))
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
        private final int owner;
        TaskContext(String project, int owner, String task) { this.project = project; this.owner = owner; this.task = task; }
        public String projectId() { return project; }
        public int ownerId() { return owner; }
        public String taskId() { return task; }
        public boolean cancelled() { return Thread.currentThread().isInterrupted() || "CANCELLED".equals(store.get(project, "task", task).get("status")); }
        public void step(String stepId, String detail, String status, int progress) {
            synchronized(ResearchTasks.this) {
                checkpoint(detail,progress);
                var current=store.get(project,"task",task);
                var events=new ArrayList<Object>();
                if(current.get("timeline") instanceof List<?> previous) events.addAll(previous);
                events.add(Map.of("stepId",stepId,"detail",detail,"status",status,
                        "attempt",current.get("attempts"),"seq",events.size()+1,"time",java.time.Instant.now().toString()));
                update(project,task,Map.of("timeline",events));
            }
        }
        public void checkpoint(String step, int progress) {
            if (cancelled()) throw new CancellationException();
            auth.requireActive(owner); store.requireProject(project, owner);
            update(project, task, Map.of("step", step, "progress", Math.min(99, Math.max(0, progress))));
        }
    }
}
