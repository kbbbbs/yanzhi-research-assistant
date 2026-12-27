package com.cupk.research.core;

import com.cupk.aiacademy.rag.ocr.OcrResultNormalizer;
import com.cupk.aiacademy.rag.visual.VisualCropper;
import com.cupk.research.documents.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.springframework.http.HttpStatus.*;

@Service
public class ResearchRegionReview {
    private static final String KIND="region_preview";
    private final ResearchStore store;
    private final ResearchDocuments documents;
    private final Semaphore localSlots=new Semaphore(2);

    public ResearchRegionReview(ResearchStore store,ResearchDocuments documents) {
        this.store=store;this.documents=documents;
    }

    private static int integer(Map<String,Object> input,String key) {
        if(!(input.get(key) instanceof Number value) || value.intValue()!=value.doubleValue() || value.intValue()<0)
            throw new IllegalArgumentException("缺少有效的页内位置或修订号");
        return value.intValue();
    }

    private static void check(Map<String,Object> paper,int revision) {
        if(Boolean.TRUE.equals(paper.get("archived")) || !Set.of("READY","PARTIAL").contains(paper.get("status"))
                || revision!=integer(paper,"parseRevision"))
            throw new ResponseStatusException(CONFLICT,"文献已归档、处理中或修订已变，请重新打开当前解析");
        if(!Objects.toString(paper.get("filename"),"").toLowerCase(Locale.ROOT).endsWith(".pdf"))
            throw new IllegalArgumentException("请打开 PDF 原页核对");
    }

    public Map<String,Object> describe(int owner,String project,String id,int page,int revision) {
        store.requireProject(project,owner);
        var paper=store.get(project,"paper",id);
        check(paper,revision);
        var source=documents.page(project,id,page);
        var result=new ReviewedPage(source).describe(source);
        result.put("page",page);
        result.put("parseRevision",revision);
        if(!Objects.equals(paper.get("revision"),store.get(project,"paper",id).get("revision")))
            throw new ResponseStatusException(CONFLICT,"解析已变更，请重新打开");
        return result;
    }

    public Map<String,Object> preview(int owner,String project,String id,int page,Map<String,Object> input) {
        store.requireProject(project,owner);
        var paper=store.get(project,"paper",id);
        int revision=integer(input,"parseRevision");
        check(paper,revision);
        var box=ResearchPageOcrRepair.bounds(input.get("bbox"));
        var source=documents.page(project,id,page);
        int start=integer(input,"start"),end=integer(input,"end");
        var reading=new ReviewedPage(source);
        String oldText=reading.selected(start,end);
        String mode=Objects.toString(input.get("mode"),"");
        if("CONFIGURED".equals(mode) && !Boolean.TRUE.equals(input.get("allowExternalOcr")))
            throw new IllegalArgumentException("请明确同意仅向已配置 OCR 发送此次选区");
        if(!Set.of("LOCAL","CONFIGURED","MANUAL").contains(mode))
            throw new IllegalArgumentException("请选择识别方式");
        var png=documents.pageImage(project,id,page);
        VisualCropper.Cropped crop;
        try { crop=new VisualCropper().crop(png,box); }
        catch(RuntimeException invalid) { throw new IllegalArgumentException("原图区域过小或无法读取，请重新框选"); }
        String text=switch(mode) {
            case "LOCAL" -> local(crop.png());
            case "CONFIGURED" -> configured(crop.png());
            default -> input.get("text") instanceof String manual?manual:"";
        };
        text=text.replace("\r\n","\n").replace('\r','\n').strip();
        if(text.isBlank() || text.length()>20_000 || text.contains("\0"))
            throw new IllegalArgumentException("未识别到有效文字或内容超过两万字，请调整选区");
        boolean numberedReference=Boolean.TRUE.equals(input.get("numberedReference"));
        if(numberedReference) {
            text=text.replaceAll("\\s*\\n\\s*"," ");
            if(!text.matches("^\\[\\d{1,6}]\\s*\\S.*$") ||
                    start!=end && ((start>0 && reading.text().charAt(start-1)!='\n')
                            || end<reading.text().length() && reading.text().charAt(end)!='\n'))
                throw new IllegalArgumentException("请按 [序号] 书目信息 补录一条完整文献，或取消勾选书目");
        }
        if((numberedReference || Boolean.TRUE.equals(input.get("insertLine"))) && start==end) {
            String pageText=reading.text();
            if(start>0 && pageText.charAt(start-1)!='\n')text="\n"+text;
            if(end<pageText.length() && pageText.charAt(end)!='\n')text+="\n";
        }
        if(text.equals(oldText))throw new IllegalArgumentException("与旧文本相同，无需生成修订");
        var record=new LinkedHashMap<String,Object>();
        record.put("paperId",id);record.put("page",page);record.put("bbox",box);
        record.put("mode",mode);record.put("start",start);record.put("end",end);
        record.put("numberedReference",numberedReference);
        record.put("oldText",oldText);record.put("newText",text);record.put("parseRevision",revision);
        record.put("sha256",paper.get("sha256"));record.put("documentVersion",paper.get("documentVersion"));
        record.put("paperRevision",paper.get("revision"));record.put("pageRevision",source.get("revision"));
        record.put("expiresAt",Instant.now().plusSeconds(900).toString());
        validateCurrent(record,store.get(project,"paper",id),documents.page(project,id,page));
        var preview=store.put(project,KIND,null,record);
        record.put("previewId",preview.get("id"));
        return record;
    }

