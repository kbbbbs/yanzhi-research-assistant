package com.cupk.research.analysis;

import java.util.*;
import java.util.regex.Pattern;
import com.cupk.research.documents.ScholarlyStructureParser;

/** Directed bibliographic graph. Only explicit reference identity creates an edge. */
public final class CitationGraph {
    private CitationGraph() { }
    private static final Pattern AUTHOR_TITLE_YEAR = Pattern.compile(
            "^[^.。]{1,250}[.。]\\h*([^.。]{1,350})[.。]\\h*(?:18|19|20)\\d{2}[a-z]?[.。]?\\h*$");
    private static final Pattern DOI_PREFIX = Pattern.compile("^(?:https?://(?:dx\\.)?doi\\.org/|doi:\\s*)", Pattern.CASE_INSENSITIVE);

    public static Map<String,Object> build(List<Map<String,Object>> papers) {
        if (papers.size() > 500) throw new IllegalArgumentException("引用图最多包含500篇论文");
        Map<String,Integer> ids = new LinkedHashMap<>();
        Map<String,List<Integer>> identities = new HashMap<>();
        for (int i = 0; i < papers.size(); i++) {
            String id = text(papers.get(i), "id");
            if (id.isBlank() || ids.putIfAbsent(id, i) != null) throw new IllegalArgumentException("论文ID缺失或重复");
            for (String key : keys(papers.get(i))) identities.computeIfAbsent(key, unused -> new ArrayList<>()).add(i);
        }
        List<Set<Integer>> adjacency = new ArrayList<>();
        for (int i = 0; i < papers.size(); i++) adjacency.add(new LinkedHashSet<>());
        List<Map<String,Object>> edges = new ArrayList<>();
        List<Map<String,Object>> unresolved = new ArrayList<>();
        Set<String> emitted = new HashSet<>();
        for (int source = 0; source < papers.size(); source++) {
            Map<String,Object> paper = papers.get(source);
            for (Map<String,Object> reference : maps(paper.get("references"))) {
                Set<Integer> matches = new LinkedHashSet<>();
                String matchKind = "";
                for (String key : keys(reference)) {
                    List<Integer> found = identities.getOrDefault(key, List.of());
                    if (!found.isEmpty()) {
                        matches.addAll(found);
                        matchKind = key.substring(0, key.indexOf(':'));
                        break;
                    }
                }
                matches.removeIf(target -> !compatibleStrongIdentity(reference, papers.get(target)));
                if (matches.isEmpty()) {
                    String printed = text(reference, "raw");
                    String raw = normalizedTitle(printed);
                    var fields = AUTHOR_TITLE_YEAR.matcher(printed);
                    String exactTitle = fields.matches() ? normalizedTitle(fields.group(1)) : "";
                    for (int target = 0; target < papers.size(); target++) {
                        var targetPaper = papers.get(target);
                        String title = normalizedTitle(ScholarlyStructureParser.printedTitle(text(targetPaper, "title")));
                        boolean printedMatch = (title.length() >= 6 && title.equals(exactTitle))
                                || (title.length() >= 16 && raw.contains(title));
                        if (printedMatch && compatibleStrongIdentity(reference, targetPaper)) matches.add(target);
                    }
                    if (!matches.isEmpty()) matchKind = "EXACT_TITLE_IN_REFERENCE";
                }
                if (matches.size() != 1) {
                    unresolved.add(Map.of("paperId", text(paper,"id"), "referenceId", text(reference,"id"), "raw", text(reference,"raw"), "reason", matches.isEmpty() ? "NOT_IN_SELECTED_CORPUS" : "AMBIGUOUS_IDENTITY"));
                    continue;
                }
                int target = matches.iterator().next();
                if (target == source) continue;
                String pair = source + ":" + target;
                if (!emitted.add(pair)) continue;
                adjacency.get(source).add(target);
                var evidence = new LinkedHashMap<>(reference);
                evidence.put("paperId", text(paper,"id"));
                for (String version : List.of("documentVersion", "parseRevision", "indexVersion", "sourceVersion"))
                    if (paper.containsKey(version)) evidence.put(version, paper.get(version));
                edges.add(Map.of("source", text(paper,"id"), "target", text(papers.get(target),"id"), "relation", "CITES", "match", matchKind, "evidence", evidence));
            }
        }
        double[] rank = pageRank(adjacency);
        double[] centrality = betweenness(adjacency);
        int[] in = new int[papers.size()];
        for (Set<Integer> links : adjacency) for (int target : links) in[target]++;
        List<Map<String,Object>> nodes = new ArrayList<>();
        for (int i = 0; i < papers.size(); i++) {
            var node = new LinkedHashMap<String,Object>();
            node.put("id", text(papers.get(i),"id")); node.put("label", text(papers.get(i),"title"));
            Object year = papers.get(i).get("year");
            if (year == null && papers.get(i).get("metadata") instanceof Map<?,?> metadata) year = metadata.get("year");
            node.put("year", year == null ? "" : year);
            node.put("rank", rank[i]); node.put("betweenness", centrality[i]);
            node.put("inDegree", in[i]); node.put("outDegree", adjacency.get(i).size());
            node.put("role", centrality[i] > 0 ? "BRIDGE" : in[i] > 0 ? "FOUNDATION_CANDIDATE" : "PERIPHERAL");
            nodes.add(node);
        }
        nodes.sort(Comparator.<Map<String,Object>>comparingDouble(n -> ((Number)n.get("rank")).doubleValue()).reversed().thenComparing(n -> n.get("id").toString()));
        return Map.of("nodes", nodes, "edges", edges, "unresolvedReferences", unresolved,
                "algorithm", Map.of("pageRankDamping", .85, "pageRankTolerance", 1e-10, "betweenness", "directed Brandes, normalized"));
    }

