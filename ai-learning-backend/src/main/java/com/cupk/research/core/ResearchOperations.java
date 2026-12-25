package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import com.cupk.research.documents.ResearchPageOcrRepair;
import com.cupk.research.analysis.ResearchAnalysis;
import com.cupk.research.analysis.CitationRelevance;
import jakarta.annotation.PostConstruct;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

@Service
public class ResearchOperations {
    private final ResearchStore store;
    private final ResearchTasks tasks;
    private final ResearchDocuments documents;
    private final ResearchAnalysis analysis;
    private final ResearchDiscovery discovery;
    private final ResearchAuth auth;
    private final ResearchPlanner planner;
    private final ResearchPageOcrRepair pageRepair;

    public ResearchOperations(ResearchStore store, ResearchTasks tasks, ResearchDocuments documents, ResearchAnalysis analysis, ResearchDiscovery discovery, ResearchAuth auth, ResearchPlanner planner, ResearchPageOcrRepair pageRepair) {
        this.store = store; this.tasks = tasks; this.documents = documents; this.analysis = analysis; this.discovery = discovery; this.auth = auth; this.planner = planner;
        this.pageRepair = pageRepair;
    }

    @PostConstruct void register() {
        tasks.register("parse", (ctx, input) -> { ctx.checkpoint("逐页解析论文", 10); return summary(documents.parse(ctx.projectId(), string(input, "paperId"), ctx)); });
        tasks.register("translate", (ctx, input) -> documents.translate(ctx.projectId(), string(input, "paperId"), string(input, "targetLanguage"), ctx));
        tasks.register("ask", (ctx, input) -> documents.ask(ctx.projectId(), ids(input), string(input, "question"), ctx));
        tasks.register("ocr_region", (ctx, input) -> pageRepair.repair(ctx.projectId(), string(input, "paperId"),
                ((Number) input.get("page")).intValue(), ResearchPageOcrRepair.bounds(input.get("bbox")), ctx));
        tasks.register("graph", (ctx, input) -> analysis.graph(ctx.projectId(), ids(input)));
        tasks.register("review", (ctx, input) -> analysis.review(ctx.projectId(), ids(input), string(input, "topic")));
        tasks.register("future", (ctx, input) -> { throw new ResearchInputRequired("旧核验任务请重新选择原句并预览范围"); });
        tasks.register("write", (ctx, input) -> analysis.write(ctx.projectId(), ids(input), string(input, "idea")));
        tasks.register("architecture", (ctx, input) -> analysis.architecture(ctx.projectId(), string(input, "idea")));
        tasks.register("chart", (ctx, input) -> analysis.chart(ctx.projectId(), string(input, "csvFileRef"), map(input, "spec")));
        tasks.register("import", this::importPaper);
        tasks.register("reference_import", this::importReferences);
        tasks.register("run", this::run);
    }

    @SuppressWarnings("unchecked") private Map<String,Object> importReferences(ResearchTasks.TaskContext context, Map<String,Object> input) {
        var paper = store.get(context.projectId(), "paper", string(input, "paperId"));
        var rankedReferences = CitationRelevance.rank(paper);
        var references = rankedReferences.stream().filter(ref -> Boolean.TRUE.equals(input.get("includeBackground")) || Set.of("METHOD_DEPENDENCY", "EXPERIMENTAL_COMPARISON").contains(ref.get("category"))).toList();
        int max = Math.min(20, Math.max(1, input.get("maxPapers") instanceof Number n ? n.intValue() : 5));
        var imported = new ArrayList<Map<String,Object>>(); var missing = new ArrayList<Map<String,Object>>();
        for (var reference : references.subList(0, Math.min(max, references.size()))) {
            context.checkpoint("追踪参考文献 " + (imported.size() + missing.size() + 1), 5 + 90 * (imported.size() + missing.size()) / max);
            var request = new LinkedHashMap<>(reference);
            if (!request.containsKey("title")) request.put("title", string(reference, "raw"));
            try { imported.add(importPaper(context, request)); }
            catch (java.util.concurrent.CancellationException failure) { throw failure; }
            catch (Exception failure) { missing.add(Map.of("reference", reference, "reason", "未取得准确匹配的开放全文，请从检索结果确认或上传原件")); }
        }
        if (references.isEmpty()) throw new ResearchInputRequired("未找到带方法或实验关联上下文的引用，请核对参考文献后设置includeBackground或直接选择原件");
        return Map.of("status", missing.isEmpty() ? "SUCCEEDED" : "PARTIAL", "papers", imported, "missing", missing, "referenceAssessment", rankedReferences);
    }

