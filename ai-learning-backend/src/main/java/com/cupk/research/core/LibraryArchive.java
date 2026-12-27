package com.cupk.research.core;

import java.util.*;

import static com.cupk.research.core.ResearchOperations.*;

/** Count each execution, artifact or draft once even if it contains many copies of a quote. */
final class LibraryArchive {
    private LibraryArchive() {}

    static Map<String,Object> impact(ResearchStore store,String project,String id) {
        var paper=store.get(project,"paper",id);
        var version=new LinkedHashMap<String,Object>();
        for (String key:List.of("id","revision","title","documentVersion","sourceVersion","parseRevision","sha256"))
            if (paper.containsKey(key)) version.put(key,paper.get(key));
        var plans=new HashSet<String>();
        for (var plan:store.list(project,"verification_plan"))
            if (references(plan,id)) plans.add(string(plan,"id"));
        long executions=store.list(project,"task").stream()
                .filter(row->plans.contains(string(map(row,"input"),"planId")) || references(row,id)).count();
        long artifacts=store.list(project,"artifact").stream().filter(row->references(row,id)).count();
        long drafts=store.list(project,"draft_history").stream()
                .map(row->map(row,"snapshot")).filter(row->references(row,id))
                .map(row->string(row,"id")).filter(key->!key.isBlank()).distinct().count();
        return Map.of("versions",List.of(version),"executions",executions,"artifacts",artifacts,
                "drafts",drafts,"historyCount",executions+artifacts+drafts,"canRestore",false);
    }

    private static boolean references(Object value,String id) {
        if (value instanceof Collection<?> list) return list.stream().anyMatch(item->references(item,id));
        if (!(value instanceof Map<?,?> row)) return false;
        for (var entry:row.entrySet()) {
            var item=entry.getValue();
            switch (entry.getKey().toString()) {
                case "versionId","paperId","sourcePaperId","sourceVersionId" -> { if(id.equals(item)) return true; }
                case "paperIds","versionIds","importedPaperIds","inputIds" -> {
                    if(item instanceof List<?> ids && ids.contains(id)) return true;
                }
                case "resolvedSourceVersions","sourceVersions" -> {
                    if(item instanceof Map<?,?> versions && versions.containsKey(id)) return true;
                }
                default -> { if(references(item,id)) return true; }
            }
        }
        return false;
    }
}
