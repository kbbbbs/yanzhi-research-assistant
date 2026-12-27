package com.cupk.research.documents;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.w3c.dom.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/** Optional local GROBID bridge. Raw TEI is retained privately for inspection. */
@Component
public class GrobidAdapter {
    private final String url;
    public GrobidAdapter(@Value("${research.grobid-url:}") String url) { this.url=url == null ? "" : url.strip().replaceAll("/+$",""); }
    public boolean configured() { return !url.isBlank(); }

    /** Internal page ranges are zero-based and inclusive. GROBID 0.9.1 accepts one-based inclusive bounds. */
    public Map<String,Object> extract(Path pdf,int startPage,int endPage) throws Exception {
        if(!configured())throw new IllegalStateException("GROBID_NOT_CONFIGURED");
        if(startPage<0 || endPage<startPage)throw new IllegalArgumentException("GROBID页范围无效");
        String boundary="Research"+UUID.randomUUID().toString().replace("-","");
        String fields="--"+boundary+"\r\nContent-Disposition: form-data; name=\"input\"; filename=\"paper.pdf\"\r\nContent-Type: application/pdf\r\n\r\n";
        StringBuilder suffix=new StringBuilder("\r\n");
        Map<String,String> options=new LinkedHashMap<>();
        options.put("includeRawCitations","1");options.put("segmentSentences","1");
        options.put("start",String.valueOf(Math.addExact(startPage,1)));options.put("end",String.valueOf(Math.addExact(endPage,1)));
        options.put("consolidateHeader","0");options.put("consolidateCitations","0");
        options.forEach((key,value)->suffix.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"").append(key).append("\"\r\n\r\n").append(value).append("\r\n"));
        for(String element:List.of("p","head","ref","biblStruct","formula","figure","title","affiliation","persName"))
            suffix.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"teiCoordinates\"\r\n\r\n").append(element).append("\r\n");
        suffix.append("--").append(boundary).append("--\r\n");
        var body=HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(fields),HttpRequest.BodyPublishers.ofFile(pdf),HttpRequest.BodyPublishers.ofString(suffix.toString()));
        var request=HttpRequest.newBuilder(URI.create(url+"/api/processFulltextDocument")).timeout(Duration.ofMinutes(4))
                .header("Content-Type","multipart/form-data; boundary="+boundary).POST(body).build();
        var response=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().send(request,HttpResponse.BodyHandlers.ofInputStream());
        try(var stream=response.body()) {
            byte[] bytes=stream.readNBytes(20*1024*1024+1);
            if(response.statusCode()!=200 || bytes.length>20*1024*1024)throw new IOException("GROBID_HTTP_"+response.statusCode());
            return parseTei(new String(bytes,StandardCharsets.UTF_8));
        }
    }

    public Map<String,Object> parseTei(String xml) throws Exception {
        var factory=DocumentBuilderFactory.newInstance(); factory.setNamespaceAware(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var document=factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        var result=new LinkedHashMap<String,Object>();var metadata=new LinkedHashMap<String,Object>();
        var title=document.getElementsByTagName("titleStmt");
        if(title.getLength()>0)metadata.put("title",text((Element)title.item(0),"title"));
        var authors=new ArrayList<Map<String,Object>>();var institutions=new ArrayList<Map<String,Object>>();
        var seenAuthors=new HashSet<String>();var authorNodes=document.getElementsByTagName("author");
        for(int i=0;i<authorNodes.getLength();i++) {
            var author=(Element)authorNodes.item(i);
            if(hasAncestor(author,"listBibl"))continue;
            String name=personName(author);if(name.isBlank())continue;
            if(institutionLike(name)) {
                institutions.add(Map.of("text",name,"status","INSTITUTION_LIKE_AUTHOR_REVIEW","source","GROBID"));continue;
            }
            if(!seenAuthors.add(name))continue;
            var candidate=new LinkedHashMap<String,Object>();candidate.put("name",name);candidate.put("affiliation","");
            candidate.put("affiliationCandidate",text(author,"affiliation"));candidate.put("affiliationStatus","UNVERIFIED");
            var names=author.getElementsByTagName("persName");
            if(names.getLength()>0)candidate.put("coords",((Element)names.item(0)).getAttribute("coords"));
            candidate.put("source","GROBID_WITH_SOURCE_POSITION");authors.add(candidate);
        }
        metadata.put("authors",authors);
        metadata.put("institutionCandidates",institutions);
        metadata.put("issues",List.of("作者机构关联须按原页验证；GROBID候选关系不会自动认定为事实"));
        var abstractNodes=document.getElementsByTagName("abstract");
        if(abstractNodes.getLength()>0)metadata.put("abstract",abstractNodes.item(0).getTextContent().strip());
        var references=new ArrayList<Map<String,Object>>();var refs=document.getElementsByTagName("biblStruct");
        for(int i=0;i<refs.getLength();i++) {
            var ref=(Element)refs.item(i);if(!hasAncestor(ref,"listBibl"))continue;
            var item=new LinkedHashMap<String,Object>();item.put("id",ref.getAttribute("xml:id"));item.put("label",String.valueOf(references.size()+1));
            item.put("title",text(ref,"title"));item.put("raw",rawReference(ref));
            var identifiers=ref.getElementsByTagName("idno");for(int j=0;j<identifiers.getLength();j++) {
                var identifier=(Element)identifiers.item(j);if("DOI".equalsIgnoreCase(identifier.getAttribute("type")))item.put("doi",identifier.getTextContent().strip());
            }
            item.put("coords",ref.getAttribute("coords"));references.add(item);
        }
        result.put("metadata",metadata);result.put("references",references);result.put("rawTei",xml);
        var headings=new ArrayList<Map<String,Object>>();var nodes=document.getElementsByTagName("head");
        for(int i=0;i<nodes.getLength();i++) {
            var node=(Element)nodes.item(i);if(!hasAncestor(node,"body"))continue;
            headings.add(element(node,"heading"));
        }
        result.put("headings",headings);
        var markers=new ArrayList<Map<String,Object>>();nodes=document.getElementsByTagName("ref");
        for(int i=0;i<nodes.getLength();i++) {
            var node=(Element)nodes.item(i);
            if("bibr".equals(node.getAttribute("type")))markers.add(Map.of("text",node.getTextContent(),"target",node.getAttribute("target").replace("#",""),"coords",node.getAttribute("coords")));
        }
        result.put("citationMarkers",markers);
        var elements=new ArrayList<Map<String,Object>>();
        nodes=document.getElementsByTagName("*");
        for(int i=0;i<nodes.getLength();i++) {
            var node=(Element)nodes.item(i);
            boolean body=hasAncestor(node,"body");
            boolean header=hasAncestor(node,"teiHeader") && !hasAncestor(node,"listBibl");
            String type=switch(node.getTagName()) {
                case "head" -> body?"heading":"";
                case "p" -> body?"paragraph":hasAncestor(node,"abstract")?"abstract":"";
                case "title" -> hasAncestor(node,"titleStmt")?"title":"";
                case "persName" -> header?"author":"";
                case "affiliation" -> header?"affiliation":"";
                case "formula" -> body?"formula":"";
                case "figure" -> body?("table".equals(node.getAttribute("type"))?"table":"figure"):"";
                default -> "";
            };
            if(type.isEmpty() || hasAncestor(node,"figure") || hasAncestor(node,"formula"))continue;
            var value=element(node,type);
            if("author".equals(type)) {
                String name=personName((Element)node.getParentNode());value.put("text",name);
                if(institutionLike(name))value.put("type","affiliation");
            }
            value.put("order",elements.size());elements.add(value);
        }
        result.put("elements",elements);return result;
    }
    private static Map<String,Object> element(Element node,String type) {
        var value=new LinkedHashMap<String,Object>();
        value.put("type",type);value.put("text",node.getTextContent().replaceAll("\\s+"," ").strip());
        value.put("title",value.get("text"));value.put("coords",node.getAttribute("coords"));
        var tableBodies = node.getElementsByTagName("table");
        if ("table".equals(type) && tableBodies.getLength() > 0 && !((Element)tableBodies.item(0)).getAttribute("coords").isBlank())
            value.put("coords", ((Element)tableBodies.item(0)).getAttribute("coords"));
        value.put("xmlId",node.getAttribute("xml:id"));value.put("number",node.getAttribute("n"));
        int depth=0;Node parent=node.getParentNode();
        while(parent!=null) {if("div".equals(parent.getNodeName()))depth++;parent=parent.getParentNode();}
        String number=node.getAttribute("n");
        value.put("level",number.matches("\\d+(?:\\.\\d+){0,2}")?number.split("\\.").length:Math.max(1,Math.min(3,depth)));
        value.put("levelBasis",number.isBlank()?"TEI_DIV_NESTING":"SOURCE_NUMBERING");
        return value;
    }
    private static String personName(Element author) {
        var parts=new ArrayList<String>();
        for(String tag:List.of("forename","surname")) {
            var nodes=author.getElementsByTagName(tag);
            for(int i=0;i<nodes.getLength();i++)parts.add(nodes.item(i).getTextContent().strip());
        }
        return parts.isEmpty()?text(author,"persName"):String.join(" ",parts);
    }
    private static boolean institutionLike(String name) {
        return name.matches("(?i).*(?:university|institute|department|laborator|google|research|大学|研究院|学院).*" );
    }
    private static String rawReference(Element ref) {
        var notes=ref.getElementsByTagName("note");
        for(int i=0;i<notes.getLength();i++) {
            var note=(Element)notes.item(i);
            if("raw_reference".equals(note.getAttribute("type")))return note.getTextContent().replaceAll("\\s+"," ").strip();
        }
        return ref.getTextContent().replaceAll("\\s+"," ").strip();
    }
    private static boolean hasAncestor(Element node,String name) {
        Node parent=node.getParentNode();while(parent!=null){if(name.equals(parent.getNodeName()))return true;parent=parent.getParentNode();}return false;
    }
    private static String text(Element parent,String tag) {
        var found=parent.getElementsByTagName(tag);return found.getLength()==0?"":found.item(0).getTextContent().replaceAll("\\s+"," ").strip();
    }
}
