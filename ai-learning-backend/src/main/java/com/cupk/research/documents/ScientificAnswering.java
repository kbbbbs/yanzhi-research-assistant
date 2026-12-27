package com.cupk.research.documents;

import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchTasks;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** One initial generation and at most one supplement share an immutable evidence snapshot and deadline. */
final class ScientificAnswering {
    private static final int MAX_GENERATIONS = 2;
    private static final Pattern AUTHOR_ONLY = Pattern.compile("(?s)(?:只|仅)(?:回答|列出|提供|输出|确认).{0,40}作者(?:信息|姓名|名单)?(?:并给出?出处|并引用原文|并给出?证据|及出处)?[。？！?!.\\s]*$");
    private static final Pattern AUTHOR_ROLE = Pattern.compile("(?i)第一作者|首位作者|通讯作者|通信作者|机构|单位|邮箱|电子邮件|\\bfirst\\s+author\\b|\\bcorresponding\\s+author\\b|affiliation|e-?mail");
    private static final Pattern BIBLIOGRAPHIC = Pattern.compile("(?i)参考文献|书目|文献条目|合著|\\breferences?\\b|bibliograph");
    private static final String INSTRUCTION = "只根据提供的证据回答。逐篇回答本轮要求的文献，每条陈述只支持一篇文献，引用编号沿用资料原编号。"
            + "text只回答本次问题明确要求的字段。问题要求只回答作者时，不展开年份、题名、会议或其它背景。"
            + "版本和页码由系统按可信引用元数据展示。quote复制足以支持陈述的完整原句，可以包含必要上下文。返回严格JSON对象"
            + "{\"claims\":[{\"text\":\"中文事实\",\"citation\":1,\"quote\":\"支持该陈述的完整原句\"}],\"missing\":[\"缺失信息\"]}。"
            + "quote复制对应证据原文并保留原有换行。科学数值、单位和指标必须有该引句支持。证据不足则claims为空，不用常识补充。";

    // Keep the single-paper prompt stable. For multi-paper output and format repairs,
    // describe the fields without putting a made-up answer or citation in the context.
    private static final String FIELD_INSTRUCTION =
            "只根据本轮原文回答，每篇只回答本次问题明确要求的字段。仅问作者时不展开年份、题名、会议或其它背景。只返回一个 JSON 对象，含 claims 和 missing 两个数组。"
            + "claims 的每个对象包含 text、citation、quote。text 用中文直接回答，citation 填引句对应的方括号编号整数，"
            + "quote 必须从该编号的原文逐字复制，带上支持答案所需的完整语句、数字和单位。每项只引用一篇论文。"
            + "不要复制字段说明，不要猜测。没有依据时 claims 留空，missing 仅列具体未报告的内容。";

    private final ResearchModel model;
    private final ObjectMapper json;
    private final ScientificClaimValidator validator;
    private final LongSupplier clock;
    private final long deadline;
    private final Duration budget;

    ScientificAnswering(ResearchModel model, ObjectMapper json, Duration budget) {
        this(model, json, budget, System::nanoTime);
    }

    ScientificAnswering(ResearchModel model, ObjectMapper json, Duration budget, LongSupplier clock) {
        this.model = model;
        this.json = json;
        this.validator = new ScientificClaimValidator(json);
        this.clock = clock;
        this.budget = budget;
        this.deadline = clock.getAsLong() + budget.toNanos();
    }

