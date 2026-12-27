package com.cupk.research.core;

import java.util.*;

/** Store immutable copies before a successful edit can hide the previous text. */
public final class ArtifactHistory {
    private static final String KIND = "artifact_history";
    private ArtifactHistory() {}

    private static String key(String project, String id, int rev) {
        return VerificationEngine.key(KIND, project, id, Integer.toString(rev));
    }

    static void capture(ResearchStore store, String project, Map<String,Object> previous) {
        String id = key(project, previous.get("id").toString(), ((Number)previous.get("revision")).intValue());
        if (store.find(project, KIND, id) == null)
            store.put(project, KIND, id, Map.of("snapshot", previous));
    }

    // Earlier installations may only have the current revision. Never infer an absent snapshot.
    public static List<Map<String,Object>> previous(ResearchStore store, String project, String id) {
        var current = store.get(project, "artifact", id);
        var result = new ArrayList<Map<String,Object>>();
        for (int i = ((Number)current.get("revision")).intValue() - 1; i > 0; i--) {
            var entry = store.find(project, KIND, key(project, id, i));
            if (entry == null) break;
            var snapshot = new LinkedHashMap<>(ResearchOperations.map(entry, "snapshot"));
            if (!id.equals(snapshot.get("id")) || !project.equals(snapshot.get("projectId"))
                    || !Objects.equals(i, snapshot.get("revision"))) continue;
            snapshot.put("readOnly", true);
            snapshot.put("adoptable", false);
            snapshot.put("verificationStatus", "REVIEW_REQUIRED");
            snapshot.put("verificationNote", "历史修订仅供回看，引用前须重新核验。");
            result.add(snapshot);
        }
        return List.copyOf(result);
    }
}
