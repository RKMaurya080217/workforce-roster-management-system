package com.weeklyroster.rosterimport.extractor;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.DocumentExtractionMetadataDTO;
import com.weeklyroster.rosterimport.dto.ExtractedRawRow;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.SourcePageSummaryDTO;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.extractor.RosterExtractionOutcome.SheetConfidenceMeta;
import com.weeklyroster.rosterimport.extractor.SpatialTextTableParser.ParsedTableResult;
import com.weeklyroster.rosterimport.extractor.SpatialTextTableParser.TextToken;
import com.weeklyroster.rosterimport.ocr.OcrEngine;
import com.weeklyroster.rosterimport.ocr.OcrResult;
import com.weeklyroster.rosterimport.ocr.OcrTextLine;
import com.weeklyroster.rosterimport.ocr.OcrTextWord;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Multi-page PDF historical roster extractor supporting digital text pages (PDFBox),
 * scanned-page detection, mixed digital/scanned PDFs, and local OCR fallback when configured.
 */
@Component
public class PdfRosterExtractor implements RosterFileExtractor {

    private static final int DEFAULT_MIN_DIGITAL_CHARS = 24;
    private static final float DEFAULT_RENDER_DPI = 200.0f;
    private static final long DEFAULT_MAX_RENDER_PIXELS = 24_000_000L;

    private static final double MAX_PDF_PAGE_POINTS = 14_400.0d;
    private static final float MIN_SAFE_RENDER_DPI = 36.0f;

    private final OcrEngine ocrEngine;
    private final int maxPdfPages;
    private final int minDigitalCharsPerPage;
    private final float renderDpi;
    private final long maxRenderPixels;

    @Autowired
    public PdfRosterExtractor(
            OcrEngine ocrEngine,
            @Value("${wrms.import.pdf.max-pages:25}") int maxPdfPages,
            @Value("${wrms.import.pdf.min-digital-chars-per-page:" + DEFAULT_MIN_DIGITAL_CHARS + "}") int minDigitalCharsPerPage,
            @Value("${wrms.import.pdf.render-dpi:" + DEFAULT_RENDER_DPI + "}") float renderDpi,
            @Value("${wrms.import.image.max-pixels:" + DEFAULT_MAX_RENDER_PIXELS + "}") long maxRenderPixels) {
        this.ocrEngine = ocrEngine;
        this.maxPdfPages = maxPdfPages > 0 ? maxPdfPages : 25;
        this.minDigitalCharsPerPage = minDigitalCharsPerPage > 0 ? minDigitalCharsPerPage : DEFAULT_MIN_DIGITAL_CHARS;
        this.renderDpi = renderDpi > 72.0f ? Math.min(renderDpi, 300.0f) : DEFAULT_RENDER_DPI;
        this.maxRenderPixels = maxRenderPixels > 0 ? maxRenderPixels : DEFAULT_MAX_RENDER_PIXELS;
    }

    @Override
    public boolean supports(ImportSourceFormat format) {
        return format == ImportSourceFormat.PDF;
    }

    @Override
    public List<ExtractedRawSheet> extract(ValidatedRosterFile validatedFile) {
        return extractDetailed(validatedFile).sheets();
    }

