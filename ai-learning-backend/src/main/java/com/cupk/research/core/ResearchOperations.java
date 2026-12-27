package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import com.cupk.research.documents.ResearchPageOcrRepair;
import com.cupk.research.analysis.ResearchAnalysis;
import jakarta.annotation.PostConstruct;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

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
    private final Set<String> refreshingSubscriptions = ConcurrentHashMap.newKeySet();

    private Map<String,Object> compare(String project,List<String> selected,String topic) {
        var papers=documents.selected(project,selected).stream().map(id->store.get(project,"paper",id)).toList();
        return com.cupk.research.documents.ResearchComparison.compare(papers,topic);
    }

    public ResearchOperations(ResearchStore store, ResearchTasks tasks, ResearchDocuments documents, ResearchAnalysis analysis, ResearchDiscovery discovery, ResearchAuth auth, ResearchPlanner planner, ResearchPageOcrRepair pageRepair) {
        this.store = store; this.tasks = tasks; this.documents = documents; this.analysis = analysis; this.discovery = discovery; this.auth = auth; this.planner = planner;
        this.pageRepair = pageRepair;
    }

    @PostConstruct void register() {
        tasks.register("parse", (ctx, input) -> {
            ctx.checkpoint("逐页解析论文", 10);
            activePaper(ctx.projectId(),string(input,"paperId"));
            return summary(documents.parse(ctx.projectId(), string(input, "paperId"), ctx));
        });
        tasks.register("translate", (ctx, input) -> {
            var current=activePaper(ctx.projectId(),string(input,"paperId"));
            if(input.get("parseRevision") instanceof Number expected
                    && expected.longValue()!=((Number)current.getOrDefault("parseRevision",1)).longValue())
                throw VerificationProblem.stale();
            return documents.translate(ctx.projectId(), string(input, "paperId"), string(input, "targetLanguage"), ctx);
        });
        tasks.register("compare",(ctx,input)->{
            ctx.checkpoint("逐篇核对比较条件",15);
            return compare(ctx.projectId(),ids(input),string(input,"topic"));
        });
        tasks.register("ask", (ctx, input) -> documents.ask(ctx.projectId(), ids(input), string(input, "question"), ctx));
        tasks.register("ocr_region", (ctx, input) -> { throw new ResearchInputRequired("旧补识别任务请从核对解析重新框选并预览"); });
        tasks.register("graph", (ctx, input) -> analysis.graph(ctx.projectId(), ids(input)));
        tasks.register("review", (ctx, input) -> analysis.review(ctx.projectId(), ids(input), string(input, "topic")));
        tasks.register("future", (ctx, input) -> { throw new ResearchInputRequired("旧核验任务请重新选择原句并预览范围"); });
        tasks.register("write", (ctx, input) -> analysis.write(ctx.projectId(), ids(input), string(input, "idea")));
        tasks.register("architecture", (ctx, input) -> analysis.architecture(ctx.projectId(), string(input, "idea")));
        tasks.register("chart", (ctx, input) -> analysis.chart(ctx.projectId(), string(input, "csvFileRef"), map(input, "spec"),map(input,"source")));
        tasks.register("import", this::importPaper);
        tasks.register("reference_import", this::importReferences);
        tasks.register("run", this::run);
    }

    public List<Map<String,Object>> referencePreview(String project,String paperId) {
        return referenceCandidates(project,store.get(project,"paper",paperId));
    }

    private List<Map<String,Object>> referenceCandidates(String project,Map<String,Object> paper) {
        var rows=withLibraryStatus(project,ReferenceSelection.preview(paper),false);
        for(var row:rows) if("ARCHIVED".equals(row.get("libraryStatus"))) {
            row.put("selectable",false);
            row.put("unavailableReason","该版本已归档，不能重新入库");
        }
        return rows;
    }

    public List<Map<String,Object>> selectedReferences(String project,Map<String,Object> input) {
        var paper=activePaper(project,VerificationProblem.required(input,"paperId"));
        return ReferenceSelection.resolve(paper,input,()->referenceCandidates(project,paper));
    }

    private Map<String,Object> importReferences(ResearchTasks.TaskContext context, Map<String,Object> input) {
        // Check the entire set before any lookup. Queued and retried jobs can outlive the preview.
        var references = selectedReferences(context.projectId(), input);
        Runnable ensureCurrent=()->ReferenceSelection.checkVersion(
                activePaper(context.projectId(),string(input,"paperId")),input);
        var imported = new ArrayList<Map<String,Object>>();
        var missing = new ArrayList<Map<String,Object>>();
        for (var reference : references) {
            int done=imported.size()+missing.size();
            context.checkpoint("追踪参考文献 " + (done+1), 5 + 90*done/references.size());
            ensureCurrent.run();
            var request = new LinkedHashMap<>(reference);
            request.keySet().retainAll(METADATA);
            String raw=string(reference,"raw").strip();
            boolean noTitle=string(request,"title").isBlank() || raw.equals(string(request,"title").strip());
            if(noTitle) {
                request.put("title",raw);
                ReferenceSelection.attachPrintedSource(reference,request);
            }
            try {
                var result=importPaper(context,request,ensureCurrent,!noTitle);
                if ("METADATA_ONLY".equals(result.get("acquisition")))
                    missing.add(Map.of("reference",reference,"reason",result.get("message"),"bibliography",result.get("bibliography")));
                else {
                    result.put("referenceId",reference.get("id"));
                    imported.add(result);
                }
            }
            catch (java.util.concurrent.CancellationException | VerificationProblem failure) { throw failure; }
            catch (Exception failure) { missing.add(Map.of("reference", reference, "reason", "未取得准确匹配的开放全文，请从检索结果确认或上传原件")); }
        }
        boolean complete=missing.isEmpty() && imported.stream().allMatch(r->"READY".equals(r.get("status")));
        return Map.of("status", complete ? "SUCCEEDED" : "PARTIAL", "papers", imported, "missing", missing, "referenceAssessment", references);
    }

    public Map<String,Object> activePaper(String project,String id) {
        var paper=store.get(project,"paper",id);
        if (Boolean.TRUE.equals(paper.get("archived"))) throw VerificationProblem.invalid("已归档版本不能用于新任务");
        return paper;
    }

    public Map<String,Object> archiveImpact(String project,String id) {
        return LibraryArchive.impact(store,project,id);
    }

    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> archive(String project,String id,Integer revision) {
        var paper=store.lockPaper(project,id);
        if (revision!=null && !revision.equals(paper.get("revision")))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"版本已更新，请重新预览归档影响");
        if(!Boolean.TRUE.equals(paper.get("archived"))) {
            paper.put("archived",true);
            store.put(project,"paper",id,paper);
        }
        return Map.of("archived",true,"canRestore",false);
    }

    private static String sourceKey(Map<String,Object> item,String key) {
        String text=string(item,key).strip();
        if (text.isEmpty()) text=string(map(item,"metadata"),key).strip();
        return text;
    }

    private static final java.util.regex.Pattern ARXIV_VERSION=java.util.regex.Pattern.compile(
            "(?i)^(?:https://(?:www\\.)?arxiv\\.org/(?:abs|pdf)/)?((?:\\d{4}\\.\\d{4,5}|[a-z.-]+/\\d{7})v[1-9]\\d*)(?:\\.pdf)?$");

    private static String arxivIdentifier(Map<String,Object> item) {
        for(String field:List.of("sourceVersion","sourceUrl","pdfUrl","url")) {
            String value=sourceKey(item,field);
            if(value.isBlank()) continue;
            var match=ARXIV_VERSION.matcher(value);
            if(match.matches()) return match.group(1);
        }
        return sourceKey(item,"arxivId");
    }

    /** A DOI can span multiple arXiv versions. An explicit version takes precedence. */
    public static boolean sameSource(Map<String,Object> paper,Map<String,Object> candidate) {
        String left=arxivIdentifier(paper), right=arxivIdentifier(candidate);
        if (!left.isBlank() && !right.isBlank()) {
            if(left.equalsIgnoreCase(right))return true;
            // An unversioned entry already fetched from this exact URL is reusable.
            // Never substitute an arbitrary upload or another explicit edition.
            return right.matches("\\d{4}\\.\\d{4,5}") && left.replaceFirst("(?i)v[1-9]\\d*$","").equals(right)
                    && right.equals(sourceKey(paper,"arxivId"))
                    && ("https://arxiv.org/pdf/"+right).equals(sourceKey(paper,"sourceUrl"));
        }
        String original=sourceKey(paper,"sourceUrl");
        if (original.isEmpty()) original=sourceKey(paper,"pdfUrl");
        String url=sourceKey(candidate,"pdfUrl");
        if (!original.isEmpty() && !url.isEmpty()) return original.equals(url);
        String doi=sourceKey(paper,"doi").replaceFirst("(?i)^https?://(dx\\.)?doi\\.org/","");
        return !doi.isEmpty() && doi.equalsIgnoreCase(sourceKey(candidate,"doi").replaceFirst("(?i)^https?://(dx\\.)?doi\\.org/",""));
    }

    private List<Map<String,Object>> withLibraryStatus(String project,List<Map<String,Object>> candidates,boolean hideArchived) {
        if (candidates.isEmpty()) return List.of();
        var papers=store.listPaperSummaries(project);
        var results=new ArrayList<Map<String,Object>>();
        for(var item:candidates) {
            var existing=papers.stream().filter(p->sameSource(p,item)).findFirst();
            var copy=new LinkedHashMap<>(item);
            if (existing.isPresent()) {
                var paper=existing.get();
                if (Boolean.TRUE.equals(paper.get("archived"))) {
                    if (hideArchived) continue;
                    copy.put("libraryStatus","ARCHIVED");
                } else {
                    copy.put("libraryStatus","ALREADY_IN_LIBRARY");
                    copy.put("libraryPaperId",paper.get("id"));
                }
            }
            results.add(copy);
        }
        return results;
    }

    public Map<String,Object> search(String project,String query,String source) {
        var results=new LinkedHashMap<>(discovery.search(query,source));
        results.put("papers",withLibraryStatus(project,records(results.get("papers")).stream().limit(20).toList(),false));
        return results;
    }

    private static final Set<String> METADATA=Set.of("title","source","arxivId","doi","url","pdfUrl","authors","abstract","year","published","citationCount");

    public Map<String,Object> manualInput(Map<String,Object> input) {
        if(!METADATA.containsAll(input.keySet()) || !(input.get("title") instanceof String title)
                || title.isBlank() || title.length()>2000)
            throw VerificationProblem.invalid("手动获取仅接收一条题录，请单独确认核验范围");
        if(!string(input,"source").isBlank() && !Set.of("arxiv","openalex","semantic_scholar").contains(input.get("source")))
            throw VerificationProblem.invalid("请选择有效的论文来源");
        for(String key:List.of("url","pdfUrl"))
            if(!string(input,key).isBlank() && ResearchDiscovery.publicLink(string(input,key)).isBlank())
                throw VerificationProblem.invalid("请使用公开 HTTPS 地址");
        var clean=new LinkedHashMap<>(input);
        clean.values().removeIf(Objects::isNull);
        return clean;
    }

    private Map<String,Object> metadataOnly(String project,Map<String,Object> input,String reason) {
        var row=new LinkedHashMap<>(input);
        row.keySet().retainAll(METADATA);
        row.put("status","METADATA_ONLY");
        row.put("reason",reason);
        String key=UUID.nameUUIDFromBytes((project+"\n"+string(row,"source")+"\n"+string(row,"title")+"\n"
                +string(row,"arxivId")+"\n"+string(row,"doi")+"\n"+string(row,"pdfUrl")).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        var saved=store.put(project,"bibliography",key,row);
        String message=switch(reason) {
            case "SOURCE_FAILED" -> "来源请求失败，已保留题录，可重试或补传合法原件";
            case "ARCHIVED" -> "该原件已归档，未重新入库";
            default -> "未找到题名完全匹配的开放全文，已保留题录，可补传合法原件";
        };
        return Map.of("status","PARTIAL","acquisition","METADATA_ONLY","bibliography",saved,"reason",reason,"message",message);
    }

    private static boolean compatibleEdition(Map<String,Object> expected,Map<String,Object> candidate) {
        String cited=arxivIdentifier(expected), found=arxivIdentifier(candidate);
        if(cited.isBlank())return true;
        if(!ARXIV_VERSION.matcher(cited).matches())found=found.replaceFirst("(?i)v[1-9]\\d*$","");
        return cited.equalsIgnoreCase(found);
    }

    private Map<String,Object> importPaper(ResearchTasks.TaskContext context, Map<String,Object> input) {
        return importPaper(context,input,()->{});
    }

    private Map<String,Object> importPaper(ResearchTasks.TaskContext context, Map<String,Object> input, Runnable beforeDownload) {
        return importPaper(context,input,beforeDownload,true);
    }

    private Map<String,Object> importPaper(ResearchTasks.TaskContext context, Map<String,Object> input, Runnable beforeDownload, boolean lookupByTitle) {
        String project=context.projectId();
        if (!ids(input).isEmpty()) {
            if (ids(input).size() != 1) throw new ResearchInputRequired("请选择一篇已上传的论文作为本次导入的原件");
            activePaper(project,ids(input).getFirst());
            return summary(documents.parse(project, ids(input).getFirst(), context));
        }
        context.checkpoint("核对题录和已有原件",5);
        var metadata=new LinkedHashMap<>(input);
        metadata.keySet().retainAll(METADATA);
        var library=store.listPaperSummaries(project);
        var existing=library.stream().filter(p->sameSource(p,metadata)).findFirst();
        if(existing.isEmpty() && string(metadata,"pdfUrl").isBlank()) {
            String title=string(metadata,"title");
            if(!lookupByTitle)return metadataOnly(project,metadata,"NO_EXACT_MATCH");
            if(title.isBlank()) throw new ResearchInputRequired("请先补充论文题名");
            var search=discovery.searchExactTitle(title);
            if(!stringList(search.get("errors")).isEmpty()) return metadataOnly(project,metadata,"SOURCE_FAILED");
            var matches=records(search.get("papers")).stream()
                    .filter(p->normalize(string(p,"title")).equals(normalize(title)))
                    .filter(p->compatibleEdition(metadata,p))
                    .filter(p->!string(p,"pdfUrl").isBlank()).toList();
            if(matches.size()!=1) return metadataOnly(project,metadata,"NO_EXACT_MATCH");
            var match=matches.getFirst();
            metadata.put("pdfUrl",match.get("pdfUrl"));
            if(match.containsKey("arxivId")) metadata.put("arxivId",match.get("arxivId"));
            existing=library.stream().filter(p->sameSource(p,metadata)).findFirst();
        }
        if(existing.isPresent()) {
            var paper=existing.get();
            if(Boolean.TRUE.equals(paper.get("archived"))) return metadataOnly(project,metadata,"ARCHIVED");
            return acquired(paper,"ALREADY_IN_LIBRARY");
        }
        String url=string(metadata,"pdfUrl");
        context.checkpoint("获取开放全文",10);
        beforeDownload.run();
        Map<String,Object> paper;
        try (var stream = discovery.open(url)) {
            paper=documents.upload(project,"paper.pdf",stream);
        } catch(java.util.concurrent.CancellationException cancelled) { throw cancelled; }
        catch (Exception failure) { return metadataOnly(project,metadata,"SOURCE_FAILED"); }
        if(Boolean.TRUE.equals(paper.get("alreadyExists"))) return acquired(paper,"ALREADY_IN_LIBRARY");
        paper.putAll(metadata);
        paper.put("sourceUrl",url);
        paper=store.put(project,"paper",paper.get("id").toString(),paper);
        context.checkpoint("解析下载的论文", 20);
        var parsed=documents.parse(project,paper.get("id").toString(),context);
        return acquired(parsed,records(parsed.get("duplicateCandidates")).isEmpty()?"IMPORTED":"DUPLICATE_REVIEW");
    }

    private Map<String,Object> acquired(Map<String,Object> paper,String state) {
        var result=summary(paper);
        result.put("acquisition",state);
        return result;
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
        for (String paperId:selected) activePaper(project,paperId);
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
                                if(!imported.containsKey("id")) { importErrors.add(string(imported,"message")); continue; }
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
                    case "compare" -> compare(project,selected,string(input,"topic"));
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
        return refreshSubscription(project,owner,id,false);
    }

    private Map<String,Object> refreshSubscription(String project, int owner, String id, boolean scheduled) {
        auth.requireActive(owner); store.requireProject(project, owner);
        String key = project + "/" + id;
        if (!refreshingSubscriptions.add(key))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该主题正在更新，请稍后查看");
        try {
            var subscription = store.get(project, "subscription", id);
            // A manual refresh can finish between the scheduler's scan and this read.
            if (scheduled && !due(subscription)) return subscription;
            Map<String,Object> result;
            try {
                result = discovery.searchLatest(string(subscription, "query"));
            } catch (RuntimeException unavailable) {
                result = Map.of();
            }
            if (!(result.get("errors") instanceof List<?> errors) || !errors.isEmpty()
                    || !(result.get("papers") instanceof List<?>)) {
                subscription.put("error",subscription.containsKey("lastSuccessAt")
                        ? "arXiv 更新失败，已保留上次成功结果，请稍后重试"
                        : "arXiv 首次更新失败，请稍后重试");
                return store.put(project, "subscription", id, subscription);
            }
            var existing = new LinkedHashMap<String,Map<String,Object>>();
            for (var candidate : records(result.get("papers"))) existing.put(string(candidate, "arxivId"), candidate);
            for (var candidate : records(subscription.get("candidates"))) existing.putIfAbsent(string(candidate, "arxivId"), candidate);
            subscription.put("candidates", withLibraryStatus(project,new ArrayList<>(existing.values()),true));
            subscription.put("lastSuccessAt", Instant.now().toString()); subscription.remove("error");
            return store.put(project, "subscription", id, subscription);
        } finally {
            refreshingSubscriptions.remove(key);
        }
    }

    private static boolean due(Map<String,Object> item) {
        if (!Boolean.TRUE.equals(item.get("enabled"))) return false;
        Instant previous = Instant.parse(Objects.toString(item.get("lastSuccessAt"), "1970-01-01T00:00:00Z"));
        return !previous.plusSeconds(86400).isAfter(Instant.now());
    }

    @Scheduled(fixedDelay = 60000) void refreshDue() {
        for (var item : store.all("subscription")) {
            try {
                if (due(item)) refreshSubscription(string(item,"projectId"), ((Number)item.get("ownerId")).intValue(),
                        string(item,"id"), true);
            } catch (RuntimeException unavailable) {
                // A busy topic or inactive account must never replace newer data with this scan's snapshot.
            }
        }
    }

    public List<Map<String,Object>> subscriptions(String project) {
        var results=store.list(project,"subscription");
        for(var item:results) item.put("candidates",withLibraryStatus(project,records(item.get("candidates")),true));
        return results;
    }

    public Map<String,Object> recommendations(String project) {
        var candidates = new ArrayList<Map<String,Object>>();
        for (var subscription : store.list(project, "subscription")) {
            String query = string(subscription, "query").strip();
            for (var record : records(subscription.get("candidates"))) {
                var candidate = new LinkedHashMap<>(record);
                if (!query.isBlank()) candidate.put("topics",List.of(query));
                candidates.add(candidate);
            }
        }
        return analysis.recommend(project, withLibraryStatus(project,candidates,true));
    }

    public static String string(Map<String,Object> map, String key) { return Objects.toString(map.get(key), ""); }
    @SuppressWarnings("unchecked") public static Map<String,Object> map(Map<String,Object> map, String key) { return map.get(key) instanceof Map<?,?> value ? (Map<String,Object>) value : Map.of(); }
    public static List<String> ids(Map<String,Object> input) { return stringList(input.get("paperIds")); }
    public static List<String> stringList(Object value) { return value instanceof List<?> values ? values.stream().map(Object::toString).toList() : List.of(); }
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> records(Object value) { return value instanceof List<?> list ? (List<Map<String,Object>>) list : List.of(); }
    private String normalize(String value) { return value.strip().replaceAll("\\s+"," "); }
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