    private Map<String,Object> importPaper(ResearchTasks.TaskContext context, Map<String,Object> input) {
        if (!ids(input).isEmpty()) {
            if (ids(input).size() != 1) throw new ResearchInputRequired("请选择一篇已上传的论文作为本次导入的原件");
            return summary(documents.parse(context.projectId(), ids(input).getFirst(), context));
        }
        context.checkpoint("下载开放全文", 5);
        String url = string(input, "pdfUrl");
        if (url.isBlank()) {
            var search = discovery.searchExactTitle(string(input, "title"));
            var candidates = records(search.get("papers"));
            if (candidates.isEmpty()) throw new ResearchInputRequired("未找到可下载的开放全文，请上传PDF后重新确认任务");
            String expected = normalize(string(input, "title"));
            var matching = candidates.stream().filter(p -> normalize(string(p, "title")).equals(expected)).findFirst();
            if (matching.isEmpty()) throw new ResearchInputRequired("题名存在多个候选，请在检索结果中选择准确论文");
            url = string(matching.get(), "pdfUrl");
        }
        // A retry reuses the paper already linked to this exact source URL.
        String finalUrl = url;
        var existing = store.list(context.projectId(), "paper").stream().filter(p -> finalUrl.equals(p.get("sourceUrl"))).findFirst();
        Map<String,Object> paper;
        if (existing.isPresent()) paper = existing.get();
        else try (var stream = discovery.open(url)) {
            paper = documents.upload(context.projectId(), "paper.pdf", stream);
            if (!string(input, "title").isBlank()) paper.put("title", input.get("title"));
            paper.put("sourceUrl", url);
            if (input.containsKey("arxivId")) paper.put("arxivId", input.get("arxivId"));
            if (input.containsKey("doi")) paper.put("doi", input.get("doi"));
            paper = store.put(context.projectId(), "paper", paper.get("id").toString(), paper);
        } catch (Exception failure) { throw new IllegalStateException("全文下载失败，请检查开放全文地址或上传PDF", failure); }
        context.checkpoint("解析下载的论文", 20);
        return summary(documents.parse(context.projectId(), paper.get("id").toString(), context));
    }

