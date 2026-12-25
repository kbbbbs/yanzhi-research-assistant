package com.cupk.research;

import com.cupk.research.core.*;
import com.cupk.research.documents.ResearchDocuments;
import com.cupk.research.documents.ResearchPageOcrRepair;
import com.cupk.research.analysis.CitationRelevance;
import com.cupk.research.analysis.ResearchAnalysis;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.Executors;

import static com.cupk.research.core.ResearchOperations.*;

@RestController
@RequestMapping("/api/research")
public class ResearchController {
    private final ResearchAuth auth;
    private final ResearchStore store;
    private final ResearchTasks tasks;
    private final ResearchDocuments documents;
    private final ResearchDiscovery discovery;
    private final ResearchOperations operations;
    private final ResearchModel model;
    private final VerificationScopes verification;
    private final VerificationDrafts drafts;

    public ResearchController(ResearchAuth auth, ResearchStore store, ResearchTasks tasks, ResearchDocuments documents,
                              ResearchDiscovery discovery, ResearchOperations operations, ResearchModel model, VerificationScopes verification,
                              VerificationDrafts drafts) {
        this.drafts = drafts;
        this.verification = verification;
        this.auth = auth; this.store = store; this.tasks = tasks; this.documents = documents;
        this.discovery = discovery; this.operations = operations; this.model = model;
    }

    @GetMapping("/health") public Map<String,Object> health() { return Map.of("status", "UP", "application", "research-assistant"); }
    @GetMapping("/models") public Map<String,Object> capabilities(HttpServletRequest request) { auth.require(request); return model.capabilities(); }
    @PostMapping("/auth/login") public Map<String,Object> login(@RequestBody Map<String,Object> form) { return auth.login(string(form, "username"), string(form, "password")); }
    @GetMapping("/projects") public List<Map<String,Object>> projects(HttpServletRequest request) { return store.projects(auth.require(request)); }
    @PostMapping("/projects")
    public Map<String,Object> createProject(HttpServletRequest request,@RequestBody Map<String,Object> input) {
        int owner=auth.require(request);
        if(!(input.get("title") instanceof String title))
            throw new IllegalArgumentException("项目名称须为 1–200 个字符");
        if(input.containsKey("confirmDuplicate") && !(input.get("confirmDuplicate") instanceof Boolean))
            throw new IllegalArgumentException("同名确认须为布尔值");
        return store.createProject(owner,title,Boolean.TRUE.equals(input.get("confirmDuplicate")));
    }
    @GetMapping("/projects/{project}") public Map<String,Object> project(HttpServletRequest request, @PathVariable String project) { return store.requireProject(project, auth.require(request)); }