    Map<String,Object> answer(String question, List<String> selected, List<Map<String,Object>> sources,
                              List<Map<String,Object>> comparison, String mode, ResearchTasks.TaskContext task,
                              BooleanSupplier sourceUnchanged) {
        var accepted = new LinkedHashMap<String,List<ScientificClaimValidator.Accepted>>();
        var checks = new ArrayList<Map<String,Object>>();
        var attempts = new ArrayList<Map<String,Object>>();
        var available = new LinkedHashSet<String>();
        for (var source : sources) available.add(source.get("paperId").toString());
        for (String paper : selected) if (!available.contains(paper)) {
            var reason = ScientificClaimValidator.reason(0, "NO_RETRIEVAL_EVIDENCE", "本次固定证据中没有该文献的相关原文");
            reason.put("paperId", paper); checks.add(reason);
        }
        // Eligibility for generation is narrower than retrieval. Refusing an unsupported
        // field must never erase a hit from the coverage shown to the reader.
        var retrieved = new ArrayList<>(available);
        boolean asksPrice = PRICE.matcher(question).find();
        if (asksPrice) {
            for (String id : List.copyOf(available)) {
                if (sources.stream().anyMatch(row -> id.equals(row.get("paperId"))
                        && MONEY.matcher(row.get("text").toString()).find())) continue;
                var reason = ScientificClaimValidator.reason(0, "PRICE_NOT_SUPPORTED", "检索到的原文没有给出可核对的货币金额，不能推断价格。");
                reason.put("paperId", id);
                checks.add(reason);
                available.remove(id);
            }
        }
        var excerpts = asksPrice ? null : ExcerptSelection.prepare(question,selected,sources);
        boolean fallback=false;
        String delivery="NONE";
        // Only the last attempt applies to still-unanswered papers. A successful
        // correction can supersede an earlier transport or format failure.
        String generationProblem=null;
        for (int attempt = 1; attempt <= MAX_GENERATIONS; attempt++) {
            var targets = new LinkedHashSet<>(available);
            targets.removeAll(accepted.keySet());
            if (targets.isEmpty()) break;
            checkpoint(task, attempt == 1 ? "核验原文并生成回答" : "补答尚未覆盖的文献", attempt == 1 ? 35 : 70);
            if (!sourceUnchanged.getAsBoolean()) {
                checks.add(ScientificClaimValidator.reason(attempt, "SOURCE_CHANGED", "来源修订已变化，保留固定快照中已核验的回答"));
                break;
            }
            long remaining = deadline - clock.getAsLong();
            if (remaining <= 0) {
                generationProblem="生成超时，请重试。";
                checks.add(ScientificClaimValidator.reason(attempt, "BUDGET_EXHAUSTED", "共享生成时间预算已用尽"));
                break;
            }
            var audit = new LinkedHashMap<String,Object>();
            audit.put("attempt", attempt); audit.put("paperIds", new ArrayList<>(targets));
            audit.put("remainingBudgetMillis", Duration.ofNanos(remaining).toMillis());
            attempts.add(audit);
            String source = excerpts==null ? evidence(question, sources, targets, attempt, checks)
                    : excerpts.prompt(question,targets);
            String instruction = selected.size()>1 || checks.stream().anyMatch(c -> "INVALID_SCHEMA".equals(c.get("code")))
                    ? FIELD_INSTRUCTION : INSTRUCTION;
            if(excerpts!=null){
                audit.put("strategy","SOURCE_EXCERPT");
                instruction=ExcerptSelection.INSTRUCTION;
            }
            try {
                BooleanSupplier cancelled=() -> Thread.currentThread().isInterrupted() || (task!=null && task.cancelled());
                String response;
                if(excerpts!=null || task==null || !task.streamsAnswers() || fallback){
                    response=model.generate(instruction,source,Duration.ofNanos(remaining),cancelled);
                    delivery="NON_STREAM";
                }else{
                    var publisher=new AnswerPublisher(task,attempt);
                    try {
                        response=model.generateAnswer(instruction,source,Duration.ofNanos(remaining),cancelled,publisher::accept);
                        publisher.flush();
                        delivery=publisher.mode;
                    }catch(ResearchModel.StreamingUnsupported unsupported){
                        task.answerFrame("FALLBACK","服务不支持增量输出，已改用非流式生成",attempt);
                        delivery="NON_STREAM";
                        audit.put("status","STREAM_UNSUPPORTED");
                        fallback=true;
                        continue;
                    }
                }
                audit.put("mode",delivery);
                checkpoint(task, "核对回答引句与数值", attempt == 1 ? 60 : 90);
                if (deadline - clock.getAsLong() <= 0) {
                    generationProblem="生成超时，请重试。";
                    audit.put("status", "TIMED_OUT");
                    checks.add(ScientificClaimValidator.reason(attempt, "GENERATION_TIMEOUT", "生成结果到达时共享时间预算已用尽，本次新输出未采纳"));
                    break;
                }
                if (!sourceUnchanged.getAsBoolean()) {
                    audit.put("status", "SOURCE_CHANGED");
                    checks.add(ScientificClaimValidator.reason(attempt, "SOURCE_CHANGED", "生成期间来源修订已变化，本次新输出未采纳"));
                    break;
                }
                var validated = excerpts==null ? validator.validate(response, sources, targets, attempt)
                        : excerpts.validate(response,json,validator,sources,targets,attempt);
                boolean malformed=validated.checks().stream().anyMatch(c ->
                        "INVALID_JSON".equals(c.get("code")) || "INVALID_SCHEMA".equals(c.get("code")));
                generationProblem=malformed ? "回答格式错误，无法完成核验，请重试。" : null;
                audit.put("status", malformed ? "INVALID_RESPONSE" : "COMPLETED");
                audit.put("modelMissing", validated.modelMissing());
                checks.addAll(validated.checks());
                var acceptedChecks = validated.checks().stream().filter(check -> "ACCEPTED".equals(check.get("code"))).toList();
                for (int index = 0; index < validated.accepted().size(); index++) {
                    var claim = validated.accepted().get(index);
                    if (asksPrice && (!MONEY.matcher(claim.quote()).find() || !MONEY.matcher(claim.text()).find())) {
                        var check = acceptedChecks.get(index);
                        check.put("accepted", false);
                        check.put("code", "PRICE_NOT_SUPPORTED");
                        check.put("message", "回答与引句需同时给出可核对的货币金额。");
                        continue;
                    }
                    if (AUTHOR_ONLY.matcher(question).find() && !AUTHOR_ROLE.matcher(question).find()
                            && (BIBLIOGRAPHIC.matcher(question + "\n" + claim.quote()).find()
                                || !ScientificAuthorNames.fromReference(claim.quote()).isEmpty())) {
                        var check = acceptedChecks.get(index);
                        check.put("modelText", claim.text());
                        var spans = ScientificAuthorNames.spansFromReference(claim.quote());
                        if (spans.isEmpty()) {
                            check.put("code", "AUTHOR_NAMES_UNAVAILABLE"); check.put("accepted", false);
                            check.put("message", "引句未提供可按作者年份规则确认的姓名，尚未生成作者名单");
                            continue;
                        }
                        var names = spans.stream().map(ScientificAuthorNames.NameSpan::text).toList();
                        String text = "作者为" + String.join("、", names) + "。";
                        check.put("text", text); check.put("authorNames", names);
                        check.put("projection", "SOURCE_AUTHOR_NAMES");
                        int quoteStart = ((Number) check.get("quoteStart")).intValue();
                        check.put("authorSpans", spans.stream().map(span -> Map.of("text", span.text(),
                                "quoteStart", span.start(), "quoteEnd", span.end(),
                                "sourceStart", quoteStart + span.start(), "sourceEnd", quoteStart + span.end())).toList());
                        claim = new ScientificClaimValidator.Accepted(text, claim.citation(), claim.quote(), claim.paperId());
                    }
                    var verified=acceptedChecks.get(index);
                    QuestionSources.locate(verified,sources.get(claim.citation()-1));
                    if("INDEX_ENTRY".equals(verified.get("projection"))){
                        verified.put("adoptable",false);
                        verified.put("message","索引页码仅供查找，不能作为正文实证。");
                    }
                    accepted.computeIfAbsent(claim.paperId(), ignored -> new ArrayList<>()).add(claim);
                }
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException failed) {
                checkCancellation(task);
                boolean timedOut = deadline - clock.getAsLong() <= 0 || timeout(failed);
                generationProblem=timedOut ? "生成超时，请重试。" : "回答生成失败，请重试。";
                audit.put("status", timedOut ? "TIMED_OUT" : "FAILED");
                audit.put("errorType", failed.getClass().getSimpleName());
                checks.add(ScientificClaimValidator.reason(attempt, timedOut ? "GENERATION_TIMEOUT" : "GENERATION_FAILED",
                        timedOut ? "生成调用超时，已有核验结果已保留" : "生成调用失败，已有核验结果已保留"));
            }
        }
        checkCancellation(task);
        var missing = selected.stream().filter(id -> !accepted.containsKey(id)).toList();
        var failures = generationProblem == null ? List.<String>of()
                : missing.stream().filter(available::contains).toList();
        var paragraphs = new ArrayList<String>();
        for (var row : comparison) {
            String paper = row.get("paperId").toString();
            row.put("answerStatus", accepted.containsKey(paper) ? "ANSWERED"
                    : failures.contains(paper) ? "PROCESSING_FAILED" : "NO_SUPPORTED_CLAIM");
            if (accepted.containsKey(paper)) {
                String heading = selected.size() > 1 ? "### " + row.get("title") + "（" + row.get("sourceVersion") + "）\n\n" : "";
                paragraphs.add(heading + String.join("\n\n", accepted.get(paper).stream().map(ScientificClaimValidator.Accepted::render).toList()));
            }
        }
        if (!accepted.isEmpty() && !missing.isEmpty()) paragraphs.add("部分所选文献尚无通过原文与数值核验的回答，请查看各文献的回答状态。");
        var result = new LinkedHashMap<String,Object>();
        boolean failed=accepted.isEmpty() && !failures.isEmpty();
        String status=accepted.isEmpty() ? (failed ? "FAILED" : "NO_EVIDENCE")
                : (missing.isEmpty() ? "ANSWERED" : "PARTIAL");
        if(excerpts!=null && missing.isEmpty() && !excerpts.comparisonNote().isEmpty()){
            result.put("comparisonNote",excerpts.comparisonNote());
            paragraphs.add(excerpts.comparisonNote());
        }
        result.put("status", status);
        result.put("failedPaperIds", failures);
        String emptyMessage=failed ? generationProblem : "尚无通过原文与数值核验的回答，请查看证据和逐条判定。";
        result.put("answer", accepted.isEmpty() ? emptyMessage : String.join("\n\n", paragraphs));
        result.put("hitPaperIds",retrieved);
        result.put("supportedPaperIds",selected.stream().filter(accepted::containsKey).toList());
        result.put("streamMode",delivery);
        result.put("citations", sources); result.put("comparison", comparison); result.put("missingPaperIds", missing);
        result.put("claimChecks", checks); result.put("generationAttempts", attempts); result.put("actualMode", mode);
        result.put("coverage", Map.of("selectedPaperCount", selected.size(), "answeredPaperCount", accepted.size(), "complete", missing.isEmpty()));
        result.put("generationBudget", Map.of("maxCalls", MAX_GENERATIONS, "callsUsed", attempts.size(), "totalMillis", budget.toMillis()));
        result.put("verification", "引用原文、版本、页码与数值已做机械核验，语义支持仍须核对原文");
        return result;
    }