    private void validateCurrent(Map<String,Object> preview,Map<String,Object> paper,Map<String,Object> page) {
        check(paper,integer(preview,"parseRevision"));
        if(!Objects.equals(preview.get("sha256"),paper.get("sha256"))
                || !Objects.equals(preview.get("documentVersion"),paper.get("documentVersion"))
                || !Objects.equals(preview.get("paperRevision"),paper.get("revision"))
                || !Objects.equals(preview.get("pageRevision"),page.get("revision"))
                || Instant.now().isAfter(Instant.parse(preview.get("expiresAt").toString())))
            throw new ResponseStatusException(CONFLICT,"预览已过期或页面已更改，请重新预览");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> finish(int owner,String project,String id,int page,Map<String,Object> input,boolean confirm) {
        store.requireProject(project,owner);
        var paper=store.lockPaper(project,id);
        String previewId=Objects.toString(input.get("previewId"),"");
        var receipt=store.get(project,KIND,previewId);
        if(!id.equals(receipt.get("paperId")) || page!=integer(receipt,"page"))
            throw new ResponseStatusException(NOT_FOUND,"预览不存在");
        if(!confirm) {
            store.delete(project,KIND,previewId);
            return Map.of("cancelled",true);
        }
        if(integer(input,"parseRevision")!=integer(receipt,"parseRevision")
                || !ResearchPageOcrRepair.bounds(input.get("bbox")).equals(receipt.get("bbox")))
            throw new ResponseStatusException(CONFLICT,"选区或修订已变，请重新预览");
        var source=documents.page(project,id,page);
        validateCurrent(receipt,paper,source);
        new ReviewedPage(source).replace(source,receipt);
        var revised=documents.applyReviewedPage(project,paper,source);
        store.delete(project,KIND,previewId);
        return Map.of("paperId",id,"page",page,"parseRevision",revised.get("parseRevision"),
                "indexVersion",revised.get("indexVersion"),"actualMode",revised.get("actualMode"),
                "chunkCount",revised.get("chunkCount"),"status",revised.get("status"));
    }

    private String configured(byte[] crop) {
        try {
            var result=documents.recognizeDocument(crop);
            if(result.errorCode()==null)return new OcrResultNormalizer().normalize(result.rawText()).text();
        } catch(RuntimeException unavailable) { /* Keep provider diagnostics private. */ }
        throw new ResponseStatusException(SERVICE_UNAVAILABLE,"已配置的 OCR 未返回完整结果，请重试或人工补录");
    }

    private String local(byte[] crop) {
        if(!localSlots.tryAcquire())throw new ResponseStatusException(TOO_MANY_REQUESTS,"本地识别正忙，请稍后再试");
        Process process=null;
        try {
            var command=new ProcessBuilder("tesseract","stdin","stdout","-l","eng","--psm","6");
            command.redirectError(ProcessBuilder.Redirect.DISCARD);
            var child=process=command.start();
            // Send pixels through pipes only. Bound both I/O and execution, including stalled readers.
            FutureTask<String> io=new FutureTask<>(()->{
                try(var stream=child.getOutputStream()) {stream.write(crop);}
                try(var output=child.getInputStream()) {
                    return new String(output.readNBytes(100_000),StandardCharsets.UTF_8);
                }
            });
            Thread.startVirtualThread(io);
            if(child.waitFor(30,TimeUnit.SECONDS) && child.exitValue()==0)return io.get(2,TimeUnit.SECONDS);
        } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
        catch(IOException|ExecutionException|TimeoutException unavailable) { /* Safe failure below. */ }
        finally {if(process!=null && process.isAlive())process.destroyForcibly();localSlots.release();}
        throw new ResponseStatusException(SERVICE_UNAVAILABLE,"本机 Tesseract 英文识别不可用或超时。可人工补录，未发送图片。");
    }
}