    @GetMapping("/projects/{project}/papers") public List<Map<String,Object>> papers(HttpServletRequest request, @PathVariable String project) { owner(request, project); return store.listPaperSummaries(project).stream().filter(p -> !Boolean.TRUE.equals(p.get("archived"))).toList(); }
    @PostMapping(value = "/projects/{project}/papers", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> upload(HttpServletRequest request, @PathVariable String project, @RequestParam("files") List<MultipartFile> files) throws Exception {
        int owner = owner(request, project);
        if (files.isEmpty() || files.size() > 50) throw new IllegalArgumentException("每批请选择1至50份论文");
        long remaining = 500L * 1024 * 1024;
        if (request.getContentLengthLong() > remaining) throw new IllegalArgumentException("整批上传不得超过 500 MB");
        for (var file : files) {
            if (file.getSize() > remaining) throw new IllegalArgumentException("整批上传不得超过 500 MB");
            remaining -= file.getSize();
        }
        var papers = new ArrayList<Map<String,Object>>();
        var jobs = new ArrayList<Map<String,Object>>();
        var errors = new ArrayList<Map<String,Object>>();
        var receipts = new ArrayList<Map<String,Object>>();
        for (int index=0;index<files.size();index++) {
            var file=files.get(index);
            String name=Objects.toString(file.getOriginalFilename(),"").replace('\\','/');
            name=name.substring(name.lastIndexOf('/')+1);
            var receipt=new LinkedHashMap<String,Object>();
            receipt.put("inputIndex",index);
            receipt.put("filename",name);
            receipt.put("cached",false);
            receipts.add(receipt);
            try {
                if (file.getSize()>ResearchDocuments.maxUploadBytes(name))
                    throw new IllegalArgumentException("PDF 最大 200 MiB，文本最大 20 MiB");
                Map<String,Object> paper;
                try(var input=file.getInputStream()) {
                    paper=documents.upload(project,name,input);
                }
                papers.add(paper);
                receipt.put("paperId",paper.get("id"));
                if (Boolean.TRUE.equals(paper.get("alreadyExists"))) {
                    receipt.put("status","DUPLICATE");
                    receipt.put("cached",Set.of("READY","PARTIAL").contains(paper.get("status")));
                } else {
                    receipt.put("status","ACCEPTED");
                    var job=tasks.submit(project,owner,"parse",Map.of("paperId",paper.get("id")));
                    jobs.add(job);
                    receipt.put("taskId",job.get("id"));
                }
            } catch (Exception failure) {
                String message=failure instanceof IllegalArgumentException ? failure.getMessage()
                        : failure instanceof ResponseStatusException http ? http.getReason() : "上传失败，请检查原件后重试";
                if(receipt.containsKey("paperId")) message="文件已接收，解析未入队，请在文献库重试";
                else receipt.put("status","REJECTED");
                receipt.put("message",Objects.toString(message,"上传失败"));
                errors.add(new LinkedHashMap<>(receipt));
            }
        }
        return Map.of("papers",papers,"tasks",jobs,"errors",errors,"receipts",receipts);
    }

    @GetMapping("/projects/{project}/papers/{id}") public Map<String,Object> paper(HttpServletRequest request, @PathVariable String project, @PathVariable String id) { owner(request, project); return store.get(project, "paper", id); }
    @DeleteMapping("/projects/{project}/papers/{id}") public Map<String,Object> deletePaper(HttpServletRequest request, @PathVariable String project, @PathVariable String id) {
        owner(request, project);
        var paper = store.get(project, "paper", id); paper.put("archived", true); store.put(project, "paper", id, paper);
        return Map.of("deleted", true);
    }
    @GetMapping("/projects/{project}/papers/{id}/structure") public Map<String,Object> structure(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @RequestParam(required = false) Integer parseRevision) {
        owner(request, project);
        return parseRevision == null ? documents.structure(project, id) : documents.structure(project, id, parseRevision);
    }
    @GetMapping("/projects/{project}/papers/{id}/references") public List<Map<String,Object>> references(HttpServletRequest request, @PathVariable String project, @PathVariable String id) { owner(request, project); return CitationRelevance.rank(store.get(project, "paper", id)); }
    @GetMapping("/projects/{project}/papers/{id}/file") public ResponseEntity<Resource> original(HttpServletRequest request, @PathVariable String project, @PathVariable String id) {
        owner(request, project); var paper = store.get(project, "paper", id);
        return file(project, string(paper, "fileRef"), string(paper, "filename"), true);
    }
    @GetMapping("/projects/{project}/papers/{id}/pages/{page}/image") public ResponseEntity<byte[]> pageImage(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @PathVariable int page) {
        owner(request, project);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore()).body(documents.pageImage(project, id, page));
    }
    @GetMapping("/projects/{project}/papers/{id}/pages/{page}") public ResponseEntity<Map<String,Object>> page(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @PathVariable int page) {
        owner(request, project);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(documents.page(project, id, page));
    }
    @PostMapping("/projects/{project}/papers/{id}/pages/{page}/ocr-region") public Map<String,Object> repairOcrRegion(
            HttpServletRequest request, @PathVariable String project, @PathVariable String id,
            @PathVariable int page, @RequestBody Map<String,Object> input) {
        int owner = owner(request, project);
        documents.page(project, id, page);
        var bbox = ResearchPageOcrRepair.bounds(input.get("bbox"));
        return tasks.submit(project, owner, "ocr_region", Map.of("paperId", id, "page", page, "bbox", bbox));
    }
    @PostMapping("/projects/{project}/papers/{id}/parse") public Map<String,Object> parse(HttpServletRequest request, @PathVariable String project, @PathVariable String id) { int owner = owner(request, project); store.get(project, "paper", id); return tasks.submit(project, owner, "parse", Map.of("paperId", id)); }
    @PostMapping("/projects/{project}/papers/{id}/duplicate") public Map<String,Object> duplicate(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @RequestBody Map<String,Object> input) {
        return documents.resolveDuplicate(owner(request, project), project, id, input);
    }
    @PostMapping("/projects/{project}/papers/{id}/translate") public Map<String,Object> translate(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @RequestBody Map<String,Object> input) { int owner = owner(request, project); return tasks.submit(project, owner, "translate", Map.of("paperId", id, "targetLanguage", string(input, "targetLanguage"))); }
    @PostMapping("/projects/{project}/papers/{id}/translate-selection") public Map<String,Object> translateSelection(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @RequestBody Map<String,Object> input) {
        owner(request, project); store.get(project, "paper", id);
        String text = string(input, "text");
        if (text.isBlank() || text.length() > 1000) throw new IllegalArgumentException("划词翻译需1至1000字符");
        return Map.of("translation", model.generate("将选段准确翻译为" + string(input, "targetLanguage") + "，保留公式、代码、数字和单位，仅输出译文。", text));
    }
    @PostMapping("/projects/{project}/ask") public Map<String,Object> ask(HttpServletRequest request, @PathVariable String project, @RequestBody Map<String,Object> input) {
        int user=owner(request,project);
        validateSelection(project,input,1,30);
        return tasks.submit(project,user,"ask",input);
    }

