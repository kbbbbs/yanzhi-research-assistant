package com.cupk.research.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.w3c.dom.*;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

import static org.springframework.http.HttpStatus.*;

/** External source metadata and downloads stay separate from private project documents. */
@Service
public class ResearchDiscovery {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build();
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final int MAX_METADATA_BYTES=4*1024*1024;

    public Map<String,Object> search(String query, String source) {
        if (query == null || query.isBlank()) throw new ResponseStatusException(BAD_REQUEST, "请输入论文题名或关键词");
        if (query.length()>2000) throw new ResponseStatusException(BAD_REQUEST,"检索词过长");
        if (Set.of("openalex", "semantic_scholar").contains(source)) return externalSearch(query.strip(), source);
        if (!"arxiv".equals(source)) throw new ResponseStatusException(BAD_REQUEST, "请选择arXiv、OpenAlex或Semantic Scholar");
        return arxivSearch(query, false, false);
    }

    public Map<String,Object> searchExactTitle(String title) { return arxivSearch(title, true, false); }
    public Map<String,Object> searchLatest(String query) { return arxivSearch(query, false, true); }

    public URI queryUri(String query, boolean exactTitle, boolean latest) {
        String clean = query.strip().replace("\"", "");
        String expression = exactTitle ? "ti:\"" + clean + "\"" : String.join(" AND ", Arrays.stream(clean.split("\\s+")).map(term -> "all:\"" + term + "\"").toList());
        return URI.create("https://export.arxiv.org/api/query?search_query=" + URLEncoder.encode(expression, StandardCharsets.UTF_8) + "&start=0&max_results=20&sortBy=" + (latest ? "submittedDate" : "relevance") + "&sortOrder=descending");
    }

    private Map<String,Object> arxivSearch(String query, boolean exactTitle, boolean latest) {
        try {
            byte[] xml = metadata(queryUri(query, exactTitle, latest));
            return Map.of("papers", parseAtom(xml), "errors", List.of(), "source", "arxiv");
        } catch (Exception failure) {
            return failed("arxiv",failure);
        }
    }

    // A search never follows a redirect or silently falls back to another source.
    byte[] metadata(URI uri) throws Exception {
        try (var body=open(uri,1)) {
            byte[] bytes=body.readNBytes(MAX_METADATA_BYTES+1);
            if (bytes.length>MAX_METADATA_BYTES) throw new IllegalStateException("检索响应过大");
            return bytes;
        }
    }

    static final class SourceStatus extends java.io.IOException {
        final int status;
        SourceStatus(int status) {
            super("论文来源返回HTTP "+status);
            this.status=status;
        }
    }

    private Map<String,Object> failed(String source,Exception failure) {
        if(failure instanceof InterruptedException)Thread.currentThread().interrupt();
        String code="UNAVAILABLE",message="检索服务暂不可用，请稍后重试或切换来源";
        if(failure instanceof SocketTimeoutException || failure instanceof HttpTimeoutException) {
            code="TIMEOUT";message="本次检索超时，请稍后重试或切换来源";
        } else if(failure instanceof SourceStatus response) {
            if(response.status==429) {
                code="RATE_LIMITED";message="来源正在限流，请稍后重试或切换来源";
            } else if(response.status==401 || response.status==403) {
                code="ACCESS_DENIED";message="来源拒绝访问，请核对该服务的访问权限或切换来源";
            }
        }
        return Map.of("papers",List.of(),"source",source,"failedSources",List.of(source),
                "errorCode",code,"errors",List.of(message));
    }

    private Map<String,Object> externalSearch(String query, String source) {
        boolean alex="openalex".equals(source);
        String q=URLEncoder.encode(query,StandardCharsets.UTF_8);
        String url=alex?"https://api.openalex.org/works?search="+q+"&per_page=20&page=1":
                "https://api.semanticscholar.org/graph/v1/paper/search?query="+q+
                        "&limit=20&offset=0&fields=title,authors,year,abstract,url,openAccessPdf,citationCount,externalIds";
        try {
            var response=JSON.readTree(metadata(URI.create(url)));
            var rows=response.path(alex?"results":"data");
            if(!rows.isArray()) return failed(source,null);
            var papers=new ArrayList<Map<String,Object>>();
            for (var row:rows) {
                if(papers.size()==20) break;
                var item=new LinkedHashMap<String,Object>();
                String title=row.path("title").asText("").strip();
                if(title.isBlank()) throw new IllegalArgumentException("题名缺失");
                item.put("title",title);
                item.put("source",source);
                item.put("id",row.path(alex?"id":"paperId").asText(""));
                var year=row.path(alex?"publication_year":"year");
                if(year.isIntegralNumber()) item.put("year",year.asInt());
                var authors=new ArrayList<String>();
                for(var author:row.path(alex?"authorships":"authors")) {
                    String name=alex?author.at("/author/display_name").asText(""):author.path("name").asText("");
                    if(!name.isBlank()) authors.add(name);
                }
                item.put("authors",authors);
                String doi=row.at(alex?"/doi":"/externalIds/DOI").asText("").replaceFirst("(?i)^https?://(dx\\.)?doi\\.org/","");
                String page=row.at(alex?"/primary_location/landing_page_url":"/url").asText("");
                if(page.isBlank() && !doi.isBlank()) page="https://doi.org/"+doi;
                item.put("doi",doi);
                item.put("url",publicLink(page));
                String pdf=row.at(alex?"/best_oa_location/pdf_url":"/openAccessPdf/url").asText("");
                if(alex && pdf.isBlank() && row.at("/primary_location/is_oa").asBoolean(false))
                    pdf=row.at("/primary_location/pdf_url").asText("");
                item.put("pdfUrl",publicLink(pdf));
                item.put("citationCount",row.path(alex?"cited_by_count":"citationCount").asInt());
                item.put("abstract",alex?abstractText(row.path("abstract_inverted_index")):row.path("abstract").asText(""));
                item.put("status","METADATA_ONLY");
                papers.add(item);
            }
            return Map.of("papers",papers,"errors",List.of(),"source",source);
        } catch(Exception failure) { return failed(source,failure); }
    }

