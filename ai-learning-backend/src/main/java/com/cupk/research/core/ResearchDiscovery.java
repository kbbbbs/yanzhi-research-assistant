package com.cupk.research.core;

import com.cupk.aiacademy.dto.PaperSearchResponse;
import com.cupk.aiacademy.service.impl.OpenAlexSearchServiceImpl;
import com.cupk.aiacademy.service.impl.PaperSearchServiceImpl;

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

    public Map<String,Object> search(String query, String source) {
        if (query == null || query.isBlank()) throw new ResponseStatusException(BAD_REQUEST, "请输入论文题名或关键词");
        if (Set.of("openalex", "semantic_scholar").contains(source)) return externalSearch(query, source);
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
        String url = queryUri(query, exactTitle, latest).toString();
        try (var body = open(url)) {
            byte[] xml = body.readNBytes(4 * 1024 * 1024 + 1);
            if (xml.length > 4 * 1024 * 1024) throw new IllegalStateException("检索响应过大");
            return Map.of("papers", parseAtom(xml), "errors", List.of(), "source", "arxiv");
        } catch (Exception failure) {
            return Map.of("papers", List.of(), "errors", List.of("arXiv检索失败，请重试或上传原文"), "source", "arxiv");
        }
    }

    private Map<String,Object> externalSearch(String query, String source) {
        var result = "openalex".equals(source) ? new OpenAlexSearchServiceImpl().search(query, 1, 20, "relevance")
                : new PaperSearchServiceImpl().searchPapers(query, 1, 20, "relevance");
        if (!"200".equals(result.getCode()) || !(result.getData() instanceof PaperSearchResponse response))
            return Map.of("papers", List.of(), "errors", List.of(source + "检索失败或达到请求限额，请重试或切换来源"));
        var papers = new ArrayList<Map<String,Object>>();
        if (response.getData() != null) for (var paper : response.getData()) {
            var item = new LinkedHashMap<String,Object>();
            item.put("id", paper.getPaperId()); item.put("title", paper.getTitle()); item.put("source", source);
            item.put("abstract", Objects.toString(paper.getAbstractText(), "")); item.put("year", paper.getYear());
            item.put("authors", paper.getAuthors() == null ? List.of() : paper.getAuthors().stream().map(PaperSearchResponse.Author::getName).toList());
            item.put("url", Objects.toString(paper.getUrl(), "")); item.put("pdfUrl", paper.getOpenAccessPdf() == null ? "" : Objects.toString(paper.getOpenAccessPdf().getUrl(), ""));
            item.put("citationCount", paper.getCitationCount()); item.put("doi", Objects.toString(paper.getDoi(), "")); item.put("status", "METADATA_ONLY");
            papers.add(item);
        }
        return Map.of("papers", papers, "errors", List.of(), "source", source);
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
        for (int i = 0; i < entries.getLength(); i++) {
            var item = (Element) entries.item(i);
            String identifier = text(item, "id");
            if (!identifier.contains("arxiv.org/abs/")) throw new IllegalArgumentException("arXiv返回错误记录");
            var paper = new LinkedHashMap<String,Object>();
            paper.put("arxivId", identifier.substring(identifier.indexOf("/abs/") + 5));
            paper.put("id", paper.get("arxivId")); paper.put("title", text(item, "title").replaceAll("\\s+", " "));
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

    public void validateRemote(URI uri) throws Exception {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null || uri.getHost() == null || (uri.getPort() != -1 && uri.getPort() != 443)) throw new ResponseStatusException(BAD_REQUEST, "仅支持公开HTTPS论文地址");
        for (var address : InetAddress.getAllByName(uri.getHost())) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress())
                throw new ResponseStatusException(BAD_REQUEST, "论文地址不能指向内部网络");
        }
    }

    public InputStream open(String url) throws Exception {
        URI uri = URI.create(url);
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        for (int redirects = 0; redirects < 5; redirects++) {
            validateRemote(uri);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new SocketTimeoutException("开放全文下载超时，请重试或上传原件");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofNanos(Math.min(remaining, Duration.ofSeconds(60).toNanos()))).header("User-Agent", "ResearchAssistant/1.0 (academic literature reader)").GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 300 && response.statusCode() < 400) {
                response.body().close(); uri = uri.resolve(response.headers().firstValue("Location").orElseThrow()); continue;
            }
            if (response.statusCode() != 200) { response.body().close(); throw new IllegalStateException("论文来源返回HTTP " + response.statusCode()); }
            return new ResearchDownloadStream(response.body(), Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
        }
        throw new IllegalStateException("论文下载重定向过多");
    }
}