    private void validateSelection(String project,Map<String,Object> input,int min,int max) {
        if (!(input.get("paperIds") instanceof List<?> values) || values.size()<min || values.size()>max
                || new HashSet<>(values).size()!=values.size()
                || values.stream().anyMatch(v->!(v instanceof String id) || id.isBlank()))
            throw VerificationProblem.invalid("请选择 "+min+" 至 "+max+" 份不重复的文献版本");
        for (String id:ids(input)) {
            if (Boolean.TRUE.equals(store.get(project,"paper",id).get("archived")))
                throw VerificationProblem.invalid("不能选择已归档文献");
        }
    }
    @GetMapping("/projects/{project}/search") public Map<String,Object> search(HttpServletRequest request, @PathVariable String project, @RequestParam String q, @RequestParam(defaultValue = "arxiv") String source) { owner(request, project); return discovery.search(q, source); }
    @PostMapping("/projects/{project}/import") public Map<String,Object> importPaper(HttpServletRequest request, @PathVariable String project, @RequestBody Map<String,Object> input) { return tasks.submit(project, owner(request, project), "import", input); }
    @PostMapping("/projects/{project}/import-references") public Map<String,Object> importReferences(HttpServletRequest request, @PathVariable String project, @RequestBody Map<String,Object> input) {
        int owner = owner(request, project);
        if (!Boolean.TRUE.equals(input.get("confirmed"))) throw new IllegalArgumentException("请确认参考文献追踪范围");
        store.get(project, "paper", string(input, "paperId"));
        return tasks.submit(project, owner, "reference_import", input);
    }
    @PostMapping("/projects/{project}/analysis/{type}") public Map<String,Object> analysis(HttpServletRequest request, @PathVariable String project, @PathVariable String type, @RequestBody Map<String,Object> input) {
        if (!Set.of("graph", "review", "future", "write", "architecture").contains(type)) throw new IllegalArgumentException("未知分析类型");
        int user = owner(request, project);
        if ("future".equals(type)) throw VerificationProblem.invalid("请先确认原句并预览核验范围");
        if ("graph".equals(type) || "review".equals(type)) validateSelection(project,input,1,100);
        return tasks.submit(project, user, type, input);
    }

