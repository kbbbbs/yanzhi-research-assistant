package com.cupk.research.documents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.regex.Pattern;

/** Decisions contain visible model claims and source anchors, never private model reasoning. */
final class ScientificClaimValidator {
    private static final Pattern PAGE = Pattern.compile("第\\s*(\\d+)\\s*页|\\bpage\\s+(\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARXIV = Pattern.compile("(?i)(?:arxiv\\s*:?\\s*)?\\d{4}\\.\\d{4,5}v\\d+");
    private static final Pattern SHORT_VERSION = Pattern.compile("(?i)(?<![a-z0-9])v\\d+(?![a-z0-9])");
    private static final String ORDINAL = "[0-9零〇一二两三四五六七八九十百千万]+";
    private static final Pattern ORDINAL_VERSION = Pattern.compile("第\\s*(" + ORDINAL + ")\\s*(?:个\\s*)?(?:版本|版)|版本\\s*(" + ORDINAL + ")");

    record Accepted(String text, int citation, String quote, String paperId) {
        String render() { return text + " [" + citation + "]\n> " + quote.replace("\n", "\n> "); }
    }
    record Result(List<Accepted> accepted, List<Map<String,Object>> checks, List<String> modelMissing) { }

    private final ObjectMapper json;

    ScientificClaimValidator(ObjectMapper json) { this.json = json; }

    Result validate(String response, List<Map<String,Object>> sources, Set<String> allowedPapers, int attempt) {
        var accepted = new ArrayList<Accepted>();
        var checks = new ArrayList<Map<String,Object>>();
        var missing = new ArrayList<String>();
        JsonNode root;
        try {
            root = json.readTree(Objects.toString(response, "").strip().replaceAll("^```(?:json)?\\s*|\\s*```$", ""));
        } catch (Exception invalid) {
            checks.add(reason(attempt, "INVALID_JSON", "模型结果无法解析为JSON"));
            return new Result(accepted, checks, missing);
        }
        if (root == null || !root.isObject() || !root.path("claims").isArray()) {
            checks.add(reason(attempt, "INVALID_SCHEMA", "模型结果缺少claims数组"));
            return new Result(accepted, checks, missing);
        }
        for (var item : root.path("missing")) if (item.isTextual()) missing.add(item.asText().substring(0, Math.min(400, item.asText().length())));
        int position = 0;
        for (var claim : root.path("claims")) {
            position++;
            var check = reason(attempt, "INVALID_CLAIM", "陈述或引句缺失，或引用编号无效");
            check.put("claimIndex", position);
            String text = claim.path("text").asText("").strip();
            String submittedQuote = claim.path("quote").asText("").strip();
            int citation = claim.path("citation").asInt(0);
            check.put("text", text); check.put("submittedQuote", submittedQuote); check.put("citation", citation);
            checks.add(check);
            if (!claim.path("citation").isIntegralNumber() || !claim.path("citation").canConvertToInt()
                    || citation < 1 || citation > sources.size()) {
                reject(check, "CITATION_OUT_OF_RANGE", "引用编号超出固定证据范围");
                continue;
            }
            var source = sources.get(citation - 1);
            String paperId = source.get("paperId").toString();
            for (String field : List.of("paperId", "sourceVersion", "documentVersion", "parseRevision", "indexVersion", "page", "blockId", "id"))
                if (source.containsKey(field)) check.put(field, source.get(field));
            if (!allowedPapers.contains(paperId)) {
                reject(check, "OUT_OF_SCOPE_CITATION", "补答引用了本轮范围以外的文献");
                continue;
            }
            if (com.cupk.research.core.ResearchModel.isAnswerTemplate(text,submittedQuote)) {
                reject(check,"INVALID_SCHEMA","模型返回了格式示例，请改用本篇原文作答");
                continue;
            }
            if (text.isEmpty() || submittedQuote.length() < 5) continue;
            if (claim.has("paperId") && !paperId.equals(claim.path("paperId").asText())) {
                reject(check, "PAPER_MISMATCH", "陈述文献与引用所属文献不一致");
                continue;
            }
            String scientificText = verifiedMetadata(text, claim, source);
            if (scientificText == null) {
                reject(check, "SOURCE_VERSION_MISMATCH", "陈述的版本与可信来源版本不一致或无法核实");
                continue;
            }
            String withoutPages = verifiedPages(scientificText, source);
            if (withoutPages == null) {
                reject(check, "PAGE_MISMATCH", "陈述的物理页码与引用页码不一致");
                continue;
            }
            String sourceText = Objects.toString(source.get("text"), "");
            var match = ScientificQuoteMatcher.find(sourceText, submittedQuote);
            if (match == null) {
                reject(check, "QUOTE_NOT_FOUND", "引句无法逐字或经可回映射排版规范化定位到来源");
                continue;
            }
            check.put("quote", match.original()); check.put("quoteStart", match.start()); check.put("quoteEnd", match.end());
            check.put("matchMethod", match.method());
            var unsupported = ScientificNumbers.unsupported(withoutPages, match.original());
            if (!unsupported.isEmpty()) {
                check.put("unsupportedNumbers", unsupported);
                reject(check, "NUMBER_UNSUPPORTED", "陈述包含引句未支持的科学数字");
                continue;
            }
            var unsupportedRoles = ScientificNumbers.unsupportedRoles(withoutPages, match.original());
            if (!unsupportedRoles.isEmpty()) {
                check.put("unsupportedRoles", unsupportedRoles);
                reject(check, "NUMBER_ROLE_MISMATCH", "数字与已识别指标、单位或GPU型号的对应关系缺少引句支持");
                continue;
            }
            reject(check, "ACCEPTED", "引句已定位，版本、页码及科学数字通过机械核验");
            accepted.add(new Accepted(text, citation, match.original(), paperId));
        }
        if (position == 0) checks.add(reason(attempt, "NO_CLAIMS", "模型未生成事实陈述"));
        return new Result(accepted, checks, missing);
    }

    private static String verifiedMetadata(String text, JsonNode claim, Map<String,Object> source) {
        String known = normalizeVersion(Objects.toString(source.get("sourceVersion"), ""));
        if (claim.hasNonNull("sourceVersion") && !versionMatches(claim.path("sourceVersion").asText(), known)) return null;
        var full = ARXIV.matcher(text);
        var replaced = new StringBuilder();
        while (full.find()) {
            if (!versionMatches(full.group(), known)) return null;
            full.appendReplacement(replaced, "");
        }
        full.appendTail(replaced);
        var shortVersion = SHORT_VERSION.matcher(replaced);
        var scientific = new StringBuilder();
        while (shortVersion.find()) {
            String vicinity = replaced.substring(Math.max(0, shortVersion.start() - 12), Math.min(replaced.length(), shortVersion.end() + 12)).toLowerCase(Locale.ROOT);
            if (vicinity.contains("版本") || vicinity.contains("version")) {
                if (!versionMatches(shortVersion.group(), known)) return null;
                shortVersion.appendReplacement(scientific, "");
            }
        }
        shortVersion.appendTail(scientific);
        var ordinal = ORDINAL_VERSION.matcher(scientific);
        var withoutVersions = new StringBuilder();
        while (ordinal.find()) {
            String value = ordinal.group(1) == null ? ordinal.group(2) : ordinal.group(1);
            String number = ScientificNumbers.integerLiteral(value);
            if (number.isEmpty() || !versionMatches("v" + number, known)) return null;
            ordinal.appendReplacement(withoutVersions, "");
        }
        ordinal.appendTail(withoutVersions);
        return withoutVersions.toString();
    }

    private static String normalizeVersion(String version) { return version.strip().toLowerCase(Locale.ROOT).replaceFirst("^arxiv\\s*:?\\s*", ""); }

    private static boolean versionMatches(String claimed, String known) {
        String value = normalizeVersion(claimed);
        return !known.isBlank() && (known.equals(value) || (value.matches("v\\d+") && known.endsWith(value)));
    }

    private static String verifiedPages(String text, Map<String,Object> source) {
        String page = Objects.toString(source.get("page"), "");
        var pages = PAGE.matcher(text);
        var scientific = new StringBuilder();
        while (pages.find()) {
            String claimed = pages.group(1) == null ? pages.group(2) : pages.group(1);
            if (!page.equals(claimed)) return null;
            pages.appendReplacement(scientific, "");
        }
        pages.appendTail(scientific);
        return scientific.toString();
    }

    static Map<String,Object> reason(int attempt, String code, String message) {
        var check = new LinkedHashMap<String,Object>();
        check.put("attempt", attempt); check.put("code", code); check.put("message", message);
        return check;
    }

    private static void reject(Map<String,Object> check, String code, String message) {
        check.put("code", code); check.put("message", message); check.put("accepted", "ACCEPTED".equals(code));
    }
}