    @Override
    public RosterExtractionOutcome extractDetailed(ValidatedRosterFile validatedFile) {
        if (validatedFile == null || validatedFile.content() == null || validatedFile.content().length == 0) {
            throw new BusinessException("PDF content is missing");
        }

        try (PDDocument document = Loader.loadPDF(validatedFile.content())) {
            if (document.isEncrypted() && !document.getCurrentAccessPermission().canExtractContent()) {
                throw new BusinessException("Encrypted or extraction-restricted PDF '"
                        + validatedFile.sanitizedFilename() + "' cannot be imported");
            }
            int totalPages = document.getNumberOfPages();
            if (totalPages <= 0) {
                throw new BusinessException("PDF '" + validatedFile.sanitizedFilename() + "' contains no pages");
            }
            if (totalPages > maxPdfPages) {
                throw new BusinessException("PDF '" + validatedFile.sanitizedFilename() + "' has " + totalPages
                        + " pages, exceeding limit of " + maxPdfPages + " pages");
            }

            List<ExtractedRawSheet> extractedSheets = new ArrayList<>();
            List<SourcePageSummaryDTO> sourcePages = new ArrayList<>();
            Map<String, SheetConfidenceMeta> sheetConfMap = new LinkedHashMap<>();
            List<ImportValidationIssue> documentIssues = new ArrayList<>();

            int digitalPages = 0;
            int scannedPages = 0;
            int ocrExecutedPages = 0;
            int ocrUnavailablePages = 0;
            double docConfSum = 0.0d;
            int docConfCount = 0;

            PDFRenderer renderer = new PDFRenderer(document);

            for (int pageIdx = 0; pageIdx < totalPages; pageIdx++) {
                int pageNum = pageIdx + 1;
                String sheetName = "Page " + pageNum;
                PDPage page = document.getPage(pageIdx);

                PositionCapturingStripper stripper = new PositionCapturingStripper();
                stripper.setStartPage(pageNum);
                stripper.setEndPage(pageNum);
                stripper.getText(document);

                List<TextToken> digitalTokens = stripper.getTokens();
                int digitalAlnumCount = countAlnumChars(digitalTokens);
                boolean hasImages = pageHasRasterImage(page);

                if (digitalAlnumCount >= minDigitalCharsPerPage && !digitalTokens.isEmpty()) {
                    digitalPages++;
                    ParsedTableResult table = SpatialTextTableParser.parseTokens(sheetName, digitalTokens, 1.0d);
                    List<ImportValidationIssue> sheetWarnings = new ArrayList<>(table.warnings());
                    if (hasImages) {
                        sheetWarnings.add(new ImportValidationIssue(
                                ImportIssueCode.LOW_CONFIDENCE_EXTRACTION,
                                ImportIssueSeverity.INFO,
                                sheetName,
                                1,
                                1,
                                null,
                                null,
                                sheetName + " contains embedded image objects alongside digital text; verify all visual data is captured"
                        ));
                    }
                    extractedSheets.add(new ExtractedRawSheet(sheetName, table.rows(), List.copyOf(sheetWarnings)));
                    sheetConfMap.put(sheetName, new SheetConfidenceMeta(
                            pageNum,
                            table.confidenceLevel(),
                            table.averageConfidence(),
                            table.rowConfidences(),
                            "PDF_TEXT"
                    ));
                    sourcePages.add(new SourcePageSummaryDTO(
                            pageNum,
                            sheetName,
                            "PDF_TEXT",
                            false,
                            false,
                            table.confidenceLevel(),
                            table.averageConfidence(),
                            table.rows().size(),
                            null,
                            table.rawTextPreview()
                    ));
                    docConfSum += table.averageConfidence();
                    docConfCount++;
                    continue;
                }

                // Scanned or image-only PDF page detected
                scannedPages++;
                if (!ocrEngine.isAvailable()) {
                    ocrUnavailablePages++;
                    String warn = sheetName + " appears scanned (" + digitalAlnumCount
                            + " digital text chars) and requires OCR, but local Tesseract OCR is not installed or configured.";
                    documentIssues.add(new ImportValidationIssue(
                            ImportIssueCode.OCR_UNAVAILABLE,
                            ImportIssueSeverity.ERROR,
                            sheetName,
                            1,
                            1,
                            null,
                            null,
                            warn
                    ));
                    sourcePages.add(new SourcePageSummaryDTO(
                            pageNum,
                            sheetName,
                            "OCR",
                            true,
                            false,
                            ImportConfidenceLevel.UNKNOWN,
                            null,
                            0,
                            warn,
                            ""
                    ));
                    continue;
                }

                if (isPageDimensionUnsafe(page, maxRenderPixels)) {
                    String warn = sheetName + " skipped OCR: PDF page dimensions exceed safe rendering limits ("
                            + formatPageDimensions(page) + ").";
                    documentIssues.add(new ImportValidationIssue(
                            ImportIssueCode.UNREADABLE_CONTENT,
                            ImportIssueSeverity.ERROR,
                            sheetName,
                            1,
                            1,
                            null,
                            null,
                            warn
                    ));
                    sourcePages.add(new SourcePageSummaryDTO(
                            pageNum,
                            sheetName,
                            "OCR",
                            true,
                            false,
                            ImportConfidenceLevel.UNKNOWN,
                            null,
                            0,
                            warn,
                            ""
                    ));
                    continue;
                }

                float safeDpi = computeSafeRenderDpi(page, renderDpi, maxRenderPixels);
                BufferedImage pageImage = renderer.renderImageWithDPI(pageIdx, safeDpi, ImageType.RGB);
                OcrResult ocrResult = ocrEngine.recognizeImage(pageImage, sheetName);

                if (!ocrResult.executed()) {
                    ocrUnavailablePages++;
                    String warn = sheetName + " OCR did not execute: " + ocrResult.warningMessage();
                    documentIssues.add(new ImportValidationIssue(
                            ImportIssueCode.OCR_UNAVAILABLE,
                            ImportIssueSeverity.ERROR,
                            sheetName,
                            1,
                            1,
                            null,
                            null,
                            warn
                    ));
                    sourcePages.add(new SourcePageSummaryDTO(
                            pageNum,
                            sheetName,
                            "OCR",
                            true,
                            false,
                            ImportConfidenceLevel.UNKNOWN,
                            null,
                            0,
                            warn,
                            ""
                    ));
                    continue;
                }

                ocrExecutedPages++;
                List<TextToken> ocrTokens = toTextTokens(ocrResult.lines());
                ParsedTableResult ocrTable = SpatialTextTableParser.parseTokens(
                        sheetName, ocrTokens, ocrResult.averageConfidence());

                List<ImportValidationIssue> pageWarnings = new ArrayList<>(ocrTable.warnings());
                if (ocrResult.confidenceLevel() == ImportConfidenceLevel.LOW) {
                    pageWarnings.add(new ImportValidationIssue(
                            ImportIssueCode.LOW_CONFIDENCE_EXTRACTION,
                            ImportIssueSeverity.WARNING,
                            sheetName,
                            1,
                            1,
                            null,
                            null,
                            sheetName + " OCR confidence is LOW (" + Math.round(ocrResult.averageConfidence() * 100)
                                    + "%); carefully review extracted values"
                    ));
                }
                if (ocrTable.rows().isEmpty()) {
                    pageWarnings.add(new ImportValidationIssue(
                            ImportIssueCode.UNREADABLE_CONTENT,
                            ImportIssueSeverity.ERROR,
                            sheetName,
                            1,
                            1,
                            null,
                            null,
                            sheetName + " scanned image OCR produced no structured roster rows"
                    ));
                }

                extractedSheets.add(new ExtractedRawSheet(sheetName, ocrTable.rows(), List.copyOf(pageWarnings)));
                sheetConfMap.put(sheetName, new SheetConfidenceMeta(
                        pageNum,
                        ocrResult.confidenceLevel(),
                        ocrResult.averageConfidence(),
                        ocrTable.rowConfidences(),
                        "OCR"
                ));
                sourcePages.add(new SourcePageSummaryDTO(
                        pageNum,
                        sheetName,
                        "OCR",
                        true,
                        true,
                        ocrResult.confidenceLevel(),
                        ocrResult.averageConfidence(),
                        ocrTable.rows().size(),
                        ocrResult.warningMessage(),
                        ocrTable.rawTextPreview()
                ));
                docConfSum += ocrResult.averageConfidence();
                docConfCount++;
            }

            if (extractedSheets.isEmpty()) {
                if (ocrUnavailablePages > 0) {
                    throw new BusinessException("PDF '" + validatedFile.sanitizedFilename()
                            + "' contains " + scannedPages + " scanned page(s) requiring OCR, and local OCR engine ("
                            + ocrEngine.getEngineName() + ") is unavailable. No fake or partial extraction was performed.");
                }
                throw new BusinessException("PDF '" + validatedFile.sanitizedFilename()
                        + "' contains no extractable roster text across its " + totalPages + " page(s)");
            }

            ImportExtractionMethod overallMethod;
            if (digitalPages > 0 && ocrExecutedPages > 0) {
                overallMethod = ImportExtractionMethod.HYBRID_PDF;
            } else if (ocrExecutedPages > 0 && digitalPages == 0) {
                overallMethod = ImportExtractionMethod.OCR;
            } else {
                overallMethod = ImportExtractionMethod.PDF_TEXT;
            }

            double avgScore = docConfCount == 0 ? 0.0d : Math.round((docConfSum / docConfCount) * 1000.0d) / 1000.0d;
            ImportConfidenceLevel overallConf = avgScore >= 0.85d
                    ? ImportConfidenceLevel.HIGH
                    : (avgScore >= 0.60d ? ImportConfidenceLevel.MEDIUM : ImportConfidenceLevel.LOW);
            if (ocrUnavailablePages > 0 && overallConf == ImportConfidenceLevel.HIGH) {
                overallConf = ImportConfidenceLevel.MEDIUM;
            }

            DocumentExtractionMetadataDTO meta = new DocumentExtractionMetadataDTO(
                    totalPages,
                    digitalPages,
                    scannedPages,
                    ocrEngine.isAvailable(),
                    ocrEngine.getEngineName(),
                    null,
                    null,
                    false,
                    overallConf,
                    avgScore
            );

            return new RosterExtractionOutcome(
                    List.copyOf(extractedSheets),
                    overallMethod,
                    meta,
                    List.copyOf(sourcePages),
                    Map.copyOf(sheetConfMap),
                    List.copyOf(documentIssues)
            );
        } catch (InvalidPasswordException ipe) {
            throw new BusinessException("Encrypted or password-protected PDF '"
                    + validatedFile.sanitizedFilename() + "' cannot be imported");
        } catch (BusinessException be) {
            throw be;
        } catch (IOException ioe) {
            throw new BusinessException("Corrupted or unreadable PDF '"
                    + validatedFile.sanitizedFilename() + "': " + ioe.getMessage());
        }
    }