    private Map<String,Object> run(ResearchTasks.TaskContext context, Map<String,Object> input) {
        if (VerificationScopes.isVerification(input))
            throw new ResearchInputRequired("请从研究进展核验入口重新预览范围");
        String project = context.projectId();
        var task = store.get(project, "task", context.taskId());
        var outputs = new LinkedHashMap<String,Object>(map(task, "outputs"));
        var requested = ids(input);
        var selected = new ArrayList<>(requested);
        if (outputs.get("search") instanceof Map<?,?> found && found.get("importedPaperIds") instanceof List<?> imported)
            selected.addAll(imported.stream().map(Object::toString).filter(id -> !selected.contains(id)).toList());
        Object expectedVersions = task.containsKey("resolvedSourceVersions") ? task.get("resolvedSourceVersions") : input.get("sourceVersions");
        if (expectedVersions instanceof Map<?,?> versions) for (String paperId : selected) {
            // A search can be cached before its newly imported papers have been parsed and pinned.
            if (!versions.containsKey(paperId) && !requested.contains(paperId)) continue;
            var paper = store.get(project, "paper", paperId);
            if (!Objects.equals(versions.get(paperId), pin(paper))) throw new ResearchInputRequired("输入论文版本已变化，请重新确认科研任务范围");
        }
        List<String> steps;
        if (task.get("plan") instanceof List<?> savedPlan) steps = savedPlan.stream().map(Object::toString).toList();
        else {
            context.checkpoint("规划科研步骤", 3);
            steps = Boolean.TRUE.equals(input.get("autoPlan")) ? planner.plan(input) : input.containsKey("steps") ? stringList(input.get("steps")) : List.of("parse", "compare", "graph", "review");
            tasks.update(project, context.taskId(), Map.of("plan", steps));
        }
        // Check the entire plan before running even its first search, including plans restored after restart.
        if (steps.contains("future")) throw new ResearchInputRequired("请从研究进展核验入口重新预览范围");
        var errors = new LinkedHashMap<String,String>();
        for (int i = 0; i < steps.size(); i++) {
            String step = steps.get(i);
            context.checkpoint("执行 " + step, 5 + 90 * i / Math.max(1, steps.size()));
            if (outputs.get(step) instanceof Map<?,?> cached && !"PARTIAL".equals(cached.get("status"))) continue;
            try {
                Map<String,Object> result = switch (step) {
                    case "search" -> {
                        var search = discovery.search(string(input, "topic"), "arxiv");
                        var candidates = records(search.get("papers"));
                        if (candidates.isEmpty()) throw new IllegalStateException("未获得可导入的真实检索结果，请查看检索来源状态");
                        int max = Math.min(20, Math.max(1, input.get("maxPapers") instanceof Number n ? n.intValue() : 5));
                        var importedIds = new ArrayList<String>(); var importErrors = new ArrayList<String>();
                        for (var candidate : candidates.subList(0, Math.min(max, candidates.size()))) {
                            context.checkpoint("获取论文 " + (importedIds.size() + 1), 8);
                            try {
                                var imported = importPaper(context, candidate);
                                String id = imported.get("id").toString();
                                importedIds.add(id); if (!selected.contains(id)) selected.add(id);
                            } catch (java.util.concurrent.CancellationException failure) { throw failure; }
                            catch (Exception failure) { importErrors.add(string(candidate, "title") + "：全文获取未完成"); }
                        }
                        if (importedIds.isEmpty()) throw new IllegalStateException("检索成功，但开放全文未成功导入，请上传原件后续跑");
                        yield Map.of("importedPaperIds", importedIds, "errors", importErrors, "status", importErrors.isEmpty() ? "SUCCEEDED" : "PARTIAL");
                    }
                    case "parse" -> {
                        var parsed = new ArrayList<Map<String,Object>>();
                        for (String id : selected) {
                            context.checkpoint("解析论文 " + (parsed.size() + 1) + "/" + selected.size(), 10);
                            parsed.add(summary(documents.parse(project, id, context)));
                        }
                        var resolved = new LinkedHashMap<String,Object>();
                        for (String id : selected) resolved.put(id, pin(store.get(project, "paper", id)));
                        tasks.update(project, context.taskId(), Map.of("resolvedSourceVersions", resolved));
                        yield Map.of("papers", parsed, "status", parsed.stream().anyMatch(p -> Set.of("PARTIAL", "FAILED").contains(p.get("status"))) ? "PARTIAL" : "SUCCEEDED");
                    }
                    case "compare" -> documents.ask(project, selected, string(input, "topic"), context);
                    case "graph" -> analysis.graph(project, selected);
                    case "review" -> analysis.review(project, selected, string(input, "topic"));
                    case "write" -> analysis.write(project, selected, string(input, "topic"));
                    default -> throw new IllegalArgumentException("未知科研步骤 " + step);
                };
                outputs.put(step, result);
                if ("PARTIAL".equals(result.get("status"))) errors.put(step, "本步骤有未完成内容，可补充处理后续跑");
                tasks.update(project, context.taskId(), Map.of("outputs", outputs));
            } catch (java.util.concurrent.CancellationException failure) { throw failure; }
            catch (Exception failure) { errors.put(step, Objects.toString(failure.getMessage(), "执行失败")); }
        }
        return Map.of("status", errors.isEmpty() ? "SUCCEEDED" : "PARTIAL", "outputs", outputs, "errors", errors);
    }