    // Publish the first meaningful model fragment immediately. Coalesce later fragments to bound database writes.
    private static final class AnswerPublisher {
        final ResearchTasks.TaskContext task;
        final int generation;
        final StringBuilder pending=new StringBuilder();
        String mode="NONE";
        long last;
        AnswerPublisher(ResearchTasks.TaskContext task,int generation){this.task=task;this.generation=generation;}
        void accept(String type,String text){
            if("FALLBACK".equals(type)){
                task.answerFrame(type,text,generation);
                mode="NON_STREAM";
                return;
            }
            if(!"DELTA".equals(type) || ("NONE".equals(mode) && text.isBlank()))return;
            if("NONE".equals(mode) && generation>1)pending.append('\n');
            pending.append(text);
            mode="STREAM";
            if(last==0 || System.nanoTime()-last>=100_000_000L || pending.length()>=128)flush();
        }
        void flush(){
            if(pending.isEmpty())return;
            task.answerFrame("DELTA",pending.toString(),generation);
            pending.setLength(0);
            last=System.nanoTime();
        }
    }

    private static final Pattern PRICE = Pattern.compile("(?i)采购价|购买价|售价|单价|价格|多少钱|多少[美欧]?元|\\bprice\\b|\\b(?:purchase|procurement) costs?\\b|how much .{0,50} cost\\b");
    private static final Pattern MONEY = Pattern.compile("(?i)(?:[$€£¥￥]|\\b(?:USD|CNY|RMB|EUR|GBP)|人民币)\\s*\\d|[\\d零一二三四五六七八九十百千万亿]\\s*(?:[美欧日港]?元|人民币|美元|英镑|USD|CNY|RMB|EUR|GBP|dollars?|euros?|yuan|pounds?)");
    private static final Pattern GPU = Pattern.compile("(?i)gpu|显卡|加速卡|图形处理器");
    private static final Pattern TRAIN = Pattern.compile("(?i)train|训练");
    private static final Pattern OTHER_FIELDS = Pattern.compile("(?i)价格|单价|多少钱|耗时|时间|天数|速度|参数|显存|能耗|效率|成本|费用|price|time|days?|hours?|cost|memory|speed|efficien|\\bsteps?\\b");

