package com.cupk.research;

import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.ResearchStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit IT only. Stream synthetic bytes to the loopback server without a 201 MiB heap allocation. */
@SpringBootTest(classes=ResearchApplication.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"spring.config.name=application-research","server.address=127.0.0.1",
                "spring.datasource.url=jdbc:h2:mem:v11multipart;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "spring.sql.init.mode=never","spring.ai.openai.api-key=NOT_CONFIGURED",
                "research.jwt-secret=scope-local-test-only-secret-longer-than-thirty-two",
                "research.bootstrap-password=fixture-only","research.storage=target/v11-multipart/files",
                "research.grobid-url="})
class MixedMultipartIT {
    @LocalServerPort int port;
    @Autowired ResearchAuth auth;
    @Autowired ResearchStore store;
    @Autowired ObjectMapper json;

    @Test void aSingleOversizedPdfDoesNotHideTheValidSibling() throws Exception {
        String project=store.createProject(2,"mixed upload").get("id").toString();
        var uri=URI.create("http://127.0.0.1:"+port+"/api/research/projects/"+project+"/papers");
        var conn=(HttpURLConnection)uri.toURL().openConnection(Proxy.NO_PROXY);
        try {
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(90000);
            conn.setInstanceFollowRedirects(false);
            conn.setDoOutput(true);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization","Bearer "+auth.login("teacher","fixture-only").get("token"));
            conn.setRequestProperty("Content-Type","multipart/form-data; boundary=v11-fixture");
            String marker="--v11-fixture\r\nContent-Disposition: form-data; name=\"files\"; filename=\"";
            byte[] head=(marker+"oversize.pdf\"\r\nContent-Type: application/pdf\r\n\r\n").getBytes(UTF_8);
            byte[] tail=("\r\n"+marker+"ok.txt\"\r\nContent-Type: text/plain\r\n\r\nvalid document\r\n--v11-fixture--\r\n").getBytes(UTF_8);
            byte[] chunk=new byte[1024*1024];
            conn.setFixedLengthStreamingMode(head.length+201L*chunk.length+tail.length);
            try(var out=conn.getOutputStream()){
                out.write(head);
                for(int i=0;i<201;i++)out.write(chunk);
                out.write(tail);
            }
            assertEquals(200,conn.getResponseCode());
            try(var in=conn.getInputStream()){
                var res=json.readTree(in);
                assertEquals("REJECTED",res.at("/receipts/0/status").asText());
                assertEquals("ACCEPTED",res.at("/receipts/1/status").asText());
                assertEquals(1,res.get("papers").size());
                assertEquals(1,res.get("tasks").size());
            }
        }finally{conn.disconnect();}
    }
}
