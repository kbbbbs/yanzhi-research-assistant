package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** One transport call per receipt. No redirects, provider fallback, credential forwarding or pagination. */
@Component
final class SupplementTransport implements SupplementSearch.Transport {
    private static final int METADATA_LIMIT=4*1024*1024;
    private static final Set<String> FILE_HOSTS=Set.of("arxiv.org","export.arxiv.org","aclanthology.org",
            "proceedings.mlr.press","openaccess.thecvf.com","papers.nips.cc","proceedings.neurips.cc",
            "www.jmlr.org","jmlr.org","openreview.net","www.biorxiv.org","www.medrxiv.org","www.nature.com",
            "link.springer.com","www.frontiersin.org","www.mdpi.com","pmc.ncbi.nlm.nih.gov");
    private final HttpClient http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final ResearchDiscovery discovery;
    private final ObjectMapper json;

    SupplementTransport(ResearchDiscovery discovery,ObjectMapper json) {
        this.discovery=discovery;
        this.json=json;
    }

    @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
        return switch(source) {
            case "arxiv" -> discovery.parseAtom(fetch(discovery.queryUri(query,false,false),timeout,METADATA_LIMIT));
            case "openalex" -> openAlex(fetch(URI.create("https://api.openalex.org/works?per_page=20&search="
                    +URLEncoder.encode(query,StandardCharsets.UTF_8)),timeout,METADATA_LIMIT));
            default -> throw new IllegalArgumentException("来源未授权");
        };
    }

    @Override public byte[] download(String source,Map<String,Object> item,Duration timeout) throws Exception {
        String url=Objects.toString(item.get("pdfUrl"),"");
        if(!eligible(url) || !Set.of("arxiv","openalex").contains(source)
                || "openalex".equals(source) && !Boolean.TRUE.equals(item.get("openAccess"))
                || "arxiv".equals(source) && !url.equals("https://arxiv.org/pdf/"+item.get("arxivId")))
            throw new IllegalArgumentException("来源未提供可直接获取的开放全文");
        return fetch(URI.create(url),timeout,(int)ResearchDocuments.MAX_BYTES);
    }

    private static boolean eligible(String url) {
        try {
            var uri=URI.create(url);
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo()!=null || uri.getHost()==null
                    || uri.getPort()!=-1 && uri.getPort()!=443 || uri.getFragment()!=null
                    || !FILE_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))) return false;
            if(uri.getHost().equals("openreview.net")) return "/pdf".equals(uri.getPath())
                    && uri.getQuery()!=null && uri.getQuery().matches("id=[a-zA-Z0-9_-]+");
            return uri.getQuery()==null && (uri.getPath().toLowerCase(Locale.ROOT).endsWith(".pdf")
                    || uri.getHost().endsWith("arxiv.org") && uri.getPath().startsWith("/pdf/"));
        } catch(IllegalArgumentException invalid) {return false;}
    }

    List<Map<String,Object>> openAlex(byte[] input) throws Exception {
        var papers=new ArrayList<Map<String,Object>>();
        com.fasterxml.jackson.databind.JsonNode results;
        try {results=json.readTree(input).path("results");}
        catch(java.io.IOException malformed) {throw new IllegalArgumentException("OpenAlex 题录格式无效",malformed);}
        if(!results.isArray()) throw new IllegalArgumentException("OpenAlex 题录格式无效");
        for(var row:results) {
            if(papers.size()==20) break;
            String location="";
            boolean open=row.path("open_access").path("is_oa").asBoolean(true);
            for(String field:List.of("best_oa_location","primary_location")) {
                var metadata=row.path(field);
                String url=metadata.path("pdf_url").asText("");
                if(open && metadata.path("is_oa").asBoolean(false) && eligible(url)) {location=url;break;}
            }
            var item=new LinkedHashMap<String,Object>();
            item.put("id",row.path("id").asText(""));
            item.put("title",row.path("title").asText(""));
            item.put("doi",row.path("doi").asText(""));
            item.put("published",row.path("publication_date").asText(""));
            item.put("source","openalex");
            item.put("openAccess",!location.isBlank());
            item.put("pdfUrl",location);
            if(location.startsWith("https://arxiv.org/pdf/"))
                item.put("arxivId",location.substring("https://arxiv.org/pdf/".length()).replaceFirst("\\.pdf$",""));
            var authors=new ArrayList<String>();
            for(var author:row.path("authorships")) {
                String name=author.path("author").path("display_name").asText("");
                if(!name.isBlank()) authors.add(name);
            }
            item.put("authors",authors);
            papers.add(item);
        }
        return papers;
    }

    private byte[] fetch(URI uri,Duration timeout,int limit) throws Exception {
        long deadline=System.nanoTime()+Math.min(Duration.ofSeconds(15).toNanos(),timeout.toNanos());
        discovery.validateRemote(uri);
        long remaining=deadline-System.nanoTime();
        if(remaining<=0 || Thread.currentThread().isInterrupted()) throw new SocketTimeoutException();
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofNanos(remaining))
                .header("User-Agent","ResearchAssistant/1.1 (academic literature reader)").GET().build();
        var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
        var owner=Thread.currentThread();
        try(var body=new ResearchDownloadStream(response.body(),Duration.ofNanos(deadline-System.nanoTime()),
                "补检响应超时",owner::isInterrupted)) {
            if(response.statusCode()!=200)
                throw new SupplementSearch.Failure(response.statusCode(),retryAfter(response.headers().firstValue("Retry-After").orElse("")));
            if(response.headers().firstValueAsLong("Content-Length").orElse(0)>limit)
                throw new IllegalArgumentException("来源响应超过上限");
            var bytes=body.readNBytes(limit+1);
            if(bytes.length>limit) throw new IllegalArgumentException("来源响应超过上限");
            return bytes;
        }
    }

    static long retryAfter(String value) {
        if(value.matches("[0-9]+")) {
            try {return Math.multiplyExact(Long.parseLong(value),1000L);}
            catch(NumberFormatException | ArithmeticException huge) {return Long.MAX_VALUE;}
        }
        try {
            var until=ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return Math.max(0,Duration.between(Instant.now(),until).toMillis());
        } catch(DateTimeException invalid) {return 0;}
    }
}
