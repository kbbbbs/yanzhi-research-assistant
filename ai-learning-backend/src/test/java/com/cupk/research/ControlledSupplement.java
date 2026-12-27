package com.cupk.research;

import com.cupk.research.core.SupplementSearch;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The D06 provider exists only on the test classpath. It can serve only the synthetic originals. */
@TestConfiguration
public class ControlledSupplement {
    /** Optional offline browser harness. The normal service never installs this configuration. */
    public static void main(String[] args) {
        var app=new org.springframework.boot.SpringApplication(ResearchApplication.class,ControlledSupplement.class);
        app.setDefaultProperties(Map.of("spring.config.name","application-research"));
        app.run(args);
    }

    @Bean @Primary
    Provider controlledProvider(ObjectMapper json) throws Exception {return new Provider(json);}

    public static final class Provider implements SupplementSearch.Transport, AutoCloseable {
        private final HttpServer server;
        private final HttpClient client=HttpClient.newHttpClient();
        private final ObjectMapper json;
        final List<String> requests=new CopyOnWriteArrayList<>();
        volatile java.util.concurrent.Callable<Void> beforeSearch;

        Provider(ObjectMapper json) throws Exception {
            this.json=json;
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                try(exchange){
                    String path=exchange.getRequestURI().getPath();
                    String query=URLDecoder.decode(Objects.toString(exchange.getRequestURI().getRawQuery(),""),UTF_8);
                    requests.add(path+query);
                    byte[] response;
                    if(path.equals("/search") && Set.of("audio local attention","audio split B","audio duplicates").contains(query)){
                        String target=query.endsWith("B")?"D2B":"D2";
                        String sha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes("D1")));
                        var results=List.of(
                                Map.of("id","D1","sha256",sha,"title","D1","pdfUrl","https://example.org/D1","filename","D1.txt"),
                                Map.of("id",target,"title",target,"pdfUrl","https://example.org/"+target,"filename",target+".txt"));
                        response=json.writeValueAsBytes(query.endsWith("duplicates")?results.subList(0,1):results);
                    } else if(Set.of("/D2","/D2B").contains(path)) response=bytes(path.substring(1));
                    else {exchange.sendResponseHeaders(403,-1);return;}
                    exchange.sendResponseHeaders(200,response.length);
                    exchange.getResponseBody().write(response);
                    // Optional synthetic-only receipt for the separate offline browser run.
                    String log=System.getProperty("research.test.d06.receipt");
                    if(log!=null) {
                        String record=json.writeValueAsString(Map.of("method",exchange.getRequestMethod(),
                                "path",path,"query",query,"status",200,"bytes",response.length,"responseSha256",
                                HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(response))))+"\n";
                        java.nio.file.Files.writeString(java.nio.file.Path.of(log),record,
                                java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);
                    }
                } catch(Exception problem) {throw new java.io.IOException(problem);}
            });
            server.start();
        }
        private byte[] bytes(String name) throws Exception {
            try(var stream=getClass().getResourceAsStream("/verification/D06/"+name+".txt")){
                return Objects.requireNonNull(stream).readAllBytes();
            }
        }
        private byte[] get(String source,String path,Duration timeout) throws Exception {
            if(!"arxiv".equals(source))throw new IllegalArgumentException();
            URI uri=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+path);
            var res=client.send(HttpRequest.newBuilder(uri).timeout(timeout).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
            if(res.statusCode()!=200) throw new SupplementSearch.Failure(res.statusCode(),0);
            return res.body();
        }
        public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
            var probe=beforeSearch;
            if(probe!=null)probe.call();
            return json.readValue(get(source,"/search?"+URLEncoder.encode(query,UTF_8),timeout),new TypeReference<>() {});
        }
        public byte[] download(String source,Map<String,Object> candidate,Duration timeout) throws Exception {
            return get(source,"/"+candidate.get("id"),timeout);
        }
        public void close(){server.stop(0);client.close();}
    }
}
