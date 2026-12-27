package com.cupk.research.documents;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.cupk.aiacademy.rag.ocr.PdfPageRenderer;
import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ResearchBlankPageDetectorTest {
    @TempDir Path temp;

    @Test void acceptsOnlySymmetricEightCropMarks() throws Exception {
        try (var pdf = marks()) { assertTrue(detect(pdf)); }
    }

    @Test void rejectsEvenOneSmallRealGlyph() throws Exception {
        try (var pdf = marks(); var stream = append(pdf)) {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 3);
            stream.newLineAtOffset(22, 20);
            stream.showText("x");
            stream.endText();
            stream.close();
            assertFalse(detect(pdf));
        }
    }

    @Test void rejectsSmallCornerImage() throws Exception {
        try (var pdf = marks(); var stream = append(pdf)) {
            var image = LosslessFactory.createFromImage(pdf, new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB));
            stream.drawImage(image, 23, 25, 1, 1);
            stream.close();
            assertFalse(detect(pdf));
        }
    }

    @Test void rejectsMiddleLineAndAdditionalCornerLine() throws Exception {
        for (float x : new float[]{250, 25}) {
            try (var pdf = marks(); var stream = append(pdf)) {
                stream.moveTo(x, 30); stream.lineTo(x + 2, 30); stream.stroke();
                stream.close();
                assertFalse(detect(pdf));
            }
        }
    }

    @Test void rejectsFilledOrCurvedContent() throws Exception {
        for (boolean fill : new boolean[]{true, false}) {
            try (var pdf = marks(); var stream = append(pdf)) {
                if (fill) { stream.addRect(22, 22, 1, 1); stream.fill(); }
                else { stream.moveTo(22, 22); stream.curveTo(23, 22, 23, 23, 24, 23); stream.stroke(); }
                stream.close();
                assertFalse(detect(pdf));
            }
        }
    }

    @Test void rejectsAnnotationsAndAsymmetricMarks() throws Exception {
        try (var pdf = marks()) {
            var annotation = new PDAnnotationText();
            annotation.setRectangle(new org.apache.pdfbox.pdmodel.common.PDRectangle(20, 20, 10, 10));
            annotation.setContents("Visible note");
            pdf.getPage(0).getAnnotations().add(annotation);
            assertFalse(detect(pdf));
        }
        try (var pdf = new PDDocument()) {
            var page = new PDPage(); pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) { drawMarks(stream, 1); }
            assertFalse(detect(pdf));
        }
    }

    @Test void rejectsThickOrDashedStrokes() throws Exception {
        for (boolean thick : new boolean[]{true, false}) {
            try (var pdf = new PDDocument()) {
                var page = new PDPage(); pdf.addPage(page);
                try (var stream = new PDPageContentStream(pdf, page)) {
                    stream.setLineWidth(thick ? 3 : 0.797f);
                    if (!thick) stream.setLineDashPattern(new float[]{1, 1}, 0);
                    drawMarks(stream, 0);
                }
                assertFalse(detect(pdf));
            }
        }
    }

    @Test void rejectsPlainBlankAndEightArbitraryBorderStrokes() throws Exception {
        try (var pdf = new PDDocument()) {
            var page = new PDPage(); pdf.addPage(page);
            assertFalse(detect(pdf));
            try (var stream = new PDPageContentStream(pdf, page)) {
                for (int i = 0; i < 8; i++) {
                    stream.moveTo(1, 100 + 70 * i); stream.lineTo(20, 100 + 70 * i); stream.stroke();
                }
            }
            assertFalse(detect(pdf));
        }
    }

    @Test void rejectsRasterCenterInkEvenWithValidVectorMarks() throws Exception {
        try (var pdf = marks()) {
            var raster = ImageIO.read(new ByteArrayInputStream(new PdfPageRenderer().render(pdf, 1)));
            raster.setRGB(raster.getWidth() / 2, raster.getHeight() / 2, 0);
            var out = new ByteArrayOutputStream(); ImageIO.write(raster, "png", out);
            assertFalse(ResearchBlankPageDetector.isCropMarkOnlyBlank(pdf.getPage(0), out.toByteArray()));
        }
    }

    @Test void normalParseKeepsCropMarkPageBlankAndAdjacentText() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var store = new ResearchStore(new JdbcTemplate(ds), new ObjectMapper(), temp.toString());
        store.initialize();
        String project = store.createProject(1, "blank-page-regression").get("id").toString();
        var documents = new ResearchDocuments(store, mock(ResearchModel.class), new RuntimeModelProperties(), new ObjectMapper(), new GrobidAdapter(""));
        try (var pdf = marks(); var bytes = new ByteArrayOutputStream()) {
            var page = new PDPage(); pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) {
                stream.beginText(); stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                stream.newLineAtOffset(50, 700);
                stream.showText("A real neighboring page describes seismic inversion and attention with sufficient native text for extraction.");
                stream.endText();
            }
            pdf.save(bytes);
            var paper = documents.upload(project, "crop-marks.pdf", new ByteArrayInputStream(bytes.toByteArray()));
            var parsed = documents.parse(project, paper.get("id").toString());
            assertEquals("READY", parsed.get("status"));
            var pages = store.list(project, "page");
            Map<String,Object> blank = pages.stream().filter(p -> ((Number)p.get("page")).intValue() == 1).findFirst().orElseThrow();
            assertEquals("BLANK", blank.get("status"));
            assertEquals("", blank.get("text"));
            assertTrue(pages.stream().anyMatch(p -> p.get("text").toString().contains("real neighboring page")));
        }
    }

    private boolean detect(PDDocument pdf) throws Exception {
        return ResearchBlankPageDetector.isCropMarkOnlyBlank(pdf.getPage(0), new PdfPageRenderer().render(pdf, 1));
    }

    private PDDocument marks() throws Exception {
        var pdf = new PDDocument(); var page = new PDPage(); pdf.addPage(page);
        try (var stream = new PDPageContentStream(pdf, page)) {
            stream.setLineWidth(0.797f); drawMarks(stream, 0);
        }
        return pdf;
    }

    private PDPageContentStream append(PDDocument pdf) throws Exception {
        return new PDPageContentStream(pdf, pdf.getPage(0), PDPageContentStream.AppendMode.APPEND, true, true);
    }

    private void drawMarks(PDPageContentStream stream, float asymmetry) throws Exception {
        for (float y : new float[]{72, 720}) {
            stream.moveTo(-38.693f, y); stream.lineTo(10.913f, y); stream.stroke();
            stream.moveTo(601.087f + (y == 72 ? asymmetry : 0), y); stream.lineTo(650.693f, y); stream.stroke();
        }
        for (float x : new float[]{18, 594}) {
            stream.moveTo(x, 15.307f); stream.lineTo(x, 64.913f); stream.stroke();
            stream.moveTo(x, 727.087f); stream.lineTo(x, 776.693f); stream.stroke();
        }
    }
}