    private boolean isPageDimensionUnsafe(PDPage page, long maxPixels) {
        PDRectangle box = page.getMediaBox();
        if (box == null) {
            return false;
        }
        double widthPt = box.getWidth();
        double heightPt = box.getHeight();
        if (!Double.isFinite(widthPt) || !Double.isFinite(heightPt) || widthPt <= 0 || heightPt <= 0) {
            return true;
        }
        if (widthPt > MAX_PDF_PAGE_POINTS || heightPt > MAX_PDF_PAGE_POINTS) {
            return true;
        }
        double minWidthPx = (widthPt / 72.0d) * MIN_SAFE_RENDER_DPI;
        double minHeightPx = (heightPt / 72.0d) * MIN_SAFE_RENDER_DPI;
        return (minWidthPx * minHeightPx) > maxPixels;
    }

    private String formatPageDimensions(PDPage page) {
        PDRectangle box = page.getMediaBox();
        if (box == null) {
            return "unknown";
        }
        return Math.round(box.getWidth()) + "x" + Math.round(box.getHeight()) + " pt";
    }

    private float computeSafeRenderDpi(PDPage page, float targetDpi, long maxPixels) {
        PDRectangle box = page.getMediaBox();
        if (box == null || box.getWidth() <= 0 || box.getHeight() <= 0) {
            return targetDpi;
        }
        double widthInches = box.getWidth() / 72.0d;
        double heightInches = box.getHeight() / 72.0d;
        double projectedPixels = (widthInches * targetDpi) * (heightInches * targetDpi);
        if (projectedPixels <= maxPixels) {
            return targetDpi;
        }
        double scale = Math.sqrt(maxPixels / Math.max(1.0d, projectedPixels));
        return Math.max(1.0f, (float) (targetDpi * scale));
    }