    private String abstractText(JsonNode index) {
        var words=new TreeMap<Integer,String>();
        index.fields().forEachRemaining(entry->{
            for(var n:entry.getValue()) if(n.isInt() && n.asInt()>=0 && n.asInt()<5000)
                words.put(n.asInt(),entry.getKey());
        });
        var summary=new StringBuilder();
        for(var word:words.values()) {
            if(summary.length()+word.length()>20000) break;
            if(!summary.isEmpty()) summary.append(' ');
            summary.append(word);
        }
        return summary.toString();
    }

    public List<Map<String,Object>> parseAtom(byte[] input) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "");
        factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "");
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(input));
        if (!"feed".equals(document.getDocumentElement().getLocalName())) throw new IllegalArgumentException("Invalid arXiv feed");
        var entries = document.getElementsByTagNameNS("http://www.w3.org/2005/Atom", "entry");
        var papers = new ArrayList<Map<String,Object>>();
        for (int i = 0; i < Math.min(20,entries.getLength()); i++) {
            var item = (Element) entries.item(i);
            String identifier = text(item, "id");
            if (!identifier.matches("https?://(?:www\\.)?arxiv\\.org/abs/(?:[A-Za-z.-]+/\\d{7}|\\d{4}\\.\\d{4,5})(?:v[1-9]\\d*)?"))
                throw new IllegalArgumentException("arXiv返回错误记录");
            var paper = new LinkedHashMap<String,Object>();
            paper.put("arxivId", identifier.substring(identifier.indexOf("/abs/") + 5));
            String title=text(item,"title").strip().replaceAll("\\s+"," ");
            if(title.isEmpty()) throw new IllegalArgumentException("题名缺失");
            paper.put("id", paper.get("arxivId")); paper.put("title", title);
            paper.put("abstract", text(item, "summary").strip()); paper.put("published", text(item, "published"));
            paper.put("url", "https://arxiv.org/abs/" + paper.get("arxivId"));
            paper.put("pdfUrl", "https://arxiv.org/pdf/" + paper.get("arxivId"));
            paper.put("source", "arxiv"); paper.put("status", "METADATA_ONLY");
            var authors = item.getElementsByTagNameNS("http://www.w3.org/2005/Atom", "author");
            var names = new ArrayList<String>();
            for (int j = 0; j < authors.getLength(); j++) names.add(text((Element) authors.item(j), "name"));
            paper.put("authors", names); papers.add(paper);
        }
        return papers;
    }

    private String text(Element element, String tag) {
        var nodes = element.getElementsByTagNameNS("http://www.w3.org/2005/Atom", tag);
        return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent();
    }

    /** Syntax only, no DNS for unselected results. Resolve and validate again at each actual download. */
    static String publicLink(String link) {
        try {
            URI uri=URI.create(link.strip());
            String host=Objects.toString(uri.getHost(),"").toLowerCase(Locale.ROOT);
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo()!=null || (uri.getPort()!=-1 && uri.getPort()!=443)
                    || !host.contains(".") || host.endsWith(".local") || host.endsWith(".localhost") || host.matches("[0-9.]+")
                    || host.contains(":")) return "";
            return uri.toASCIIString();
        } catch(IllegalArgumentException invalid) { return ""; }
    }

    public void validateRemote(URI uri) throws Exception {
        if (publicLink(uri.toString()).isBlank()) throw new ResponseStatusException(BAD_REQUEST, "仅支持公开HTTPS论文地址");
        for (var address : InetAddress.getAllByName(uri.getHost())) {
            byte[] ip=address.getAddress();
            boolean reserved=ip.length==16 ? (ip[0]&0xfe)==0xfc : (ip[0]&255)==0 || (ip[0]&255)>=224
                    || (ip[0]&255)==100 && (ip[1]&0xc0)==64;
            if (reserved || address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress())
                throw new ResponseStatusException(BAD_REQUEST, "论文地址不能指向内部网络");
        }
    }

    public InputStream open(String url) throws Exception {
        return open(URI.create(url),5);
    }

    private InputStream open(URI uri,int requests) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        for (int redirects = 0; redirects < requests; redirects++) {
            validateRemote(uri);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new SocketTimeoutException("开放全文下载超时，请重试或上传原件");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofNanos(Math.min(remaining, Duration.ofSeconds(60).toNanos()))).header("User-Agent", "ResearchAssistant/1.0 (academic literature reader)").GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 300 && response.statusCode() < 400) {
                response.body().close(); uri = uri.resolve(response.headers().firstValue("Location").orElseThrow()); continue;
            }
            if (response.statusCode() != 200) { response.body().close(); throw new SourceStatus(response.statusCode()); }
            return new ResearchDownloadStream(response.body(), Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
        }
        throw new IllegalStateException("论文下载重定向过多");
    }
}
