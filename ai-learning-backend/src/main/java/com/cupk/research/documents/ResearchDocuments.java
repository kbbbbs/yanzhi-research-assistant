package com.cupk.research.documents;

import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import com.cupk.research.core.ResearchTasks;
import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.cupk.aiacademy.rag.ocr.*;
import com.cupk.aiacademy.rag.formula.FormulaText;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** Scientific documents use project-private originals and immutable source anchors. */
@Service
public class ResearchDocuments {
    private static final Pattern CLAIM_PAGE=Pattern.compile("第\\s*(\\d+)\\s*页|\\bpage\\s+(\\d+)\\b",Pattern.CASE_INSENSITIVE);
    public static final String PARSER_VERSION="source-lines-v4-ocr-markdown";
    public static final long MAX_BYTES=200L*1024*1024;
    public static final int MAX_PAGES=1000;
    private static final int MAX_PAGE_TEXT=200_000;
    private static final String EMBEDDING_WARNING="Embedding暂不可用，实际索引为关键词模式，可重试建立向量";
    private static final String SEMANTIC_WARNING="语义去重向量不可用，当前仅使用正文重合候选";
    private final ResearchStore store;
    private final ResearchModel model;
    private final RuntimeModelProperties properties;
    private final ObjectMapper json;
    private final GrobidAdapter grobid;
    private final PdfTableExtractor tableExtractor;
    @Value("${research.ocr.policy:auto}") private String ocrPolicy="auto";
    private final OcrModelClient ocr;
    private final OcrResultNormalizer normalizer=new OcrResultNormalizer();
    private final PdfPageRenderer renderer=new PdfPageRenderer();
    private final ScholarlyStructureParser structures=new ScholarlyStructureParser();

    public ResearchDocuments(ResearchStore store,ResearchModel model,RuntimeModelProperties properties,ObjectMapper json,GrobidAdapter grobid) {
        this(store,model,properties,json,grobid,new PdfTableExtractor("python","../research-worker/pdf_tables.py",json));
    }
    @Autowired
    public ResearchDocuments(ResearchStore store,ResearchModel model,RuntimeModelProperties properties,ObjectMapper json,GrobidAdapter grobid,PdfTableExtractor tableExtractor) {
        this.store=store;this.model=model;this.properties=properties;this.json=json;this.grobid=grobid;
        this.tableExtractor=tableExtractor;
        this.ocr=new OcrModelClient(properties,json);
    }

    public Map<String,Object> upload(String projectId,String filename,InputStream input) {
        if(filename==null || filename.length()>250 || !filename.toLowerCase(Locale.ROOT).matches(".*\\.(pdf|txt|md)$"))
            throw new IllegalArgumentException("科研资料支持PDF、UTF-8 TXT和Markdown，单文件最多200 MiB");
        String ref=store.saveFile(projectId,input,MAX_BYTES);
        Path file=store.file(projectId,ref);String sha=hashFile(file);
        for(var existing:store.list(projectId,"paper")) {
            if(sha.equals(existing.get("sha256"))) {
                try{Files.deleteIfExists(file);}catch(IOException ignored) { }
                var result=new LinkedHashMap<>(existing);result.put("alreadyExists",true);return result;
            }
        }
        var paper=new LinkedHashMap<String,Object>();
        paper.put("title",Path.of(filename.replace('\\','/')).getFileName().toString());paper.put("filename",paper.get("title"));
        paper.put("fileRef",ref);paper.put("sha256",sha);paper.put("status","UPLOADED");
        paper.put("documentVersion",1);paper.put("parseRevision",1);paper.put("sourceVersion","");
        paper.put("metadata",Map.of());paper.put("blocks",List.of());paper.put("references",List.of());paper.put("sections",List.of());
        paper.put("duplicateCandidates",List.of());
        return store.put(projectId,"paper",null,paper);
    }

    public Map<String,Object> parse(String projectId,String paperId) { return parse(projectId,paperId,null); }

