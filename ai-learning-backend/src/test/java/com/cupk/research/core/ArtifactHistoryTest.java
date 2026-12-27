package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ArtifactHistoryTest {
    @Test void preservesOldTextWithoutGrantingOldVerificationOrCrossProjectAccess(@TempDir Path temp) {
        var db=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        var store=new ResearchStore(new JdbcTemplate(db),new ObjectMapper(),temp.toString());
        store.initialize();
        String project=store.createProject(1,"History").get("id").toString();
        String other=store.createProject(2,"Elsewhere").get("id").toString();
        var item=store.put(project,"artifact",null,Map.of("type","review","content","first","verificationStatus","VERIFIED","adoptable",true));
        String id=item.get("id").toString();
        store.editArtifact(project,id,1,"second");
        assertThrows(ResponseStatusException.class,()->store.editArtifact(project,id,1,"stale"));
        store.editArtifact(project,id,2,"third");
        var rows=ArtifactHistory.previous(store,project,id);
        assertEquals(List.of("second","first"),rows.stream().map(r->r.get("content")).toList());
        assertEquals(List.of(2,1),rows.stream().map(r->r.get("revision")).toList());
        for(var row:rows){
            assertEquals(true,row.get("readOnly"));
            assertEquals(false,row.get("adoptable"));
            assertEquals("REVIEW_REQUIRED",row.get("verificationStatus"));
            assertEquals(id,row.get("id"));
        }
        assertThrows(ResponseStatusException.class,()->ArtifactHistory.previous(store,other,id));
        assertEquals("third",store.get(project,"artifact",id).get("content"));
    }
}
