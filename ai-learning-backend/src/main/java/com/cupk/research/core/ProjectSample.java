package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Two attributed excerpts, indexed locally, and a curated example. Never creates a run or verification. */
@Service
public class ProjectSample {
    private final ResearchStore store;
    private final ResearchDocuments documents;

    public ProjectSample(ResearchStore store, ResearchDocuments documents) {
        this.store = store;
        this.documents = documents;
    }

    private record Excerpt(String title, String sourceUrl, int originalPage, String text, String anchor) {}
    private static final List<Excerpt> MATERIALS = List.of(
            new Excerpt("Attention Is All You Need · 研究设想摘录",
                    "https://arxiv.org/pdf/1706.03762v1",10,
                    """
                    Vaswani 等，2017 年，arXiv 第 1 版，原文第 10 页，结论节。

                    原文节选（合并换行和连字）
                    to investigate local, restricted attention mechanisms to efficiently handle large inputs and outputs such as images, audio and video.

                    阅读问题：这些方向中，哪些已有后续图像建模实验？""", "images, audio and video"),
            new Excerpt("Image Transformer · 表 4 数据摘录",
                    "https://proceedings.mlr.press/v80/parmar18a/parmar18a.pdf",6,
                    """
                    Parmar 等，2018 年，ICML，原文第 6 页表 4。

                    Table 4. Bits/dim on CIFAR-10 test and ImageNet validation sets.

                    数据摘录：仅取 CIFAR-10 测试集，8 层，一维局部注意力，分类分布。
                    记忆块大小为 8、16、64、256 时，NLL 依次为 4.06、3.47、3.13、2.99 bits/dim。

                    以上为表格转录，未重新训练。该表没有提供运行开销对照。""", "4.06"));

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> open(int owner) {
        // A title is not an identity. Two tabs must not adopt a personal project with the same name.
        store.lockOwner(owner);
        String project = store.sampleProject(owner).orElseGet(() -> seed(owner));
        return store.visitProject(project,owner);
    }

    private String seed(int owner) {
        String project = store.createProject(owner,"Transformer 评审样例").get("id").toString();
        var sources = MATERIALS.stream().map(excerpt -> index(project,excerpt)).toList();
        var ids = sources.stream().map(e -> e.get("paperId").toString()).toList();
        String text = """
                **预置历史简报 · 人工整理，待核对原文**

                Vaswani 等在 2017 年论文第 1 版第 10 页提出探索图像、音频和视频等方向。
                Parmar 等在 2018 年的 Image Transformer 第 6 页表 4 报告了图像建模实验。
                在八层、一维局部注意力和分类分布条件下，记忆块从 8 增至 256 时，
                CIFAR-10 测试集的 NLL 从 4.06 降至 2.99 bits/dim。

                这些数值只描述上述图像实验。音频、视频和运行开销需要另外查证。

                下方出处定位到两份样例摘录的第 1 页。摘录中列有原始论文链接和页码。
                """;
        var result = store.put(project,"artifact",null,Map.of(
                "title","Transformer 样例 · 研究设想与后续实验","type","REVIEW",
                "content",text,"evidence",sources,"readOnly",true,"sample",true,
                "sourceStatus","REQUIRES_HUMAN_FACT_REVIEW",
                "data",Map.of("paperIds",ids,"sample",true)));
        store.registerSample(project,ids,result.get("id").toString());
        return project;
    }

    private Map<String,Object> index(String project, Excerpt excerpt) {
        String body = excerpt.title() + "\n\n" + excerpt.text() + "\n\n原件链接：" + excerpt.sourceUrl() + "\n";
        var upload = documents.upload(project,excerpt.title()+".txt",
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        var file = store.file(project,upload.get("fileRef").toString());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        try { Files.deleteIfExists(file); } catch (IOException ignored) { }
                    }
                }
            });
        }
        String id = upload.get("id").toString();
        var paper = documents.parseLocal(project,id);
        var block = VerificationProblem.rows(paper,"blocks").stream()
                .filter(b -> b.get("text").toString().contains(excerpt.anchor())).findFirst()
                .orElseThrow(() -> new IllegalStateException("样例摘录定位失败"));
        var source = new LinkedHashMap<String,Object>();
        source.put("paperId",id);
        source.put("versionId",id);
        source.put("title",excerpt.title());
        source.put("blockId",block.get("id"));
        source.put("page",block.get("page"));
        source.put("quote",block.get("text"));
        source.put("originalPage",excerpt.originalPage());
        source.put("sourceUrl",excerpt.sourceUrl());
        for (String key : List.of("documentVersion","parseRevision","indexVersion"))
            if (paper.containsKey(key)) source.put(key,paper.get(key));
        return source;
    }
}
