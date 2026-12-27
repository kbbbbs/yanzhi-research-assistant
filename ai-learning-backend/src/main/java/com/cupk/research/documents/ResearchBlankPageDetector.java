package com.cupk.research.documents;

import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;

import javax.imageio.ImageIO;
import java.awt.geom.Point2D;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Conservative recognition of otherwise blank pages containing only print crop marks. */
public final class ResearchBlankPageDetector {
    private ResearchBlankPageDetector() { }

    public static boolean isCropMarkOnlyBlank(PDPage page, byte[] renderedPng) throws IOException {
        try {
            if (page.getRotation() % 360 != 0 || !page.getAnnotations().isEmpty()) return false;
            var marks = new CropMarks(page);
            marks.processPage(page);
            return marks.matches() && whiteCenter(renderedPng);
        } catch (IOException | RuntimeException unsupported) {
            // An uncertain page continues through normal OCR handling.
            return false;
        }
    }

    private static boolean whiteCenter(byte[] renderedPng) throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(renderedPng));
        if (image == null) return false;
        for (int y = image.getHeight() / 10; y < image.getHeight() * 9 / 10; y++) {
            for (int x = image.getWidth() / 10; x < image.getWidth() * 9 / 10; x++) {
                int rgb = image.getRGB(x, y);
                if (((rgb >> 16) & 255) < 250 || ((rgb >> 8) & 255) < 250 || (rgb & 255) < 250) return false;
            }
        }
        return true;
    }

    private record Segment(double x1, double y1, double x2, double y2, double width, int color) {
        boolean horizontal() { return Math.abs(y2 - y1) < 0.05 && x2 - x1 >= 5; }
        boolean vertical() { return Math.abs(x2 - x1) < 0.05 && y2 - y1 >= 5; }
        Segment reflected(double pageWidth, double pageHeight, boolean right, boolean top) {
            return new Segment(right ? pageWidth - x2 : x1, top ? pageHeight - y2 : y1,
                    right ? pageWidth - x1 : x2, top ? pageHeight - y1 : y2, width, color);
        }
        boolean same(Segment other) {
            return Math.abs(x1 - other.x1) < 0.1 && Math.abs(y1 - other.y1) < 0.1
                    && Math.abs(x2 - other.x2) < 0.1 && Math.abs(y2 - other.y2) < 0.1
                    && Math.abs(width - other.width) < 0.05 && color == other.color;
        }
    }

    private static final class CropMarks extends PDFGraphicsStreamEngine {
        private static final Set<String> OPERATORS = Set.of("q", "Q", "cm", "w", "G", "RG", "K", "J", "j", "M", "d", "m", "l", "S");
        private final List<Segment> lines = new ArrayList<>();
        private final double width, height, left, bottom;
        private boolean valid = true;
        private int operations;
        private Point2D current;
        private Segment path;

        CropMarks(PDPage page) {
            super(page);
            var box = page.getCropBox();
            width = box.getWidth(); height = box.getHeight();
            left = box.getLowerLeftX(); bottom = box.getLowerLeftY();
        }

        @Override protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            if (++operations > 512 || !OPERATORS.contains(operator.getName())) { valid = false; return; }
            super.processOperator(operator, operands);
        }

        boolean matches() {
            if (!valid || current != null || lines.size() != 8 || width < 100 || height < 100) return false;
            var horizontal = lines.stream().filter(s -> s.horizontal() && s.y1 > 0 && s.y1 < height * 0.12
                    && s.x1 >= -width * 0.12 && s.x2 > 0 && s.x2 < width * 0.08).findFirst();
            var vertical = lines.stream().filter(s -> s.vertical() && s.x1 > 0 && s.x1 < width * 0.08
                    && s.y1 >= -height * 0.12 && s.y2 > 0 && s.y2 < height * 0.12).findFirst();
            if (horizontal.isEmpty() || vertical.isEmpty()) return false;
            Segment h = horizontal.get(), v = vertical.get();
            double gapX = v.x1 - h.x2, gapY = h.y1 - v.y2;
            if (gapX < 2 || gapX > 12 || Math.abs(gapX - gapY) > 0.5
                    || h.x2 - h.x1 > 72 || v.y2 - v.y1 > 72) return false;
            for (Segment arm : List.of(h, v)) {
                for (boolean right : new boolean[]{false, true}) {
                    for (boolean top : new boolean[]{false, true}) {
                        Segment expected = arm.reflected(width, height, right, top);
                        if (lines.stream().filter(s -> s.same(expected)).count() != 1) return false;
                    }
                }
            }
            return Math.abs(h.width - v.width) < 0.05 && h.color == v.color;
        }

        @Override public void moveTo(float x, float y) {
            if (current != null) valid = false;
            current = new Point2D.Float(x, y);
        }
        @Override public void lineTo(float x, float y) {
            if (current == null || path != null) { valid = false; return; }
            path = new Segment(Math.min(current.getX(), x) - left, Math.min(current.getY(), y) - bottom,
                    Math.max(current.getX(), x) - left, Math.max(current.getY(), y) - bottom, 0, 0);
            current = new Point2D.Float(x, y);
        }
        @Override public Point2D getCurrentPoint() { return current; }
        @Override public void strokePath() throws IOException {
            var state = getGraphicsState();
            var matrix = state.getCurrentTransformationMatrix();
            double strokeWidth = state.getLineWidth() * Math.max(matrix.getScalingFactorX(), matrix.getScalingFactorY());
            int color = state.getStrokingColor().toRGB();
            if (path == null || (!path.horizontal() && !path.vertical()) || strokeWidth < 0.1 || strokeWidth > 1
                    || state.getLineDashPattern().getDashArray().length != 0
                    || ((color >> 16) & 255) > 128 || ((color >> 8) & 255) > 128 || (color & 255) > 128) valid = false;
            else lines.add(new Segment(path.x1, path.y1, path.x2, path.y2, strokeWidth, color));
            path = null; current = null;
        }
        @Override public void drawImage(PDImage image) { valid = false; }
        @Override public void appendRectangle(Point2D a, Point2D b, Point2D c, Point2D d) { valid = false; }
        @Override public void curveTo(float a, float b, float c, float d, float e, float f) { valid = false; }
        @Override public void closePath() { valid = false; }
        @Override public void endPath() { valid = false; }
        @Override public void clip(int rule) { valid = false; }
        @Override public void fillPath(int rule) { valid = false; }
        @Override public void fillAndStrokePath(int rule) { valid = false; }
        @Override public void shadingFill(COSName name) { valid = false; }
    }
}