    static boolean hardwareQuestion(String question) {
        return GPU.matcher(question).find() && TRAIN.matcher(question).find() && !OTHER_FIELDS.matcher(question).find();
    }

    static String trainingExcerpt(Map<String,Object> source) {
        var sentences = new LinkedHashSet<String>();
        for (String part : source.get("text").toString().split("(?<=[.!?])\\s+|(?<=[。！？])")) {
            if (TRAIN.matcher(part).find() && ScientificNumbers.gpuConfiguration(part)) sentences.add(part.strip());
        }
        return String.join("\n",sentences);
    }

    // Only shorten the model input. Validation and navigation retain the original numbered chunks.
    private static Map<Object,String> hardwareExcerpts(String question,List<Map<String,Object>> sources) {
        if (!hardwareQuestion(question)) return Map.of();
        var chosen = new LinkedHashMap<Object,String>();
        for (var source : sources) {
            String text = trainingExcerpt(source);
            if (!text.isEmpty()) chosen.put(source.get("label"),text);
        }
        return chosen;
    }

    private static String evidence(String question, List<Map<String,Object>> sources, Set<String> targets,
                                    int attempt, List<Map<String,Object>> checks) {
        var content = new StringBuilder("问题：").append(question).append("\n本轮仅回答以下文献：").append(targets).append('\n');
        if (attempt > 1) {
            content.append("这是唯一一次补答。保留此前已核验的文献回答，只补本轮文献。上轮判定如下：\n");
            for (var check : checks) {
                if ("ACCEPTED".equals(check.get("code"))) continue;
                if (check.containsKey("paperId") && !targets.contains(check.get("paperId"))) continue;
                content.append(check.get("code")).append(' ').append(check.get("message")).append('\n');
                if (check.containsKey("text") && !"INVALID_SCHEMA".equals(check.get("code"))) content.append("被拒陈述：").append(check.get("text")).append('\n');
                if (check.containsKey("unsupportedNumbers")) content.append("引句未支持的数字：").append(check.get("unsupportedNumbers")).append('\n');
                if (check.containsKey("unsupportedRoles")) content.append("引句未支持的指标或单位：").append(check.get("unsupportedRoles")).append('\n');
            }
            content.append("上述判定与被拒陈述用于修正，不能作为事实证据。删去问题未要求的背景信息，或复制能支持保留事实的完整原句。\n");
        }
        var excerpts = hardwareExcerpts(question, sources);
        var focused = new HashSet<Object>();
        for (var source : sources) if (excerpts.containsKey(source.get("label"))) focused.add(source.get("paperId"));
        for (var source : sources) if (targets.contains(source.get("paperId").toString())) {
            if (focused.contains(source.get("paperId")) && !excerpts.containsKey(source.get("label"))) continue;
            content.append("\n[").append(source.get("label")).append("] paperId=").append(source.get("paperId"))
                    .append(" 标题=").append(source.get("title")).append(" 可信源版本=").append(Objects.toString(source.get("sourceVersion"), "未标注"))
                    .append(" 物理页码=").append(source.get("page")).append('\n').append(excerpts.getOrDefault(source.get("label"),source.get("text").toString())).append('\n');
        }
        return content.toString();
    }

    private static void checkpoint(ResearchTasks.TaskContext task, String step, int progress) {
        checkCancellation(task);
        if (task != null) task.checkpoint(step, progress);
    }

    private static void checkCancellation(ResearchTasks.TaskContext task) {
        if (Thread.currentThread().isInterrupted() || (task != null && task.cancelled())) throw new CancellationException();
    }

    private static boolean timeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof java.net.http.HttpTimeoutException || cause instanceof java.net.SocketTimeoutException
                    || cause instanceof java.util.concurrent.TimeoutException) return true;
        return false;
    }
}