    public Map<String,Object> refresh(String project, int owner, String id) {
        auth.requireActive(owner); store.requireProject(project, owner);
        var subscription = store.get(project, "subscription", id);
        var result = discovery.searchLatest(string(subscription, "query"));
        if (!((List<?>) result.get("errors")).isEmpty()) {
            subscription.put("error", result.get("errors"));
            return store.put(project, "subscription", id, subscription);
        }
        var existing = new LinkedHashMap<String,Map<String,Object>>();
        for (var candidate : records(subscription.get("candidates"))) existing.put(string(candidate, "arxivId"), candidate);
        for (var candidate : records(result.get("papers"))) existing.put(string(candidate, "arxivId"), candidate);
        subscription.put("candidates", new ArrayList<>(existing.values()));
        subscription.put("lastSuccessAt", Instant.now().toString()); subscription.remove("error");
        return store.put(project, "subscription", id, subscription);
    }

    @Scheduled(fixedDelay = 60000) void refreshDue() {
        for (var item : store.all("subscription")) {
            if (!Boolean.TRUE.equals(item.get("enabled"))) continue;
            String project = item.get("projectId").toString();
            try {
                Instant previous = Instant.parse(Objects.toString(item.get("lastSuccessAt"), "1970-01-01T00:00:00Z"));
                if (previous.plusSeconds(86400).isAfter(Instant.now())) continue;
                refresh(project, ((Number) item.get("ownerId")).intValue(), item.get("id").toString());
            }
            catch (Exception failure) { item.put("error", "订阅更新失败，保留上次成功结果"); store.put(project, "subscription", item.get("id").toString(), item); }
        }
    }

    public Map<String,Object> recommendations(String project) {
        var candidates = new ArrayList<Map<String,Object>>();
        for (var subscription : store.list(project, "subscription")) candidates.addAll(records(subscription.get("candidates")));
        return analysis.recommend(project, candidates);
    }

    public static String string(Map<String,Object> map, String key) { return Objects.toString(map.get(key), ""); }
    @SuppressWarnings("unchecked") public static Map<String,Object> map(Map<String,Object> map, String key) { return map.get(key) instanceof Map<?,?> value ? (Map<String,Object>) value : Map.of(); }
    public static List<String> ids(Map<String,Object> input) { return stringList(input.get("paperIds")); }
    public static List<String> stringList(Object value) { return value instanceof List<?> values ? values.stream().map(Object::toString).toList() : List.of(); }
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> records(Object value) { return value instanceof List<?> list ? (List<Map<String,Object>>) list : List.of(); }
    private String normalize(String value) { return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", ""); }
    public static Map<String,Object> pin(Map<String,Object> paper) {
        var result = new LinkedHashMap<String,Object>();
        for (String field : List.of("sha256", "documentVersion", "parseRevision", "indexVersion", "workId", "workRev", "textFingerprint", "archived")) if (paper.containsKey(field)) result.put(field, paper.get(field));
        return result;
    }
    private Map<String,Object> summary(Map<String,Object> paper) {
        var result = new LinkedHashMap<String,Object>();
        for (String field : List.of("id", "title", "status", "pageCount", "failedPages", "chunkCount", "actualMode", "warnings", "duplicateCandidates"))
            if (paper.containsKey(field)) result.put(field, paper.get(field));
        return result;
    }
}
