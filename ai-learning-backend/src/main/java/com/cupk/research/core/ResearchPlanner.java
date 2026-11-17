package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class ResearchPlanner {
    private final ResearchModel model;
    private final ObjectMapper json;
    public ResearchPlanner(ResearchModel model, ObjectMapper json) { this.model = model; this.json = json; }

    public List<String> plan(Map<String,Object> input) {
        String result = model.plan("为科研助手规划任务。仅返回JSON {\"steps\":[...]}。可用步骤search,parse,compare,graph,review,future,write。"
                + "有选定论文时使用它们，没有论文时先search。parse须在其他分析前。每步最多一次，只包含完成目标所需步骤。", ResearchOperations.string(input, "topic") + "\n选定论文数=" + ResearchOperations.ids(input).size());
        try {
            var node = json.readTree(result.strip().replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", ""));
            var steps = new ArrayList<String>();
            for (var step : node.path("steps")) {
                String value = step.asText();
                if (!Set.of("search", "parse", "compare", "graph", "review", "future", "write").contains(value) || steps.contains(value))
                    throw new IllegalArgumentException("规划包含无效或重复工具");
                steps.add(value);
            }
            if (steps.isEmpty() || steps.size() > 7) throw new IllegalArgumentException("规划未返回可执行步骤");
            if (ResearchOperations.ids(input).isEmpty() && !steps.getFirst().equals("search")) throw new IllegalArgumentException("缺少检索步骤");
            if (!steps.contains("parse")) steps.add(steps.getFirst().equals("search") ? 1 : 0, "parse");
            if (steps.indexOf("parse") > (steps.contains("search") ? 1 : 0)) throw new IllegalArgumentException("解析步骤必须位于科研分析之前");
            return steps;
        } catch (IllegalArgumentException failure) { throw failure; }
        catch (Exception failure) { throw new IllegalArgumentException("规划结果格式无效，请重试或选择具体步骤"); }
    }
}