    private boolean pageHasRasterImage(PDPage page) {
        PDResources resources = page.getResources();
        if (resources == null) {
            return false;
        }
        for (COSName name : resources.getXObjectNames()) {
            try {
                PDXObject obj = resources.getXObject(name);
                if (obj instanceof PDImageXObject) {
                    return true;
                }
            } catch (IOException ignored) {
            }
        }
        return false;
    }

    private int countAlnumChars(List<TextToken> tokens) {
        int count = 0;
        for (TextToken token : tokens) {
            for (int i = 0; i < token.text().length(); i++) {
                if (Character.isLetterOrDigit(token.text().charAt(i))) {
                    count++;
                }
            }
        }
        return count;
    }

    private List<TextToken> toTextTokens(List<OcrTextLine> lines) {
        List<TextToken> tokens = new ArrayList<>();
        for (OcrTextLine line : lines) {
            for (OcrTextWord w : line.words()) {
                tokens.add(new TextToken(w.text(), w.left(), w.top(), w.width(), w.height(), w.confidence()));
            }
        }
        return tokens;
    }

    /**
     * Captures exact glyph coordinates from PDFBox and splits multi-column text runs cleanly
     * whenever horizontal spacing exceeds typical inter-word gaps.
     */
    private static final class PositionCapturingStripper extends PDFTextStripper {
        private final List<TextToken> tokens = new ArrayList<>();

