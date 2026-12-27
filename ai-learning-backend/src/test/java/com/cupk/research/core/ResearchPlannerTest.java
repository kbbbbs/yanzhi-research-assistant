package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ResearchPlannerTest {
    @Test void plansOnlyAllowedToolsAndRequiresSourcesBeforeAnalysis() {
        var model = mock(ResearchModel.class);
        var planner = new ResearchPlanner(model, new ObjectMapper());
        when(model.plan(anyString(), anyString())).thenReturn("{\"steps\":[\"search\",\"review\"]}");
        assertEquals(List.of("search", "parse", "review"), planner.plan(Map.of("topic", "attention")));
        when(model.plan(anyString(), anyString())).thenReturn("{\"steps\":[\"shell\"]}");
        assertThrows(IllegalArgumentException.class, () -> planner.plan(Map.of("topic", "attention")));
        when(model.plan(anyString(), anyString())).thenReturn("{\"steps\":[\"review\",\"parse\"]}");
        assertThrows(IllegalArgumentException.class, () -> planner.plan(Map.of("topic", "attention", "paperIds", List.of("a"))));
    }
}
