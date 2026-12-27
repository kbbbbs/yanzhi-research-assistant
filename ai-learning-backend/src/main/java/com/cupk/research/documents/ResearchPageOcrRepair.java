package com.cupk.research.documents;

import com.cupk.aiacademy.rag.ocr.OcrModelClient;
import com.cupk.aiacademy.rag.ocr.OcrResultNormalizer;
import com.cupk.aiacademy.rag.visual.VisualCropper;
import com.cupk.research.core.ResearchStore;
import com.cupk.research.core.ResearchTasks;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Source-bound OCR patches preserve the first recognition and can resume after a parse failure. */
@Service
public class ResearchPageOcrRepair {
    private final ResearchStore store;
    private final ResearchDocuments documents;
    private final java.util.function.Function<byte[], OcrModelClient.Recognition> recognize;
    private final VisualCropper cropper;

    @Autowired
    public ResearchPageOcrRepair(ResearchStore store, ResearchDocuments documents) {
        this(store, documents, documents::recognizeDocument, new VisualCropper());
    }

    ResearchPageOcrRepair(ResearchStore store, ResearchDocuments documents, OcrModelClient ocr, VisualCropper cropper) {
        this(store, documents, image -> ocr.recognizeDocument(image, "image/png"), cropper);
    }

    private ResearchPageOcrRepair(ResearchStore store, ResearchDocuments documents,
                                  java.util.function.Function<byte[], OcrModelClient.Recognition> recognize,
                                  VisualCropper cropper) {
        this.store = store;
        this.documents = documents;
        this.recognize = recognize;
        this.cropper = cropper;
    }

    public static List<Integer> bounds(Object input) {
        if (!(input instanceof List<?> values) || values.size() != 4)
            throw new IllegalArgumentException("请选择四个0至999整数定义的原页区域");
        var result = new ArrayList<Integer>();
        for (Object value : values) {
            if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())
                    || number.doubleValue() != number.intValue() || number.intValue() < 0 || number.intValue() > 999)
                throw new IllegalArgumentException("原页区域坐标需为0至999整数");
            result.add(number.intValue());
        }
        if (result.get(0) >= result.get(2) || result.get(1) >= result.get(3))
            throw new IllegalArgumentException("原页区域的右下角需位于左上角之后");
        return List.copyOf(result);
    }

    public Map<String,Object> repair(String project, String paperId, int pageNo, List<Integer> coordinates,
                                      ResearchTasks.TaskContext task) {
        List<Integer> bbox = bounds(coordinates);
        checkpoint(task, "核对原页与识别区域", 5);
        var paper = store.get(project, "paper", paperId);
        String sourceHash = Objects.toString(paper.get("sha256"), "");
        Object documentVersion = paper.get("documentVersion");
        String taskKey = task == null ? "direct" : task.taskId();
        String operationId = UUID.nameUUIDFromBytes((paperId + ":" + sourceHash + ":" + documentVersion + ":" + pageNo + ":" + bbox + ":" + taskKey)
                .getBytes(StandardCharsets.UTF_8)).toString();
        var completed = find(project, "ocr_repair", operationId);
        if (completed != null) return completed;
        var page = documents.page(project, paperId, pageNo);
        if (Objects.toString(page.get("ocrRaw"), "").isBlank())
            throw new IllegalArgumentException("本入口用于补全已有OCR页的参考文献，请先完成该页OCR");
        var originalLabels = labels(paper);
        var regions = maps(page.get("ocrRegions"));
        boolean cached = regions.stream().anyMatch(region -> operationId.equals(region.get("id")));
        if (!cached) {
            var image = cropper.crop(documents.pageImage(project, paperId, pageNo), bbox);
            checkpoint(task, "识别所选原页区域", 20);
            var recognition = recognize.apply(image.png());
            checkpoint(task, "核对区域识别结果", 50);
            if (recognition.errorCode() != null) throw new IllegalStateException(recognition.errorCode());
            String text = new OcrResultNormalizer().normalize(recognition.rawText()).text();
            var currentPaper = store.get(project, "paper", paperId);
            if (!Objects.equals(sourceHash, currentPaper.get("sha256"))
                    || !Objects.equals(documentVersion, currentPaper.get("documentVersion")))
                throw new IllegalStateException("识别期间原件版本已变化，请重新选择原页");
            var currentPage = documents.page(project, paperId, pageNo);
            if (!Objects.equals(page.get("revision"), currentPage.get("revision")))
                throw new IllegalStateException("识别期间页面处理结果已变化，请核对后重试");
            var region = new LinkedHashMap<String,Object>();
            region.put("id", operationId); region.put("bbox", bbox);
            region.put("rawText", recognition.rawText()); region.put("text", text);
            region.put("sourceSha256", sourceHash); region.put("sourcePage", pageNo);
            region.put("width", image.width()); region.put("height", image.height());
            region.put("createdAt", Instant.now().toString()); region.put("revision", 1);
            region.put("method", "DEEPSEEK_OCR_REGION"); region.put("coordinateCoverage", "REGION_ONLY");
            regions.add(region);
            page.put("ocrRegions", regions);
            var replayed = ResearchOcrPageReplay.replay(page);
            store.put(project, "page", page.get("id").toString(), replayed);
        }
        checkpoint(task, "更新结构与带出处索引", 60);
        var updated = documents.reparse(project, paperId, task);
        checkpoint(task, "核对新增参考文献", 95);
        var added = labels(updated);
        added.removeAll(originalLabels);
        var result = new LinkedHashMap<String,Object>();
        result.put("status", added.isEmpty() ? "PARTIAL" : "SUCCEEDED");
        result.put("paperId", paperId); result.put("page", pageNo); result.put("bbox", bbox);
        result.put("regionId", operationId); result.put("sourceSha256", sourceHash);
        result.put("addedReferenceLabels", new ArrayList<>(added));
        result.put("parseRevision", updated.get("parseRevision"));
        result.put("referenceCount", maps(updated.get("references")).size());
        result.put("message", added.isEmpty() ? "区域识别已保存，新增书目尚待原页核验" : "已从原页区域补入缺失书目，请核对出处");
        return store.put(project, "ocr_repair", operationId, result);
    }

    private Map<String,Object> find(String project, String kind, String id) {
        try { return store.get(project, kind, id); }
        catch (ResponseStatusException missing) {
            if (missing.getStatusCode().value() != 404) throw missing;
            return null;
        }
    }

    private static LinkedHashSet<String> labels(Map<String,Object> paper) {
        var result = new LinkedHashSet<String>();
        for (var reference : maps(paper.get("references"))) {
            String label = Objects.toString(reference.get("label"), "");
            if (!label.isBlank()) result.add(label);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> maps(Object value) {
        return value instanceof List<?> list ? new ArrayList<>((List<Map<String,Object>>) list) : new ArrayList<>();
    }

    private static void checkpoint(ResearchTasks.TaskContext task, String step, int progress) {
        if (Thread.currentThread().isInterrupted() || (task != null && task.cancelled())) throw new CancellationException();
        if (task != null) task.checkpoint(step, progress);
    }
}