        PositionCapturingStripper() throws IOException {
            setSortByPosition(true);
        }

        List<TextToken> getTokens() {
            return tokens;
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            if (textPositions == null || textPositions.isEmpty()) {
                return;
            }
            StringBuilder word = new StringBuilder();
            double startX = 0.0d;
            double endX = 0.0d;
            double baselineY = 0.0d;
            double maxHeight = 0.0d;
            double prevEndX = -1.0d;
            double splitGapThreshold = 0.0d;

            for (TextPosition tp : textPositions) {
                String ch = tp.getUnicode();
                if (ch == null || ch.isEmpty() || Character.isWhitespace(ch.charAt(0))) {
                    flushWord(word, startX, endX, baselineY, maxHeight);
                    prevEndX = -1.0d;
                    continue;
                }
                double glyphX = tp.getXDirAdj();
                double glyphW = Math.max(1.0d, tp.getWidthDirAdj());
                double spaceW = tp.getWidthOfSpace() > 0 ? tp.getWidthOfSpace() : glyphW;

                if (word.length() == 0) {
                    word.append(ch);
                    startX = glyphX;
                    endX = glyphX + glyphW;
                    baselineY = tp.getYDirAdj();
                    maxHeight = Math.max(8.0d, tp.getHeightDir());
                    prevEndX = endX;
                    splitGapThreshold = Math.max(2.5d, spaceW * 0.55d);
                } else {
                    double gap = glyphX - prevEndX;
                    if (gap > splitGapThreshold) {
                        flushWord(word, startX, endX, baselineY, maxHeight);
                        word.append(ch);
                        startX = glyphX;
                        endX = glyphX + glyphW;
                        baselineY = tp.getYDirAdj();
                        maxHeight = Math.max(8.0d, tp.getHeightDir());
                    } else {
                        word.append(ch);
                        endX = Math.max(endX, glyphX + glyphW);
                        maxHeight = Math.max(maxHeight, tp.getHeightDir());
                    }
                    prevEndX = glyphX + glyphW;
                }
            }
            flushWord(word, startX, endX, baselineY, maxHeight);
        }

        private void flushWord(StringBuilder word, double startX, double endX, double baselineY, double height) {
            if (word.length() > 0) {
                String s = word.toString().trim();
                if (!s.isEmpty()) {
                    tokens.add(new TextToken(s, startX, baselineY, Math.max(1.0d, endX - startX), height, 1.0d));
                }
                word.setLength(0);
            }
        }
    }
}