    public Map<String,Object> parse(String projectId,String paperId,ResearchTasks.TaskContext task) {
        var paper=store.get(projectId,"paper",paperId);
        boolean parserChanged=!PARSER_VERSION.equals(paper.get("parserVersion"));
        if("READY".equals(paper.get("status")) && !parserChanged) {
            boolean embeddingChanged=model.embeddingConfigured() && (!"HYBRID".equals(paper.get("actualMode"))
                    || !embeddingFingerprint().equals(paper.get("embeddingFingerprint")));
            if(embeddingChanged)return rebuildIndex(projectId,paper,task);
            if(model.embeddingConfigured() && !semanticIdentityValid(paper)) {
                checkpoint(task,"更新现有论文的语义去重信息",95);
                var warnings=storedWarnings(paper);
                updateSemanticIdentity(paper,warnings);
                paper.put("duplicateCandidates",duplicates(projectId,paper));paper.put("warnings",warnings);
                paper=store.put(projectId,"paper",paperId,paper);
            }
            return repairCachedVersion(projectId,paper);
        }
        if(parserChanged && !list(paper.get("blocks")).isEmpty()) {
            int previousRevision=integer(paper.get("parseRevision"),1);
            var previous=new LinkedHashMap<>(paper);previous.put("paperId",paperId);
            previous.putIfAbsent("parserVersion","legacy-word-fragments-v1");
            store.put(projectId,"paper_revision",uuid(paperId+":parse:"+previousRevision),previous);
            paper.put("parseRevision",previousRevision+1);
            paper.remove("indexVersion");
        }
        paper.put("parserVersion",PARSER_VERSION);
        Path source=store.file(projectId,Objects.toString(paper.get("fileRef"),""));
        paper.put("status","PARSING");store.put(projectId,"paper",paperId,paper);
        var pages=new ArrayList<Map<String,Object>>();var warnings=new ArrayList<String>();
        try {
            if(Objects.toString(paper.get("filename"),"").toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                try(var pdf=Loader.loadPDF(source.toFile())) {
                    if(pdf.isEncrypted() || !pdf.getCurrentAccessPermission().canExtractContent())throw new IllegalArgumentException("PDF已加密或不允许提取");
                    int count=pdf.getNumberOfPages();if(count<1||count>MAX_PAGES)throw new IllegalArgumentException("科研PDF必须为1至1000页");
                    var metadata=new LinkedHashMap<>(map(paper.get("metadata")));
                    if(pdf.getDocumentInformation().getTitle()!=null)metadata.put("pdfTitle",pdf.getDocumentInformation().getTitle());
                    if(pdf.getDocumentInformation().getAuthor()!=null)metadata.put("pdfAuthor",pdf.getDocumentInformation().getAuthor());
                    paper.put("metadata",metadata);paper.put("pageCount",count);store.put(projectId,"paper",paperId,paper);
                    for(int pageNo=1;pageNo<=count;pageNo++) {
                        checkpoint(task,"解析第 "+pageNo+" / "+count+" 页",5+(int)(65.0*pageNo/count));
                        String pageId=pageId(paperId,pageNo);
                        Map<String,Object> previous=findPage(projectId,pageId);
                        Map<String,Object> page;
                        if(previous!=null && !"FAILED".equals(previous.get("status")) && previous.get("error")==null)page=previous;
                        else {
                            boolean nativeFirst="native-first".equals(ocrPolicy) || (count>80 && "auto".equals(ocrPolicy));
                            page=extractPage(pdf,pageNo,nativeFirst);
                            page.put("paperId",paperId);page.put("documentVersion",paper.get("documentVersion"));page.put("parseRevision",paper.get("parseRevision"));
                            page=store.put(projectId,"page",pageId,page);
                        }
                        pages.add(page);
                    }
                    String nativeVersion=sourceVersion(pages.stream().limit(3).map(page->Objects.toString(page.get("nativeText"),"")).reduce("",(a,b)->a+"\n"+b));
                    if(!nativeVersion.isBlank()) {paper.put("sourceVersion",nativeVersion);paper.put("sourceVersionEvidence","ORIGINAL_PDF_NATIVE_TEXT");}
                    if(grobid.configured() && count<=80) {
                        checkpoint(task,"提取论文结构与参考文献",72);
                        try { mergeGrobid(projectId,paper,pages,warnings,grobid.extract(source,0,count-1)); }
                        catch(Exception failure){warnings.add("GROBID_UNAVAILABLE: "+failure.getClass().getSimpleName());}
                    } else if(count>80)warnings.add("长书采用逐页与编号章节结构，未整本调用论文专用GROBID；未编号标题层级需核验");
                    else warnings.add("未配置GROBID，作者机构和参考文献结构使用现有原文及规则提取，需人工核验");
                }
            } else {
                if(Files.size(source)>20*1024*1024)throw new IllegalArgumentException("纯文本文件最多20 MiB");
                String text=Files.readString(source,StandardCharsets.UTF_8);
                int part=1;
                for(int start=0;start<text.length();start+=20_000) {
                    checkpoint(task,"分段处理文本",20);
                    pages.add(Map.of("page",part++,"text",text.substring(start,Math.min(text.length(),start+20_000)),"status","TEXT_READY","method","TEXT"));
                }
                paper.put("pageCount",pages.size());
            }
            Map<String,Object> structure=structures.fromPages(paperId,integer(paper.get("parseRevision"),1),pages);
            if(paper.get("grobidResult") instanceof Map<?,?>)structure=GrobidStructureMerger.merge(paperId,integer(paper.get("parseRevision"),1),structure,pages,map(paper.remove("grobidResult")));
            if(!Objects.toString(structure.get("title"),"").isBlank() && map(paper.get("metadata")).get("title")==null)paper.put("title",structure.get("title"));
            for(String key:List.of("blocks","sections","references","citationMarkers","structureMethod","structureWarnings")) {
                paper.put(key,structure.get(key));
            }
            var blocks=list(paper.get("blocks"));
            enrichGrobidAnchors(paper,blocks);
            var tables=new ArrayList<Map<String,Object>>();
            for(var page:pages)tables.addAll(PdfTableExtractor.ocrTables(Objects.toString(page.get("ocrRaw"),""),integer(page.get("page"),1)));
            if(Objects.toString(paper.get("filename"),"").toLowerCase(Locale.ROOT).endsWith(".pdf") && pages.size()<=80) {
                var regions=new ArrayList<Map<String,Object>>();
                for(var block:blocks)if("table".equals(block.get("type")) && block.get("bbox")!=null)regions.add(Map.of("page",block.get("page"),"bbox",block.get("bbox")));
                var extractedTables=tableExtractor.extract(source,regions);tables.addAll(list(extractedTables.get("tables")));
                if(!list(extractedTables.get("errors")).isEmpty())paper.put("tableErrors",extractedTables.get("errors"));
            }
            paper.put("tables",tables);
            paper.put("textFingerprint",ScholarlyStructureParser.digest(ScholarlyStructureParser.normalized(text(blocks))));
            String detectedVersion=sourceVersion(text(blocks));
            if(!detectedVersion.isBlank() && Objects.toString(paper.get("sourceVersion"),"").isBlank())paper.put("sourceVersion",detectedVersion);
            var pageStatus=new ArrayList<Map<String,Object>>();int failed=0;
            for(var page:pages) {
                var status=new LinkedHashMap<String,Object>();status.put("page",page.get("page"));status.put("status",page.get("status"));status.put("method",page.get("method"));
                if(page.get("error")!=null)status.put("error",page.get("error"));
                if("FAILED".equals(page.get("status")) || page.get("error")!=null)failed++;pageStatus.add(status);
            }
            paper.put("pages",pageStatus);paper.put("failedPages",failed);paper.put("warnings",warnings);
            checkpoint(task,"建立带出处的检索索引",78);
            index(projectId,paper,pages,task,warnings);
            updateSemanticIdentity(paper,warnings);
            paper.put("duplicateCandidates",duplicates(projectId,paper));
            paper.put("status",failed>0?"PARTIAL":"READY");
            return store.put(projectId,"paper",paperId,paper);
        } catch(CancellationException cancelled){throw cancelled;}
        catch(Exception failure) {
            paper.put("status","FAILED");paper.put("error",Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()));store.put(projectId,"paper",paperId,paper);
            if(failure instanceof RuntimeException runtime)throw runtime;
            throw new IllegalStateException("解析失败，可根据错误重试",failure);
        }
    }

    private Map<String,Object> extractPage(PDDocument pdf,int pageNo,boolean nativeFirst) {
        var result=new LinkedHashMap<String,Object>();result.put("page",pageNo);result.put("method","PDF_TEXT");
        try {
            var stripper=new PositionedStripper();stripper.setStartPage(pageNo);stripper.setEndPage(pageNo);stripper.setSortByPosition(true);
            var box=pdf.getPage(pageNo-1).getCropBox();stripper.width=box.getWidth();stripper.height=box.getHeight();
            String nativeText=stripper.getText(pdf).strip();
            if(nativeText.length()>MAX_PAGE_TEXT)throw new IllegalArgumentException("单页文字超过20万字符");
            result.put("nativeText",nativeText);result.put("text",nativeText);result.put("lines",stripper.lines);
            result.put("width",box.getWidth());result.put("height",box.getHeight());
            boolean image=pdf.getPage(pageNo-1).getResources()!=null && pdf.getPage(pageNo-1).getResources().getXObjectNames().iterator().hasNext();
            boolean needsOcr=nativeText.length()<80 || (!nativeFirst && ((image && nativeText.length()<250) || stripper.mathFont));
            if(nativeFirst && (stripper.mathFont || image))result.put("enhancementStatus","NATIVE_FIRST_FORMULA_OR_IMAGE_REVIEW_AVAILABLE");
            if(needsOcr) {
                byte[] rendered=renderer.render(pdf,pageNo);
                if(nativeText.isBlank() && (renderer.isVisuallyBlank(rendered)
                        || ResearchBlankPageDetector.isCropMarkOnlyBlank(pdf.getPage(pageNo-1),rendered)))result.put("status","BLANK");
                else {
                    var response=ocr.recognizeDocument(rendered,"image/png");
                    result.put("ocrRaw",response.rawText());
                    if(response.errorCode()!=null)throw new IllegalStateException(response.errorCode());
                    var recognized=normalizer.normalize(response.rawText());
                    result.put("text",recognized.text());result.put("method","DEEPSEEK_OCR");result.put("status","OCR_READY");
                    result.remove("lines");result.put("needsReview",true);
                    result.put("coordinateCoverage","PAGE_ONLY");
                }
            } else result.put("status","TEXT_READY");
        } catch(Exception failure) {
            // Native content remains accessible when a formula/mixed-page OCR step fails.
            if(!Objects.toString(result.get("text"),"").isBlank()) {
                result.put("status","TEXT_READY");result.put("needsReview",true);result.put("error","OCR_AUGMENTATION_FAILED: "+failure.getClass().getSimpleName());
            } else {result.put("text","");result.put("status","FAILED");result.put("error",Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()));}
        }
        return result;
    }

    private void mergeGrobid(String project,Map<String,Object> paper,List<Map<String,Object>> pages,List<String> warnings,Map<String,Object> extracted) {
        paper.put("metadata",extracted.get("metadata"));
        String title=Objects.toString(map(extracted.get("metadata")).get("title"),"");if(!title.isBlank())paper.put("title",title);
        paper.put("references",extracted.get("references"));paper.put("grobidCitationMarkers",extracted.get("citationMarkers"));
        paper.put("grobidHeadings",extracted.get("headings"));
        paper.put("grobidResult",extracted);
        String tei=Objects.toString(extracted.get("rawTei"),"");
        paper.put("teiFileRef",store.saveFile(project,new ByteArrayInputStream(tei.getBytes(StandardCharsets.UTF_8)),20*1024*1024));
        warnings.add("GROBID结构已保存；标题层级、表格单元格与复杂公式仍需原页核验");
    }

    private Map<String,Object> rebuildIndex(String project,Map<String,Object> paper,ResearchTasks.TaskContext task) {
        String paperId=paper.get("id").toString(),previousIndex=Objects.toString(paper.get("indexVersion"),"");
        if(!previousIndex.isBlank()) {
            var snapshot=new LinkedHashMap<>(paper);snapshot.put("paperId",paperId);
            store.put(project,"paper_index",uuid(paperId+":index:"+previousIndex),snapshot);
        }
        checkpoint(task,"为现有正文更新语义索引",5);
        var warnings=storedWarnings(paper);
        index(project,paper,List.of(),task,warnings);
        updateSemanticIdentity(paper,warnings);
        paper.put("duplicateCandidates",duplicates(project,paper));paper.put("warnings",warnings);
        return store.put(project,"paper",paperId,paper);
    }

    private String embeddingFingerprint() {
        var endpoint=properties.getEmbedding();
        return ScholarlyStructureParser.digest(endpoint.getBaseUrl().replaceAll("/+$","")+"\n"+endpoint.getModel());
    }

    private static ArrayList<String> storedWarnings(Map<String,Object> paper) {
        var warnings=new ArrayList<String>();
        if(paper.get("warnings") instanceof List<?> existing)for(Object warning:existing)warnings.add(Objects.toString(warning));
        return warnings;
    }

    private void updateSemanticIdentity(Map<String,Object> paper,List<String> warnings) {
        warnings.removeIf(SEMANTIC_WARNING::equals);
        String sample=semanticSample(paper);
        if(!model.embeddingConfigured() || sample.isBlank()) {clearSemanticIdentity(paper);return;}
        if(semanticIdentityValid(paper))return;
        // A failed request after a model/source change must not leave an old vector looking current.
        clearSemanticIdentity(paper);
        try {
            var response=model.embed(List.of(sample));
            if(response==null || response.size()!=1)throw new IllegalStateException("Incomplete semantic embedding");
            var semantic=response.getFirst();
            int indexedDimensions=integer(paper.get("embeddingDimensions"),0);
            if(!usableVector(semantic) || (embeddingFingerprint().equals(paper.get("embeddingFingerprint"))
                    && indexedDimensions>0 && semantic.length!=indexedDimensions))throw new IllegalStateException("Semantic embedding dimension mismatch");
            paper.put("semanticVector",semantic);paper.put("semanticFingerprint",embeddingFingerprint());
            paper.put("semanticSourceFingerprint",semanticSourceFingerprint(paper));
            paper.put("semanticModel",properties.getEmbedding().getModel());paper.put("semanticDimensions",semantic.length);
        } catch(RuntimeException failure) {warnings.add(SEMANTIC_WARNING);}
    }

    private boolean semanticIdentityValid(Map<String,Object> paper) {
        if(!model.embeddingConfigured() || !embeddingFingerprint().equals(paper.get("semanticFingerprint"))
                || !semanticSourceFingerprint(paper).equals(paper.get("semanticSourceFingerprint")))return false;
        var semantic=vector(paper.get("semanticVector"));
        return usableVector(semantic) && semantic.length==integer(paper.get("semanticDimensions"),0);
    }

    private static boolean usableVector(double[] vector) {
        return vector.length>0 && vector.length<=4096 && Arrays.stream(vector).allMatch(Double::isFinite)
                && Arrays.stream(vector).anyMatch(value->value!=0);
    }

    private static void clearSemanticIdentity(Map<String,Object> paper) {
        for(String key:List.of("semanticVector","semanticFingerprint","semanticSourceFingerprint","semanticModel","semanticDimensions"))paper.remove(key);
    }

    private static String semanticSourceFingerprint(Map<String,Object> paper) {
        return ScholarlyStructureParser.digest(paper.get("sha256")+":"+paper.get("parseRevision")+":"+semanticSample(paper));
    }

    private static String semanticSample(Map<String,Object> paper) {
        var sample=new StringBuilder();
        for(var block:list(paper.get("blocks"))) {
            String value=Objects.toString(block.get("text"),"")+"\n";
            sample.append(value,0,Math.min(value.length(),6000-sample.length()));
            if(sample.length()>=6000)break;
        }
        return sample.toString();
    }

    private void index(String project,Map<String,Object> paper,List<Map<String,Object>> pages,ResearchTasks.TaskContext task,List<String> warnings) {
        String paperId=paper.get("id").toString();
        int indexRevision=integer(paper.get("indexRevision"),0)+1;
        boolean requested=model.embeddingConfigured();
        String fingerprint=requested?embeddingFingerprint():"keyword";
        // Stable pending identity lets a retry reuse successful batches, while a source or model
        // change creates a distinct index. indexRevision is diagnostic metadata, not cache identity.
        String indexVersion=indexIdentity(paper,fingerprint);
        warnings.removeIf(EMBEDDING_WARNING::equals);
        var chunks=pageChunks(list(paper.get("blocks")));
        for(var chunk:chunks) {
            chunk.put("paperId",paperId);chunk.put("indexVersion",indexVersion);
            chunk.put("documentVersion",paper.get("documentVersion"));chunk.put("parseRevision",paper.get("parseRevision"));
        }
        // Page-paragraph indexing is bounded in batches. Existing vectors are reused on resume.
        boolean vectors=requested;int dimensions=0;
        for(int start=0;start<chunks.size();start+=8) {
            checkpoint(task,"建立索引 "+Math.min(chunks.size(),start+8)+" / "+chunks.size(),78+(int)(17.0*(start+1)/Math.max(1,chunks.size())));
            var batch=chunks.subList(start,Math.min(chunks.size(),start+8));
            boolean completeCache=true;
            for(var chunk:batch) {
                try {
                    var existing=store.get(project,"chunk",uuid(paperId+":"+chunk.get("id")+":"+indexVersion));
                    if(Objects.equals(existing.get("embeddingFingerprint"),fingerprint) && existing.get("vector")!=null) {
                        int cachedDimensions=vector(existing.get("vector")).length;
                        if(cachedDimensions<1 || (dimensions>0 && dimensions!=cachedDimensions)) {
                            completeCache=false;continue;
                        }
                        dimensions=cachedDimensions;
                        chunk.put("vector",existing.get("vector"));chunk.put("embeddingModel",existing.get("embeddingModel"));chunk.put("embeddingFingerprint",fingerprint);
                    } else completeCache=false;
                } catch(org.springframework.web.server.ResponseStatusException absent){completeCache=false;}
            }
            if(vectors && !completeCache) {
                try {
                    var embeddings=model.embed(batch.stream().map(c->Objects.toString(c.get("text"),"")).toList());
                    if(embeddings.size()!=batch.size())throw new IllegalStateException("Incomplete vector batch");
                    for(int i=0;i<batch.size();i++) {
                        var vector=embeddings.get(i);
                        if(vector.length<1 || vector.length>4096 || Arrays.stream(vector).anyMatch(value->!Double.isFinite(value))
                                || (dimensions>0 && dimensions!=vector.length))throw new IllegalStateException("Embedding dimension or value mismatch");
                        dimensions=vector.length;batch.get(i).put("vector",vector);batch.get(i).put("embeddingModel",properties.getEmbedding().getModel());batch.get(i).put("embeddingFingerprint",fingerprint);
                    }
                } catch(RuntimeException failure){vectors=false;warnings.add(EMBEDDING_WARNING);}
            }
            for(var chunk:batch)store.put(project,"chunk",uuid(paperId+":"+chunk.get("id")+":"+indexVersion),chunk);
        }
        if(requested && !vectors) {
            // Keep successful target vectors as pending cache. Serve a separate complete lexical
            // snapshot until all target batches are ready, so the active snapshot stays consistent.
            String keywordIndex=indexIdentity(paper,"keyword");
            for(var chunk:chunks) {
                var lexical=new LinkedHashMap<>(chunk);lexical.put("indexVersion",keywordIndex);
                lexical.remove("vector");lexical.remove("embeddingModel");lexical.remove("embeddingFingerprint");
                store.put(project,"chunk",uuid(paperId+":"+chunk.get("id")+":"+keywordIndex),lexical);
            }
            indexVersion=keywordIndex;
        }
        paper.put("indexVersion",indexVersion);paper.put("indexRevision",indexRevision);paper.put("chunkCount",chunks.size());paper.put("actualMode",vectors?"HYBRID":"KEYWORD");
        if(vectors) {paper.put("embeddingFingerprint",fingerprint);paper.put("embeddingModel",properties.getEmbedding().getModel());paper.put("embeddingDimensions",dimensions);}
        else {paper.remove("embeddingFingerprint");paper.remove("embeddingModel");paper.remove("embeddingDimensions");}
    }

    private static String indexIdentity(Map<String,Object> paper,String fingerprint) {
        return ScholarlyStructureParser.digest(paper.get("id")+":"+paper.get("sha256")+":"+paper.get("parseRevision")+":"+fingerprint).substring(0,24);
    }

    public Map<String,Object> structure(String project,String paperId) { return repairCachedVersion(project,store.get(project,"paper",paperId)); }

    public Map<String,Object> structure(String project,String paperId,int parseRevision) {
        if(parseRevision<1)throw new IllegalArgumentException("解析修订必须为正整数");
        var current=store.get(project,"paper",paperId);
        if(integer(current.get("parseRevision"),1)==parseRevision)return repairCachedVersion(project,current);
        var historical=store.get(project,"paper_revision",uuid(paperId+":parse:"+parseRevision));
        var result=new LinkedHashMap<>(historical);result.put("snapshotId",historical.get("id"));result.put("id",paperId);
        return result;
    }

    public Map<String,Object> resolveDuplicate(String project,String paperId,String decision) {
        if(!Set.of("KEEP_BOTH","PREFER_EXISTING","PREFER_NEW").contains(decision))throw new IllegalArgumentException("请选择保留策略");
        var paper=store.get(project,"paper",paperId);var candidates=list(paper.get("duplicateCandidates"));
        if(!"KEEP_BOTH".equals(decision) && candidates.isEmpty())throw new IllegalArgumentException("没有可确认的同文候选");
        paper.put("duplicateDecision",decision);paper.put("preferred",!"PREFER_EXISTING".equals(decision));
        if(!candidates.isEmpty()) {
            var other=store.get(project,"paper",Objects.toString(candidates.getFirst().get("paperId")));
            if(!"KEEP_BOTH".equals(decision)) {other.put("preferred","PREFER_EXISTING".equals(decision));store.put(project,"paper",other.get("id").toString(),other);}
        }
        return store.put(project,"paper",paperId,paper);
    }

    private List<Map<String,Object>> duplicates(String project,Map<String,Object> paper) {
        var result=new ArrayList<Map<String,Object>>();String content=text(list(paper.get("blocks")));
        if(content.length()<200)return result;
        for(var other:store.list(project,"paper")) {
            if(Objects.equals(paper.get("id"),other.get("id")) || list(other.get("blocks")).isEmpty())continue;
            restoreNativeVersion(project,other);
            double similarity=ScholarlyStructureParser.overlap(content,text(list(other.get("blocks"))));
            double vector=semanticIdentityValid(paper) && semanticIdentityValid(other)
                    ?cosine(vector(paper.get("semanticVector")),other.get("semanticVector")):0;
            if(similarity<.65 && vector<.93)continue;
            var candidate=new LinkedHashMap<String,Object>();candidate.put("paperId",other.get("id"));candidate.put("title",other.get("title"));candidate.put("contentOverlap",similarity);
            candidate.put("semanticSimilarity",vector);candidate.put("identityStatus",similarity>=.85?"HIGH_CONTENT_OVERLAP":"REVIEW_REQUIRED");
            String version=Objects.toString(paper.get("sourceVersion"),""),existing=Objects.toString(other.get("sourceVersion"),"");
            String recommendation="内容高度重合，请核对论文身份后选择保留策略";
            if(sameArxiv(version,existing) && versionNumber(existing)>versionNumber(version))recommendation="库中已有较新的arXiv版本，建议保留已有版本";
            candidate.put("recommendation",recommendation);candidate.put("differences",differences(content,text(list(other.get("blocks")))));result.add(candidate);
        }
        return result;
    }

    private Map<String,Object> repairCachedVersion(String project,Map<String,Object> paper) {
        boolean changed=restoreNativeVersion(project,paper);
        var candidates=new ArrayList<Map<String,Object>>();
        for(var original:list(paper.get("duplicateCandidates"))) {
            var candidate=new LinkedHashMap<>(original);
            try {
                var other=store.get(project,"paper",candidate.get("paperId").toString());restoreNativeVersion(project,other);
                String current=Objects.toString(paper.get("sourceVersion"),""),existing=Objects.toString(other.get("sourceVersion"),"");
                if(sameArxiv(current,existing) && versionNumber(existing)>versionNumber(current)) {
                    String advice="库中已有较新的arXiv版本，建议保留已有版本";
                    if(!advice.equals(candidate.get("recommendation"))) {candidate.put("recommendation",advice);changed=true;}
                }
            } catch(org.springframework.web.server.ResponseStatusException missing) { }
            candidates.add(candidate);
        }
        if(!changed)return paper;
        paper.put("duplicateCandidates",candidates);
        return store.put(project,"paper",paper.get("id").toString(),paper);
    }

    private boolean restoreNativeVersion(String project,Map<String,Object> paper) {
        if(!Objects.toString(paper.get("sourceVersion"),"").isBlank())return false;
        StringBuilder raw=new StringBuilder();
        for(int page=1;page<=3;page++) {
            var cached=findPage(project,pageId(paper.get("id").toString(),page));
            if(cached!=null)raw.append(Objects.toString(cached.get("nativeText"),"")).append('\n');
        }
        String version=sourceVersion(raw.toString());
        if(version.isBlank())return false;
        paper.put("sourceVersion",version);paper.put("sourceVersionEvidence","ORIGINAL_PDF_NATIVE_TEXT");
        store.put(project,"paper",paper.get("id").toString(),paper);return true;
    }

    public Map<String,Object> ask(String project,List<String> paperIds,String question) {
        if(question==null || question.isBlank() || question.length()>4000)throw new IllegalArgumentException("请输入4000字以内的问题");
        List<String> selected=selected(project,paperIds);
        var candidates=new ArrayList<Map<String,Object>>();var comparison=new ArrayList<Map<String,Object>>();
        var all=store.list(project,"chunk");boolean semantic=model.embeddingConfigured();double[] queryVector=null;
        var scope=all.stream().filter(chunk->selected.contains(chunk.get("paperId"))).toList();
        double[] scores=ScientificBm25.scores(question,scope.stream().map(chunk->Objects.toString(chunk.get("text"),"")).toList());
        var lexicalScores=new HashMap<String,Double>();for(int i=0;i<scope.size();i++)lexicalScores.put(scope.get(i).get("id").toString(),scores[i]);
        boolean bibliographic=question.toLowerCase(Locale.ROOT).matches(".*(?:reference|citation|doi|author|参考文献|引用信息|作者).*" );
        if(semantic)try{queryVector=model.embed(List.of(question)).getFirst();}catch(RuntimeException ignored){semantic=false;}
        for(String paperId:selected) {
            var paper=store.get(project,"paper",paperId);String current=Objects.toString(paper.get("indexVersion"),"");
            var hits=new ArrayList<Map<String,Object>>();
            for(var chunk:all) {
                if(!paperId.equals(chunk.get("paperId")) || !current.equals(chunk.get("indexVersion")))continue;
                double lexical=lexicalScores.getOrDefault(chunk.get("id").toString(),0.0);double vector=queryVector==null?0:cosine(queryVector,chunk.get("vector"));
                if(!bibliographic && "reference".equals(chunk.get("type"))) {lexical*=.1;vector*=.1;}
                if(lexical<=0 && vector<.45)continue;
                var hit=new LinkedHashMap<>(chunk);hit.put("score",lexical+Math.max(0,vector));hit.put("title",paper.get("title"));hit.put("sourceVersion",paper.get("sourceVersion"));hits.add(hit);
            }
            hits.sort(Comparator.comparingDouble(h->-((Number)h.get("score")).doubleValue()));
            var top=ScientificEvidenceSelector.select(question,hits,4);candidates.addAll(top);
            var publicEvidence = new ArrayList<Map<String,Object>>();
            for (var hit : top) {
                var excerpt = new LinkedHashMap<String,Object>();
                for (String key : List.of("paperId", "blockId", "id", "page", "bbox", "text")) if (hit.containsKey(key)) excerpt.put(key, hit.get(key));
                publicEvidence.add(excerpt);
            }
            comparison.add(new LinkedHashMap<>(Map.of("paperId",paperId,"title",paper.get("title"),"sourceVersion",Objects.toString(paper.get("sourceVersion"),"未标注"),"status",top.isEmpty()?"NO_EVIDENCE":"EVIDENCE_FOUND","evidence",publicEvidence)));
        }
        if(candidates.isEmpty())return Map.of("status","NO_EVIDENCE","answer","所选论文中没有找到足以回答该问题的证据。","citations",List.of(),"comparison",comparison,"actualMode",semantic?"HYBRID":"KEYWORD");
        var numbered=new ArrayList<Map<String,Object>>();StringBuilder source=new StringBuilder("问题："+question+"\n");
        for(var hit:candidates) {
            var anchor=new LinkedHashMap<String,Object>();
            for(String key:List.of("paperId","title","sourceVersion","documentVersion","parseRevision","indexVersion","page","id","blockId","sourceBlockIds","bbox","text"))if(hit.get(key)!=null)anchor.put(key,hit.get(key));
            anchor.put("label",numbered.size()+1);numbered.add(anchor);
            source.append("\n[").append(numbered.size()).append("] ").append(anchor.get("title")).append(" 源版本 ").append(Objects.toString(anchor.get("sourceVersion"),"未标注")).append(" 第").append(anchor.get("page")).append("页\n").append(anchor.get("text"));
        }
        String instruction="只根据证据回答问题，跨论文比较必须逐篇给证据，每篇分别输出有支持的claims，缺少证据写入missing。text写科学事实，版本和页码由系统按引用元数据分组展示。返回严格JSON对象 {\"claims\":[{\"text\":\"中文事实陈述\",\"citation\":1,\"quote\":\"该编号资料中支持陈述的逐字原文\"}],\"missing\":[\"缺失信息\"]}。证据不足就claims空数组，不用常识补充。每条quote必须逐字存在于对应证据。";
        String response=model.generate(instruction,source.toString());
        var answered=new LinkedHashMap<String,List<String>>();
        var validated=validateClaims(response,numbered,answered);
        var missing=selected.stream().filter(id->!answered.containsKey(id)).toList();
        var paragraphs=new ArrayList<String>();
        for(var row:comparison) {
            String id=row.get("paperId").toString();
            row.put("answerStatus",answered.containsKey(id)?"ANSWERED":"NO_SUPPORTED_CLAIM");
            if(answered.containsKey(id))paragraphs.add((selected.size()>1?"### "+row.get("title")+"（"+row.get("sourceVersion")+"）\n\n":"")+String.join("\n\n",answered.get(id)));
        }
        if(!validated.isEmpty() && !missing.isEmpty())paragraphs.add("部分所选文献尚无通过原文与数值核验的回答，请查看各文献的回答状态。");
        var result=new LinkedHashMap<String,Object>();result.put("status",validated.isEmpty()?"NO_EVIDENCE":missing.isEmpty()?"ANSWERED":"PARTIAL");
        result.put("answer",validated.isEmpty()?"模型输出未通过逐字证据与数值核验，请查看原文证据。":String.join("\n\n",paragraphs));
        result.put("missingPaperIds",missing);
        result.put("citations",numbered);result.put("comparison",comparison);result.put("actualMode",semantic?"HYBRID":"KEYWORD");
        result.put("verification","引用原文与数值已做机械核验，语义支持仍须核对原文");
        return result;
    }

    private List<String> validateClaims(String generated,List<Map<String,Object>> sources,Map<String,List<String>> answered) {
        var claims=new ArrayList<String>();
        try {
            var root=json.readTree(generated.replaceAll("^```(?:json)?\\s*|\\s*```$",""));
            for(var claim:root.path("claims")) {
                int index=claim.path("citation").asInt(0);String text=claim.path("text").asText("").strip(),quote=claim.path("quote").asText("").strip();
                if(index<1 || index>sources.size() || text.isEmpty() || quote.length()<5)continue;
                String source=Objects.toString(sources.get(index-1).get("text"),"");
                if(!source.contains(quote) || !claimNumbersCovered(text,quote,sources.get(index-1)))continue;
                String rendered=text+" ["+index+"]\n> "+quote;
                claims.add(rendered);
                answered.computeIfAbsent(sources.get(index-1).get("paperId").toString(),ignored->new ArrayList<>()).add(rendered);
            }
        } catch(Exception ignored){answered.clear();return List.of();}
        return claims;
    }

    private boolean claimNumbersCovered(String claim,String quote,Map<String,Object> source) {
        int page=integer(source.get("page"),0);
        var references=CLAIM_PAGE.matcher(claim);
        var scientificText=new StringBuilder();
        while(references.find()) {
            String citedPage=references.group(1)==null?references.group(2):references.group(1);
            if(page<1 || !String.valueOf(page).equals(citedPage))return false;
            references.appendReplacement(scientificText,"");
        }
        references.appendTail(scientificText);
        return ScientificNumbers.covered(scientificText.toString(),quote);
    }

    public Map<String,Object> translate(String project,String paperId,String language) {
        return translate(project,paperId,language,null);
    }

    public Map<String,Object> translate(String project,String paperId,String language,ResearchTasks.TaskContext task) {
        if(!Set.of("zh","en").contains(language))throw new IllegalArgumentException("翻译目标支持zh或en");
        var paper=store.get(project,"paper",paperId);var blocks=list(paper.get("blocks"));if(blocks.isEmpty())throw new IllegalArgumentException("请先解析论文");
        var translations=new ArrayList<Map<String,Object>>();StringBuilder markdown=new StringBuilder();
        String key=paperId+":"+paper.get("parseRevision")+":"+language;
        String artifactId=uuid("translation:"+key);
        try {
            var existing=store.get(project,"artifact",artifactId);
            checkpoint(task,"译文草稿已保存",95);
            return existing;
        } catch(org.springframework.web.server.ResponseStatusException missing) {
            if(missing.getStatusCode().value()!=404)throw missing;
        }
        var previous=store.list(project,"translation_segment");
        int index=0;
        for(var block:blocks) {
            checkpoint(task,"翻译第 "+(++index)+" / "+blocks.size()+" 段",5+(int)(90.0*index/blocks.size()));
            String text=Objects.toString(block.get("text"),"");if(text.isBlank())continue;
            String segmentId=uuid(key+":"+block.get("id"));Map<String,Object> cached=previous.stream().filter(s->segmentId.equals(s.get("id"))).findFirst().orElse(null);
            String translated;
            if(cached!=null)translated=Objects.toString(cached.get("translated"),"");
            else {
                var protectedText=ProtectedTranslation.protect(text);
                String generated=model.generate("将以下学术原文精准翻译为"+("zh".equals(language)?"简体中文":"学术英文")+"。仅输出译文。RSLITERAL_保护标记必须逐字完整保留一次。保留数字、单位、否定、比较与因果关系，不补充说明。",protectedText.text());
                translated=protectedText.restore(generated);
                cached=store.put(project,"translation_segment",segmentId,Map.of("paperId",paperId,"blockId",block.get("id"),"translated",translated,"language",language,"parseRevision",paper.get("parseRevision")));
            }
            translations.add(Map.of("blockId",block.get("id"),"page",block.get("page"),"source",text,"translated",translated));
            markdown.append(translated).append("\n\n");
        }
        String fileRef=store.saveFile(project,new ByteArrayInputStream(markdown.toString().getBytes(StandardCharsets.UTF_8)),50*1024*1024);
        var artifact=new LinkedHashMap<String,Object>();artifact.put("type","translation");artifact.put("title",paper.get("title")+" · "+language);artifact.put("content",markdown.toString());
        artifact.put("paperId",paperId);artifact.put("data",Map.of("segments",translations,"language",language));artifact.put("fileRef",fileRef);artifact.put("evidence",List.of(Map.of("paperId",paperId,"documentVersion",paper.get("documentVersion"),"parseRevision",paper.get("parseRevision"))));
        return store.put(project,"artifact",artifactId,artifact);
    }

    public Map<String,Object> page(String project,String paperId,int pageNo) {
        var paper=store.get(project,"paper",paperId);
        if(pageNo<1 || pageNo>integer(paper.get("pageCount"),0))throw new IllegalArgumentException("页码超出文档范围");
        return store.get(project,"page",pageId(paperId,pageNo));
    }

    public byte[] pageImage(String project,String paperId,int pageNo) {
        var paper=store.get(project,"paper",paperId);
        if(pageNo<1 || pageNo>integer(paper.get("pageCount"),0))throw new IllegalArgumentException("页码超出文档范围");
        try(var pdf=Loader.loadPDF(store.file(project,paper.get("fileRef").toString()).toFile())) {return renderer.render(pdf,pageNo);}
        catch(IOException failure){throw new IllegalStateException("原页预览无法读取",failure);}
    }

    public List<String> selected(String project,List<String> ids) {
        if(ids==null || ids.isEmpty())throw new IllegalArgumentException("请明确选择要使用的论文");
        if(ids.size()>30)throw new IllegalArgumentException("单次分析最多30篇论文");
        for(String id:ids)store.get(project,"paper",id);return new ArrayList<>(new LinkedHashSet<>(ids));
    }

    private void enrichGrobidAnchors(Map<String,Object> paper,List<Map<String,Object>> blocks) {
        for(var reference:list(paper.get("references"))) {
            String raw=Objects.toString(reference.get("raw"),"");
            String coords=Objects.toString(reference.get("coords"),"");
            if(!coords.isBlank()) {
                try {reference.put("page",Integer.parseInt(coords.split(",")[0]));}
                catch(NumberFormatException ignored) { }
            }
            for(var block:blocks) {
                String content=Objects.toString(block.get("text"),"");
                if(content.length()>20 && ScholarlyStructureParser.normalized(raw).contains(ScholarlyStructureParser.normalized(content))) {
                    reference.put("blockId",block.get("id"));reference.putIfAbsent("page",block.get("page"));break;
                }
            }
        }
        if(!list(paper.get("grobidHeadings")).isEmpty()) {
            var sections=new ArrayList<>(list(paper.get("sections")));
            for(var heading:list(paper.get("grobidHeadings"))) {
                String label=Objects.toString(heading.get("title"),"");
                if(sections.stream().anyMatch(s->Objects.toString(s.get("title"),"").contains(label)))continue;
                for(var block:blocks) {
                    if(!ScholarlyStructureParser.normalized(Objects.toString(block.get("text"),"")).endsWith(ScholarlyStructureParser.normalized(label)))continue;
                    var section=new LinkedHashMap<String,Object>();
                    section.put("id","s-"+block.get("id"));section.put("title",label);section.put("blockId",block.get("id"));section.put("page",block.get("page"));
                    String number=Objects.toString(heading.get("number"),"");
                    section.put("level",number.matches("\\d+(?:\\.\\d+){0,2}")?number.split("\\.").length:1);
                    section.put("method","GROBID_HEADING_WITH_SOURCE_MATCH");sections.add(section);break;
                }
            }
            paper.put("sections",sections);
        }
    }

    private List<Map<String,Object>> pageChunks(List<Map<String,Object>> blocks) {
        var chunks=new ArrayList<Map<String,Object>>();
        Map<String,Object> current=null;
        for(var block:blocks) {
            String content=Objects.toString(block.get("text"),"");
            if(content.length()<8 || "heading".equals(block.get("type")))continue;
            boolean sameScope=current!=null && Objects.equals(current.get("page"),block.get("page"))
                    && Objects.equals(current.get("sectionId"),block.get("sectionId"));
            if(!sameScope || Objects.toString(current.get("text"),"").length()+content.length()>1500) {
                current=new LinkedHashMap<>(block);current.put("blockId",block.get("id"));
                current.put("sourceBlockIds",new ArrayList<>(List.of(block.get("id"))));chunks.add(current);
            } else {
                current.put("text",current.get("text")+"\n"+content);
                @SuppressWarnings("unchecked") var ids=(List<Object>)current.get("sourceBlockIds");ids.add(block.get("id"));
                // The first block remains the navigation anchor. Multiple source blocks are listed explicitly.
                current.remove("bbox");
            }
        }
        return chunks;
    }
    private Map<String,Object> findPage(String project,String pageId) {
        try{return store.get(project,"page",pageId);}catch(org.springframework.web.server.ResponseStatusException missing){if(missing.getStatusCode().value()!=404)throw missing;return null;}
    }
    private static String pageId(String paper,int page) { return uuid(paper+":"+page); }
    private static String uuid(String key) { return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString(); }
    private static int integer(Object value,int fallback) { return value instanceof Number n?n.intValue():fallback; }

    private static void checkpoint(ResearchTasks.TaskContext task,String step,int progress) {
        if(task!=null) task.checkpoint(step,progress);
        else if(Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> map(Object value) {
        return value instanceof Map<?,?>?(Map<String,Object>)value:new LinkedHashMap<>();
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> list(Object value) {
        return value instanceof List<?>?(List<Map<String,Object>>)value:List.of();
    }
    private static String text(List<Map<String,Object>> blocks) {
        StringBuilder all=new StringBuilder();
        for(var block:blocks) all.append(block.get("text")).append('\n');
        return all.toString();
    }
    private static String hashFile(Path file) {
        try(var input=Files.newInputStream(file)) {
            var digest=MessageDigest.getInstance("SHA-256");
            byte[] buffer=new byte[65536];int read;
            while((read=input.read(buffer))>=0) digest.update(buffer,0,read);
            return HexFormat.of().formatHex(digest.digest());
        } catch(Exception failure) { throw new IllegalStateException("无法校验原文件",failure); }
    }
    private static String sourceVersion(String text) {
        // Rotated PDF margin text can arrive as one glyph per line. The marker and identifier
        // remain source-derived after whitespace normalization, independently of the filename.
        String compact=text.substring(0,Math.min(24000,text.length())).replaceAll("\\s+","");
        var matcher=Pattern.compile("(?i)arxiv:?(\\d{4}\\.\\d{4,5}v\\d+)").matcher(compact);
        return matcher.find()?matcher.group(1):"";
    }
    private static boolean sameArxiv(String first,String second) {
        return !first.isBlank() && first.replaceAll("v\\d+$","").equals(second.replaceAll("v\\d+$",""));
    }
    private static int versionNumber(String value) {
        try { return Integer.parseInt(value.replaceAll(".*v","")); }
        catch(NumberFormatException unknown) { return 0; }
    }
    private static List<String> differences(String current,String other) {
        var previous=new HashSet<>(Arrays.asList(other.split("\\R")));
        return Arrays.stream(current.split("\\R")).filter(line->line.length()>30&&!previous.contains(line)).limit(8).toList();
    }
    private static double cosine(double[] query,Object vector) {
        if(!(vector instanceof List<?> values)||values.size()!=query.length) return 0;
        double dot=0,queryNorm=0,valueNorm=0;
        for(int i=0;i<query.length;i++) {
            if(!(values.get(i) instanceof Number number)) return 0;
            double value=number.doubleValue();
            dot+=query[i]*value;queryNorm+=query[i]*query[i];valueNorm+=value*value;
        }
        return queryNorm>0&&valueNorm>0?dot/Math.sqrt(queryNorm*valueNorm):0;
    }
    private static double[] vector(Object value) {
        if(value instanceof double[] result) return result;
        if(!(value instanceof List<?> list)) return new double[0];
        double[] result=new double[list.size()];
        for(int i=0;i<list.size();i++) if(list.get(i) instanceof Number number) result[i]=number.doubleValue();
        return result;
    }

    private static final class PositionedStripper extends PDFTextStripper {
        final List<Map<String,Object>> lines=new ArrayList<>();double width,height;boolean mathFont;
        PositionedStripper() throws IOException {super();}
        @Override protected void writeString(String text,List<TextPosition> positions) throws IOException {
            if(!text.isBlank()&&!positions.isEmpty()) {
                double x=Double.MAX_VALUE,y=Double.MAX_VALUE,right=0,bottom=0;
                for(var p:positions) {x=Math.min(x,p.getXDirAdj());y=Math.min(y,p.getYDirAdj()-p.getHeightDir());right=Math.max(right,p.getXDirAdj()+p.getWidthDirAdj());bottom=Math.max(bottom,p.getYDirAdj());
                    String font=p.getFont().getName().toLowerCase(Locale.ROOT);if(font.matches(".*(?:cambria.?math|cmsy|cmex|cmmi|stix).*"))mathFont=true;}
                double fontSize=positions.stream().mapToDouble(TextPosition::getFontSizeInPt).average().orElse(0);
                lines.add(Map.of("text",text,"fontSize",fontSize,"bbox",List.of(Math.max(0,x/width),Math.max(0,y/height),Math.min(1,right/width),Math.min(1,bottom/height))));
            }
            super.writeString(text,positions);
        }
    }
}