    @PostMapping(value = "/projects/{project}/datasets", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> dataset(HttpServletRequest request, @PathVariable String project, @RequestParam MultipartFile file) throws Exception {
        owner(request, project);
        try (var input = file.getInputStream()) { return Map.of("fileRef", store.saveFile(project, input, 20 * 1024 * 1024), "filename", Objects.toString(file.getOriginalFilename(), "data.csv")); }
    }
    @PostMapping("/projects/{project}/charts") public Map<String,Object> chart(HttpServletRequest request, @PathVariable String project, @RequestBody Map<String,Object> input) {
        int user=owner(request,project);
        ResearchAnalysis.validateChartRequest(input);
        return tasks.submit(project,user,"chart",input);
    }
    @PostMapping("/projects/{project}/drafts")
    public ResponseEntity<Map<String,Object>> createDraft(HttpServletRequest request,@PathVariable String project,
                                                           @RequestBody Map<String,Object> input) {
        return ResponseEntity.status(201).body(drafts.create(owner(request,project),project,
                request.getHeader("Idempotency-Key"),input));
    }

    @GetMapping("/projects/{project}/drafts")
    public List<Map<String,Object>> drafts(HttpServletRequest request,@PathVariable String project,
                                            @RequestParam(required=false) String scopeId) {
        owner(request,project);
        return drafts.list(project,scopeId);
    }

    @GetMapping("/projects/{project}/drafts/{id}")
    public Map<String,Object> draft(HttpServletRequest request,@PathVariable String project,@PathVariable String id,
                                    @RequestParam(required=false) Integer rev) {
        return drafts.read(owner(request,project),project,id,rev,"details".equals(request.getParameter("include")));
    }

    @PostMapping("/projects/{project}/drafts/{id}/insert")
    public Map<String,Object> insert(HttpServletRequest request,@PathVariable String project,@PathVariable String id,
                                     @RequestBody Map<String,Object> input) {
        return drafts.insert(owner(request,project),project,id,request.getHeader("Idempotency-Key"),input);
    }

    @PostMapping("/projects/{project}/drafts/{id}/undo")
    public Map<String,Object> undoDraft(HttpServletRequest request,@PathVariable String project,
                                        @PathVariable String id,@RequestBody Map<String,Object> input) {
        return drafts.undo(owner(request,project),project,id,request.getHeader("Idempotency-Key"),input);
    }

    @PutMapping("/projects/{project}/drafts/{id}")
    public Map<String,Object> saveDraft(HttpServletRequest request,@PathVariable String project,@PathVariable String id,
                                         @RequestBody Map<String,Object> input) {
        return drafts.save(owner(request,project),project,id,input);
    }

    @PostMapping("/projects/{project}/drafts/{id}/preflight")
    public Map<String,Object> preflight(HttpServletRequest request,@PathVariable String project,@PathVariable String id,
                                        @RequestBody Map<String,Object> input) {
        return drafts.preflight(owner(request,project),project,id,request.getHeader("Idempotency-Key"),input);
    }

    @GetMapping("/projects/{project}/drafts/{id}/exports/{ticket}")
    public ResponseEntity<byte[]> downloadDraft(HttpServletRequest request,@PathVariable String project,
                                                @PathVariable String id,@PathVariable String ticket) {
        var file=drafts.download(owner(request,project),project,id,ticket);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+file.filename()+"\"")
                .contentType(new MediaType("text","markdown",StandardCharsets.UTF_8))
                .body(file.text().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/projects/{project}/artifacts") public List<Map<String,Object>> artifacts(HttpServletRequest request, @PathVariable String project) { owner(request, project); return store.list(project, "artifact"); }
    @PutMapping("/projects/{project}/artifacts/{id}") public Map<String,Object> edit(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @RequestBody Map<String,Object> input) {
        owner(request, project); return store.editArtifact(project, id, ((Number) input.get("revision")).intValue(), string(input, "content"));
    }
    @GetMapping("/projects/{project}/files/{ref}") public ResponseEntity<Resource> download(HttpServletRequest request, @PathVariable String project, @PathVariable String ref, @RequestParam(defaultValue = "artifact") String filename) { owner(request, project); return file(project, ref, filename, false); }
    private ResponseEntity<Resource> file(String project, String ref, String name, boolean inline) {
        var path = store.file(project, ref);
        var headers = new HttpHeaders();
        try {
            byte[] signature;
            try (var input = Files.newInputStream(path)) { signature = input.readNBytes(8); }
            String mime = signature.length >= 4 && new String(signature, 0, 4, StandardCharsets.US_ASCII).equals("%PDF") ? "application/pdf" : signature.length > 3 && signature[0] == (byte) 137 && signature[1] == 80 ? "image/png" : "application/octet-stream";
            headers.setContentType(MediaType.parseMediaType(mime));
            headers.setContentLength(Files.size(path));
        } catch (Exception failure) { throw new IllegalStateException("无法读取文件"); }
        headers.setContentDisposition((inline ? ContentDisposition.inline() : ContentDisposition.attachment()).filename(name, StandardCharsets.UTF_8).build());
        headers.setCacheControl("private, no-store"); headers.set("X-Content-Type-Options", "nosniff");
        return ResponseEntity.ok().headers(headers).body(new FileSystemResource(path));
    }

    @GetMapping("/projects/{project}/tasks") public List<Map<String,Object>> tasks(HttpServletRequest request, @PathVariable String project) { owner(request, project); return store.list(project, "task"); }
    @GetMapping("/projects/{project}/tasks/{id}") public Map<String,Object> task(HttpServletRequest request, @PathVariable String project, @PathVariable String id) { owner(request, project); return store.get(project, "task", id); }
    @PostMapping("/projects/{project}/tasks/{id}/cancel") public Map<String,Object> cancel(HttpServletRequest request, @PathVariable String project, @PathVariable String id) { owner(request, project); return tasks.cancel(project, id); }
    @PostMapping("/projects/{project}/tasks/{id}/retry") public Map<String,Object> retry(HttpServletRequest request, @PathVariable String project, @PathVariable String id) { owner(request, project); return tasks.retry(project, id); }
    @PostMapping("/projects/{project}/tasks/{id}/resume") public Map<String,Object> resume(HttpServletRequest request, @PathVariable String project, @PathVariable String id, @RequestBody Map<String,Object> body) {
        owner(request, project);
        var task = store.get(project, "task", id);
        if (VerificationScopes.TASK.equals(task.get("type")) || "future".equals(task.get("type"))
                || stringList(task.get("plan")).contains("future") || stringList(map(task,"input").get("steps")).contains("future"))
            throw VerificationProblem.stale();
        if (!Boolean.TRUE.equals(body.get("confirmed"))) throw new IllegalArgumentException("请先确认补充后的任务范围");
        var input = new LinkedHashMap<>(map(body, "input"));
        if (VerificationScopes.isVerification(input) || VerificationScopes.isVerification(body))
            throw VerificationProblem.invalid("请从研究进展核验入口确认新的范围");
        var versions = new LinkedHashMap<String,Object>();
        for (String paperId : ids(input)) versions.put(paperId, pin(store.get(project, "paper", paperId)));
        input.put("sourceVersions", versions);
        return tasks.resume(project, id, input);
    }
    @GetMapping("/projects/{project}/tasks/{id}/events") public SseEmitter events(HttpServletRequest request, @PathVariable String project, @PathVariable String id) {
        int owner = owner(request, project); store.get(project, "task", id);
        var emitter = new SseEmitter(600000L);
        Thread.startVirtualThread(() -> {
            try {
                for (int i = 0; i < 600; i++) {
                    auth.requireActive(owner); store.requireProject(project, owner);
                    var task = store.get(project, "task", id); emitter.send(SseEmitter.event().name("task").data(task));
                    if (Set.of("SUCCEEDED", "FAILED", "PARTIAL", "CANCELLED").contains(task.get("status"))) { emitter.send(SseEmitter.event().name("done").data(task)); break; }
                    Thread.sleep(1000);
                }
                emitter.complete();
            } catch (Exception failure) { emitter.completeWithError(failure); }
        });
        return emitter;
    }
    @PostMapping("/projects/{project}/claims")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> claim(HttpServletRequest request, @PathVariable String project,
                                    @RequestBody Map<String,Object> input) {
        return verification.submit(owner(request,project), project, "claims", request.getHeader("Idempotency-Key"), input);
    }

    @PostMapping("/projects/{project}/plans")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> preview(HttpServletRequest request, @PathVariable String project,
                                      @RequestBody Map<String,Object> input) {
        var view=verification.submit(owner(request,project), project, "plans", request.getHeader("Idempotency-Key"), input);
        return scopeView(request,view);
    }

    @GetMapping("/projects/{project}/evidence/{id}")
    public Map<String,Object> evidence(HttpServletRequest request,@PathVariable String project,@PathVariable String id){
        owner(request,project);
        return verification.evidence(project,id);
    }

    @GetMapping("/projects/{project}/runs/{id}")
    public Map<String,Object> snapshot(HttpServletRequest request, @PathVariable String project, @PathVariable String id) {
        owner(request,project);
        return scopeView(request,verification.snapshot(project,id));
    }

    // V1.1's public schemas are closed. The first-party reader opts into local presentation data.
    private Map<String,Object> scopeView(HttpServletRequest request, Map<String,Object> response) {
        if ("scope".equals(request.getParameter("include"))) return response;
        var view=new LinkedHashMap<>(response);
        view.remove("preparation");
        if (view.containsKey("runId"))
            view.keySet().retainAll(Set.of("runId","scopeId","attempt","planId","planRev","parentRunId",
                    "versions","status","lastSeq","stepId","decisions","externalCalls","warnings","waitingFor","artifactRev"));
        return view;
    }

    @PostMapping("/projects/{project}/runs")
    public ResponseEntity<Map<String,Object>> run(HttpServletRequest request, @PathVariable String project,
                                                   @RequestBody Map<String,Object> input) {
        int owner = owner(request, project);
        String key = request.getHeader("Idempotency-Key");
        if (key != null || VerificationScopes.isVerification(input)) {
            return ResponseEntity.accepted().body(verification.submit(owner,project,"runs",key,input));
        }
        if (!Boolean.TRUE.equals(input.get("confirmed"))) throw new IllegalArgumentException("请先确认科研任务范围");
        var steps=stringList(input.get("steps"));
        if (steps.contains("compare")) validateSelection(project,input,2,30);
        else if (steps.contains("graph") || steps.contains("review")) validateSelection(project,input,1,100);
        var versions = new LinkedHashMap<String,Object>();
        for (String id : ids(input)) {
            var paper=store.get(project,"paper",id);
            if (Boolean.TRUE.equals(paper.get("archived"))) throw VerificationProblem.invalid("不能选择已归档文献");
            versions.put(id, pin(paper));
        }
        input.put("sourceVersions", versions);
        return ResponseEntity.ok(tasks.submit(project, owner, "run", input));
    }

    @ExceptionHandler(VerificationProblem.class)
    public ResponseEntity<Map<String,Object>> verificationFailure(VerificationProblem problem) {
        var body=new LinkedHashMap<String,Object>(problem.details());
        body.put("message",problem.getMessage());
        body.put("code",problem.code());
        body.put("requestId",UUID.randomUUID().toString());
        return ResponseEntity.status(problem.status()).body(body);
    }

    @GetMapping("/projects/{project}/subscriptions") public List<Map<String,Object>> subscriptions(HttpServletRequest request, @PathVariable String project) { owner(request, project); return store.list(project, "subscription"); }
    @PostMapping("/projects/{project}/subscriptions") public Map<String,Object> subscribe(HttpServletRequest request, @PathVariable String project, @RequestBody Map<String,Object> input) {
        int owner = owner(request, project);
        if (string(input, "query").isBlank() || string(input, "query").length() > 300) throw new IllegalArgumentException("请输入300字以内的订阅主题");
        var data = new LinkedHashMap<String,Object>(); data.put("ownerId", owner); data.put("query", string(input, "query")); data.put("enabled", Boolean.TRUE.equals(input.get("enabled")));
        return store.put(project, "subscription", null, data);
    }
    @PostMapping("/projects/{project}/subscriptions/{id}/refresh") public Map<String,Object> refresh(HttpServletRequest request, @PathVariable String project, @PathVariable String id) { return operations.refresh(project, owner(request, project), id); }
    @PostMapping("/projects/{project}/feedback") public Map<String,Object> feedback(HttpServletRequest request, @PathVariable String project, @RequestBody Map<String,Object> input) {
        owner(request, project);
        int value = ((Number) input.getOrDefault("value", 0)).intValue();
        if (Math.abs(value) != 1 || string(input, "paperKey").isBlank()) throw new IllegalArgumentException("反馈参数无效");
        var previous = store.list(project, "feedback").stream().filter(f -> Objects.equals(f.get("paperKey"), input.get("paperKey"))).findFirst();
        return store.put(project, "feedback", previous.map(f -> f.get("id").toString()).orElse(null), input);
    }
    @GetMapping("/projects/{project}/recommendations") public Map<String,Object> recommendations(HttpServletRequest request, @PathVariable String project) { owner(request, project); return operations.recommendations(project); }
    private int owner(HttpServletRequest request, String project) { int owner = auth.require(request); store.requireProject(project, owner); return owner; }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,Object>> responseFailure(HttpServletRequest request, ResponseStatusException failure) {
        int status=failure.getStatusCode().value();
        if (status==404 || request.getRequestURI().matches(".*/projects/[^/]+/(claims|plans|runs|evidence|drafts)(/[^/]+)*")) {
            String code=switch(status) {
                case 401 -> "AUTH_REQUIRED";
                case 404 -> "NOT_FOUND";
                case 409 -> request.getRequestURI().contains("/drafts/") ? "REV_CONFLICT" : "PLAN_STALE";
                default -> "REQUEST_FAILED";
            };
            return ResponseEntity.status(status).body(Map.of("code",code,"requestId",UUID.randomUUID().toString(),
                    "message",status==404 ? "该内容不可用" : Objects.toString(failure.getReason(),"请求失败")));
        }
        return ResponseEntity.status(status).body(Map.of("message",Objects.toString(failure.getReason(),"请求失败"),"code",status));
    }
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Map<String,Object>> invalid(IllegalArgumentException failure) { return ResponseEntity.badRequest().body(Map.of("message", Objects.toString(failure.getMessage(), "参数无效"), "code", 400)); }
    @ExceptionHandler(Exception.class) public ResponseEntity<Map<String,Object>> failure(Exception failure) { return ResponseEntity.internalServerError().body(Map.of("message", "请求未完成，请查看任务状态或重试", "code", 500)); }
}
