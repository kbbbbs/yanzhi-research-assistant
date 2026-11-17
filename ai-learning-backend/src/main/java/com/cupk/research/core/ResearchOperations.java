package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import com.cupk.research.analysis.ResearchAnalysis;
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

    public ResearchOperations(ResearchStore store, ResearchTasks tasks, ResearchDocuments documents, ResearchAnalysis analysis, ResearchDiscovery discovery, ResearchAuth auth) {
        this.store = store; this.tasks = tasks; this.documents = documents; this.analysis = analysis; this.discovery = discovery; this.auth = auth;
    }

    @PostConstruct void register() {
        tasks.register("parse", (ctx, input) -> { ctx.checkpoint("逐页解析论文", 10); return documents.parse(ctx.projectId(), string(input, "paperId"), ctx); });
        tasks.register("translate", (ctx, input) -> documents.translate(ctx.projectId(), string(input, "paperId"), string(input, "targetLanguage"), ctx));
        tasks.register("ask", (ctx, input) -> documents.ask(ctx.projectId(), ids(input), string(input, "question")));
        tasks.register("graph", (ctx, input) -> analysis.graph(ctx.projectId(), ids(input)));
        tasks.register("review", (ctx, input) -> analysis.review(ctx.projectId(), ids(input), string(input, "topic")));
        tasks.register("future", (ctx, input) -> analysis.futureWork(ctx.projectId(), ids(input), string(input, "topic")));
        tasks.register("write", (ctx, input) -> analysis.write(ctx.projectId(), ids(input), string(input, "idea")));
        tasks.register("architecture", (ctx, input) -> analysis.architecture(ctx.projectId(), string(input, "idea")));
        tasks.register("chart", (ctx, input) -> analysis.chart(ctx.projectId(), string(input, "csvFileRef"), map(input, "spec")));
        tasks.register("import", this::importPaper);
        tasks.register("run", this::run);
    }

    private Map<String,Object> importPaper(ResearchTasks.TaskContext context, Map<String,Object> input) {
        context.checkpoint("下载开放全文", 5);
        String url = string(input, "pdfUrl");
        if (url.isBlank()) {
            var search = discovery.search(string(input, "title"), "arxiv");
            var candidates = records(search.get("papers"));
            if (candidates.isEmpty()) throw new IllegalArgumentException("未找到可下载的开放全文，请上传PDF");
            String expected = normalize(string(input, "title"));
            var matching = candidates.stream().filter(p -> normalize(string(p, "title")).equals(expected)).findFirst();
            if (matching.isEmpty()) throw new IllegalArgumentException("题名存在多个候选，请在检索结果中选择准确论文");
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
        return documents.parse(context.projectId(), paper.get("id").toString(), context);
    }

    private Map<String,Object> run(ResearchTasks.TaskContext context, Map<String,Object> input) {
        String project = context.projectId();
        var task = store.get(project, "task", context.taskId());
        var outputs = new LinkedHashMap<String,Object>(map(task, "outputs"));
        var selected = new ArrayList<>(ids(input));
        if (outputs.get("search") instanceof Map<?,?> found && found.get("importedPaperIds") instanceof List<?> imported)
            selected.addAll(imported.stream().map(Object::toString).filter(id -> !selected.contains(id)).toList());
        var steps = input.containsKey("steps") ? stringList(input.get("steps")) : List.of("parse", "compare", "graph", "review");
        var errors = new LinkedHashMap<String,String>();
        for (int i = 0; i < steps.size(); i++) {
            String step = steps.get(i);
            context.checkpoint("执行 " + step, 5 + 90 * i / Math.max(1, steps.size()));
            if (outputs.containsKey(step)) continue;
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
                        yield Map.of("importedPaperIds", importedIds, "errors", importErrors);
                    }
                    case "parse" -> {
                        var parsed = new ArrayList<Map<String,Object>>();
                        for (String id : selected) {
                            context.checkpoint("解析论文 " + (parsed.size() + 1) + "/" + selected.size(), 10);
                            parsed.add(documents.parse(project, id, context));
                        }
                        yield Map.of("papers", parsed);
                    }
                    case "compare" -> documents.ask(project, selected, string(input, "topic"));
                    case "graph" -> analysis.graph(project, selected);
                    case "review" -> analysis.review(project, selected, string(input, "topic"));
                    case "future" -> analysis.futureWork(project, selected, string(input, "topic"));
                    case "write" -> analysis.write(project, selected, string(input, "topic"));
                    default -> throw new IllegalArgumentException("未知科研步骤 " + step);
                };
                outputs.put(step, result);
                tasks.update(project, context.taskId(), Map.of("outputs", outputs));
            } catch (java.util.concurrent.CancellationException failure) { throw failure; }
            catch (Exception failure) { errors.put(step, Objects.toString(failure.getMessage(), "执行失败")); }
        }
        return Map.of("status", errors.isEmpty() ? "SUCCEEDED" : "PARTIAL", "outputs", outputs, "errors", errors);
    }

    public Map<String,Object> refresh(String project, int owner, String id) {
        auth.requireActive(owner); store.requireProject(project, owner);
        var subscription = store.get(project, "subscription", id);
        var result = discovery.search(string(subscription, "query"), "arxiv");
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
            Instant previous = Instant.parse(Objects.toString(item.get("lastSuccessAt"), "1970-01-01T00:00:00Z"));
            if (previous.plusSeconds(86400).isAfter(Instant.now())) continue;
            String project = item.get("projectId").toString();
            try { refresh(project, ((Number) item.get("ownerId")).intValue(), item.get("id").toString()); }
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
}