    static double[] pageRank(List<Set<Integer>> adjacency) {
        int n = adjacency.size();
        double[] rank = new double[n];
        if (n == 0) return rank;
        Arrays.fill(rank, 1.0 / n);
        for (int iteration = 0; iteration < 500; iteration++) {
            double dangling = 0;
            for (int i = 0; i < n; i++) if (adjacency.get(i).isEmpty()) dangling += rank[i];
            double[] next = new double[n];
            Arrays.fill(next, (1 - .85) / n + .85 * dangling / n);
            for (int i = 0; i < n; i++) for (int target : adjacency.get(i)) next[target] += .85 * rank[i] / adjacency.get(i).size();
            double delta = 0;
            for (int i = 0; i < n; i++) delta += Math.abs(next[i] - rank[i]);
            rank = next;
            if (delta < 1e-10) break;
        }
        return rank;
    }

    private static double[] betweenness(List<Set<Integer>> adjacency) {
        int n = adjacency.size();
        double[] result = new double[n];
        for (int source = 0; source < n; source++) {
            List<List<Integer>> predecessors = new ArrayList<>();
            for (int i = 0; i < n; i++) predecessors.add(new ArrayList<>());
            int[] distance = new int[n]; Arrays.fill(distance, -1); distance[source] = 0;
            double[] count = new double[n]; count[source] = 1;
            ArrayDeque<Integer> queue = new ArrayDeque<>(); queue.add(source);
            List<Integer> stack = new ArrayList<>();
            while (!queue.isEmpty()) {
                int vertex = queue.remove(); stack.add(vertex);
                for (int target : adjacency.get(vertex)) {
                    if (distance[target] < 0) { distance[target] = distance[vertex] + 1; queue.add(target); }
                    if (distance[target] == distance[vertex] + 1) { count[target] += count[vertex]; predecessors.get(target).add(vertex); }
                }
            }
            double[] dependency = new double[n];
            for (int index = stack.size() - 1; index >= 0; index--) {
                int target = stack.get(index);
                for (int prior : predecessors.get(target)) dependency[prior] += count[prior] / count[target] * (1 + dependency[target]);
                if (target != source) result[target] += dependency[target];
            }
        }
        if (n > 2) for (int i = 0; i < n; i++) result[i] /= (n - 1.0) * (n - 2.0);
        return result;
    }

    static List<String> keys(Map<String,Object> record) {
        var merged = new LinkedHashMap<>(record);
        if (record.get("metadata") instanceof Map<?,?> metadata) metadata.forEach((k,v) -> merged.putIfAbsent(k.toString(), v));
        List<String> keys = new ArrayList<>();
        String doi = DOI_PREFIX.matcher(text(merged,"doi").strip()).replaceFirst("").toLowerCase(Locale.ROOT).replaceAll("[.,;]+$", "");
        String arxiv = text(merged,"arxivId").replaceAll("(?i)^.*arxiv\\.org/(?:abs|pdf)/", "").replaceAll("(?i)\\.pdf$", "").replaceAll("v\\d+$", "").toLowerCase(Locale.ROOT);
        String title = normalizedTitle(ScholarlyStructureParser.printedTitle(text(merged, "title")));
        if (!doi.isBlank()) keys.add("doi:" + doi);
        if (!arxiv.isBlank()) keys.add("arxiv:" + arxiv);
        if (!title.isBlank()) keys.add("title:" + title);
        return keys;
    }

    private static boolean compatibleStrongIdentity(Map<String,Object> reference, Map<String,Object> paper) {
        var expected = keys(reference).stream().filter(key -> !key.startsWith("title:")).toList();
        var actual = keys(paper).stream().filter(key -> !key.startsWith("title:")).toList();
        for (String key : expected) {
            String type = key.substring(0, key.indexOf(':') + 1);
            if (actual.stream().anyMatch(candidate -> candidate.startsWith(type)) && !actual.contains(key)) return false;
        }
        return true;
    }

    private static String normalizedTitle(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    static String text(Map<String,Object> value, String key) { return Objects.toString(value.get(key), ""); }
    @SuppressWarnings("unchecked") static List<Map<String,Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        return list.stream().filter(Map.class::isInstance).map(item -> (Map<String,Object>) item).toList();
    }
}
