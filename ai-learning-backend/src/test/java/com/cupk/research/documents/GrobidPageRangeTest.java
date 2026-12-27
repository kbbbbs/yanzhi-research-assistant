package com.cupk.research.documents;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

class GrobidPageRangeTest {
    @TempDir Path temporary;

    @Test void zeroBasedSinglePageBecomesOneBasedInclusiveServiceRange() throws Exception {
        var observed=new AtomicReference<String>();var server=server(observed);
        try {
            var adapter=new GrobidAdapter("http://127.0.0.1:"+server.getAddress().getPort());
            adapter.extract(source(),0,0);
            assertEquals("1",field(observed.get(),"start"));assertEquals("1",field(observed.get(),"end"));
            adapter.extract(source(),1,1);
            assertEquals("2",field(observed.get(),"start"));assertEquals("2",field(observed.get(),"end"));
        } finally {server.stop(0);}
    }

    @Test void lastPageReferencesAreIncludedInWholeSixPageRange() throws Exception {
        var observed=new AtomicReference<String>();var server=server(observed);
        try {
            var adapter=new GrobidAdapter("http://127.0.0.1:"+server.getAddress().getPort());
            var result=adapter.extract(source(),0,5);
            assertEquals("1",field(observed.get(),"start"));assertEquals("6",field(observed.get(),"end"));
            assertEquals(1,((List<?>)result.get("references")).size());
        } finally {server.stop(0);}
    }

    private Path source() throws Exception {
        // Transport fixture only. The real 0.9.1 service boundary is separately probed with actual PDFs.
        Path file=temporary.resolve("transport.pdf");Files.writeString(file,"%PDF-1.4\ntransport fixture");return file;
    }
    private static HttpServer server(AtomicReference<String> observed) throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/processFulltextDocument",exchange->{
            String body=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);observed.set(body);
            String references="6".equals(field(body,"end"))?"<back><listBibl><biblStruct xml:id='last-page-ref'><title>Last-page reference fixture</title></biblStruct></listBibl></back>":"";
            byte[] response=("<TEI><text><body><p>Source fixture</p></body>"+references+"</text></TEI>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/xml");exchange.sendResponseHeaders(200,response.length);
            try(var output=exchange.getResponseBody()){output.write(response);}
        });
        server.start();return server;
    }
    private static String field(String request,String name) {
        var matcher=Pattern.compile("name=\""+name+"\"\\r\\n\\r\\n([^\\r\\n]+)").matcher(request);
        return matcher.find()?matcher.group(1):"";
    }
}
