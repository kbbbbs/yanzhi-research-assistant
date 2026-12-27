package com.cupk.research.documents;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class ResearchPageRenderConfigTest {
    @TempDir Path temp;

    private void checkSize(Map<String,Object> settings,int expectedWidth) throws Exception {
        Path file=temp.resolve("one.pdf");
        try (var doc=new PDDocument()) {
            doc.addPage(new PDPage(new PDRectangle(72,144)));
            doc.save(file.toFile());
        }
        var store=mock(ResearchStore.class);
        when(store.get("p","paper","doc")).thenReturn(Map.of("pageCount",1,"fileRef","file"));
        when(store.file("p","file")).thenReturn(file);
        try(var context=new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",settings));
            context.registerBean(ResearchStore.class,()->store);
            context.registerBean(ResearchModel.class,()->mock(ResearchModel.class));
            context.registerBean(RuntimeModelProperties.class,()->new RuntimeModelProperties());
            context.registerBean(ObjectMapper.class,()->new ObjectMapper());
            context.registerBean(GrobidAdapter.class,()->new GrobidAdapter(""));
            context.registerBean(PdfTableExtractor.class,()->mock(PdfTableExtractor.class));
            context.register(ResearchDocuments.class);
            context.refresh();
            byte[] data=context.getBean(ResearchDocuments.class).pageImage("p","doc",1);
            var page=ImageIO.read(new ByteArrayInputStream(data));
            assertEquals(expectedWidth,page.getWidth());
            assertEquals(2*expectedWidth,page.getHeight());
        }
    }

    @Test void preservesDefault144Dpi() throws Exception {
        checkSize(Map.of(),144);
    }

    @Test void reviewPixelsHonorConfiguredDpi() throws Exception {
        checkSize(Map.of("rag.ocr.render-dpi",216),216);
    }

    @Test void configuredPageStillRespectsDimensionLimit() throws Exception {
        checkSize(Map.of("rag.ocr.render-dpi",300,"rag.ocr.max-render-dimension",360),180);
    }
}
