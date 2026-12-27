package com.cupk.research.core;

import java.time.Instant;
import java.util.*;

/** An execution and its replayable events are written in the same versioned task record. */
final class TaskEvents {
    private TaskEvents() {}
    static final String PLAN = "agent_plan";
    private static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "CANCELLED", "PARTIAL");
    private static final Set<String> IDENTIFIERS = Set.of("inputIds", "outputIds", "claimIds", "versionIds");

    static boolean managed(Map<String,Object> task) {
        return PLAN.equals(task.get("type")) || VerificationScopes.TASK.equals(task.get("type"));
    }

    static boolean awaitingSupplement(Map<String,Object> task) {
        return VerificationScopes.TASK.equals(task.get("type"))
                && Boolean.TRUE.equals(task.get("externalPending"))
                && "IN_PROGRESS".equals(ResearchOperations.map(task,"supplement").get("reason"))
                && ResearchOperations.map(task,"budget").get("requests") instanceof Number n && n.intValue()>0;
    }

    static int attempt(Map<String,Object> task) {
        // A request needs a distinct identity even if cancelled before a worker starts.
        if (task.get("attempt") instanceof Number request) return request.intValue();
        int started=((Number)task.getOrDefault("attempts",0)).intValue();
        return "QUEUED".equals(task.get("status")) ? started+1 : Math.max(1,started);
    }

    /** Legacy verification reserves number 1 on confirmation. Queued retries have no execution number. */
    static int verificationAttempt(Map<String,Object> task) {
        int started=((Number)task.getOrDefault("attempts",0)).intValue();
        return Math.max(1,started+(Boolean.TRUE.equals(task.get("firstConfirmationCancelled"))?1:0));
    }

    // Event parameters are structural metadata, never raw requests, chunks or model responses.
    static Map<String,Object> facts(Map<String,Object> input) {
        var out=new LinkedHashMap<String,Object>();
        for (var key : IDENTIFIERS) {
            if (input.get(key) instanceof List<?> ids)
                out.put(key, ids.stream().filter(TaskEvents::identifier).limit(100).toList());
        }
        for (var key : List.of("hits","elapsedMs","reusedFrom","checkedCount","totalCount","remaining","attempted"))
            if (input.get(key) instanceof Number n && n.longValue()>=0) out.put(key, n);
        for (var key : List.of("claimId","scopeId","branch","tool","artifactId","reason","reusedFrom"))
            if (identifier(input.get(key))) out.put(key,input.get(key));
        return out;
    }

    private static boolean identifier(Object value) {
        return value instanceof String id && id.matches("[a-zA-Z0-9_.:-]{1,128}") && !id.startsWith("sk-");
    }

    static String safeDetail(String value) {
        if(value == null || value.isBlank() || value.length()>300
                || value.matches("(?is).*(https?://|[a-z]:[\\\\/]|bearer |sk-|api[_-]?key|password|token|secret|[\\r\\n]).*"))
            return "请查看任务状态与已保存的步骤";
        return value;
    }

    private static List<Object> copy(Map<String,Object> task, String key) {
        return task.get(key) instanceof List<?> rows ? new ArrayList<>(rows) : new ArrayList<>();
    }

    static void append(Map<String,Object> task, String type, String stepId, Map<String,Object> payload) {
        var events=copy(task,"events");
        int seq=events.size()+1;
        var event=new LinkedHashMap<String,Object>();
        event.put("runId",task.get("id"));
        event.put("seq",seq);
        event.put("time",Instant.now().toString());
        event.put("attempt",attempt(task));
        event.put("type",type);
        if(stepId!=null) event.put("stepId",stepId);
        event.put("payload",payload);
        events.add(event);
        task.put("events",events);
        task.put("lastSeq",seq);
    }

    static void step(Map<String,Object> task, String stepId, String status, Map<String,Object> facts) {
        var timeline=copy(task,"timeline");
        var payload=facts(facts);
        payload.put("status",status);
        payload.put("detail",task.get("step"));
        payload.put("progress",task.get("progress"));
        var item=new LinkedHashMap<>(payload);
        item.put("time",Instant.now().toString());
        item.put("stepId",stepId);
        item.put("attempt",VerificationScopes.TASK.equals(task.get("type"))?verificationAttempt(task):attempt(task));
        item.put("seq",timeline.size()+1);
        timeline.add(item);
        task.put("timeline",timeline);
        if (managed(task)) {
            append(task,"STEP",stepId,payload);
            if ("SKIPPED".equals(status)) append(task,"DECISION",stepId,payload);
        }
    }

    private static void interrupted(Map<String,Object> task, String status) {
        if (VerificationScopes.TASK.equals(task.get("type")) && task.containsKey("leaseOwner")) {
            int attempt=verificationAttempt(task);
            long finished=copy(task,"timeline").stream().filter(e->e instanceof Map<?,?> m
                    && Objects.equals(m.get("attempt"),attempt)
                    && ("SUCCEEDED".equals(m.get("status")) || "SKIPPED".equals(m.get("status")))).count();
            step(task,"s"+Math.min(finished+1,6),status,Map.of());
        }
    }

    static void transition(Map<String,Object> task) {
        String status=task.get("status").toString();
        var payload=new LinkedHashMap<String,Object>();
        payload.put("status",status);
        payload.put("detail",task.get("step"));
        payload.put("progress",task.get("progress"));
        if ("WAITING_INPUT".equals(status)) {
            interrupted(task,status);
            task.remove("approvedPendingId");
            task.put("pendingId",UUID.randomUUID().toString());
            task.put("deadline",Instant.now().plusSeconds(86400).toString());
            String next=Boolean.TRUE.equals(task.get("externalPending"))?"REVIEW":
                    PLAN.equals(task.get("type"))?"CONFIRM":"REPLAN";
            task.put("actions", awaitingSupplement(task) ? List.of("REVIEW","ABANDON_SUPPLEMENT","CANCEL")
                    : List.of(next,"CANCEL"));
            task.put("entry", PLAN.equals(task.get("type"))?"P12":"P09");
            for (String key : List.of("pendingId","deadline","actions","entry"))
                payload.put(key,task.get(key));
            append(task,"INPUT_REQUIRED",null,payload);
        } else if (TERMINAL.contains(status)) {
            if ("FAILED".equals(status) || "CANCELLED".equals(status)) interrupted(task,status);
            if (task.containsKey("errorCode")) payload.put("reason",task.get("errorCode"));
            if (("SUCCEEDED".equals(status)||"PARTIAL".equals(status)) && task.containsKey("result")) {
                var ids=new ArrayList<String>();
                if (task.get("artifacts") instanceof Map<?,?> artifacts)
                    for (Object artifact:artifacts.values())
                        if(artifact instanceof Map<?,?> a && identifier(a.get("id"))) ids.add(a.get("id").toString());
                if (task.get("result") instanceof Map<?,?> result) {
                    for (String key:List.of("artifactId","scopeId"))
                        if (identifier(result.get(key)) && !ids.contains(result.get(key))) ids.add(result.get(key).toString());
                }
                append(task,"RESULT",null,Map.of("status",status,"outputIds",ids));
            }
            append(task,"END",null,payload);
        } else append(task,"STEP","run",payload);
        if (!"RUNNING".equals(status)) {
            task.remove("leaseOwner");
            task.remove("leaseUntil");
        }
        if (!"WAITING_INPUT".equals(status))
            for (String key:List.of("pendingId","deadline","actions","entry")) task.remove(key);
    }
}
