package com.cupk.research.core;

import com.cupk.research.analysis.ResearchAnalysis;
import com.cupk.research.documents.ResearchDocuments;
import com.cupk.research.documents.ResearchPageOcrRepair;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SelectedScopeTest {
    @TempDir Path tmp;
    @Test void legacyAnalysisNeverReadsUnselectedPapersEvenWhenTheyContainLaterEvidence() {
        var store=mock(ResearchStore.class);
        var model=mock(ResearchModel.class);
        var paper=Map.<String,Object>of("id","A","year",2018,"status","READY","blocks",
                List.of(Map.of("id","a","page",1,"text","Future work will study local attention.")));
        var hidden=Map.<String,Object>of("id","B","year",2019,"status","READY","blocks",
                List.of(Map.of("id","b","text","Unselected experiment.")));
        when(store.list("P","paper")).thenReturn(List.of(paper,hidden));
        when(store.get("P","paper","A")).thenReturn(paper);
        when(store.put(eq("P"),eq("artifact"),isNull(),anyMap())).thenAnswer(i->i.getArgument(3));
        new ResearchAnalysis(store,model,"python","unused").futureWork("P", List.of("A"),"");
        verify(store,never()).list("P","paper");
        verifyNoInteractions(model);
    }

    @Test void archivedInputIsNotANewAnalysisSource() {
        var store=mock(ResearchStore.class);
        when(store.get("P","paper","A")).thenReturn(Map.of("id","A","status","READY","archived",true));
        var analysis=new ResearchAnalysis(store,mock(ResearchModel.class),"python","unused");
        assertThrows(IllegalArgumentException.class,()->analysis.futureWork("P",List.of("A"),""));
        verify(store,never()).put(anyString(),eq("artifact"),any(),anyMap());
    }

    @Test void indexIdentityChangesRequireConfirmationButRebuildCountsDoNot() {
        var p=new HashMap<String,Object>(Map.of("sha256","a","parseRevision",2,"indexVersion","v1","indexRevision",3));
        var pin=ResearchOperations.pin(p);
        p.put("indexRevision",4);
        assertEquals(pin,ResearchOperations.pin(p));
        p.put("indexVersion","v2");
        assertNotEquals(pin,ResearchOperations.pin(p));
    }

    @Test void rejectOldExplicitAutoAndSavedFuturePlansBeforeTheirFirstSearch() {
        var store=new ResearchStore(new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","")),
                new ObjectMapper(),tmp.toString());
        store.initialize();
        var auth=mock(ResearchAuth.class);
        var discovery=mock(ResearchDiscovery.class);
        var planner=mock(ResearchPlanner.class);
        var analysis=mock(ResearchAnalysis.class);
        var tasks=new ResearchTasks(store,auth);
        var steps=List.of("search","parse","future");
        when(planner.plan(anyMap())).thenReturn(steps);
        try {
            new ResearchOperations(store,tasks,mock(ResearchDocuments.class),analysis,discovery,
                    auth,planner,mock(ResearchPageOcrRepair.class)).register();
            for(String mode:List.of("explicit","auto","saved")) {
                String project=store.createProject(1,mode).get("id").toString();
                Map<String,Object> input=switch(mode) {
                    case "explicit" -> Map.of("steps",steps);
                    case "auto" -> Map.of("autoPlan",true);
                    default -> Map.of("topic","saved");
                };
                var task=tasks.submit(project,1,"run",input);
                String id=task.get("id").toString();
                if(mode.equals("saved")) tasks.update(project,id,Map.of("plan",steps));
                assertTimeoutPreemptively(Duration.ofSeconds(5),()->{
                    while(Set.of("QUEUED","RUNNING").contains(store.get(project,"task",id).get("status"))) {
                        tasks.dispatch();
                        Thread.sleep(20);
                    }
                });
                verifyNoInteractions(discovery,analysis);
                assertEquals("WAITING_INPUT",store.get(project,"task",id).get("status"));
            }
        } finally { tasks.close(); }
    }
}
