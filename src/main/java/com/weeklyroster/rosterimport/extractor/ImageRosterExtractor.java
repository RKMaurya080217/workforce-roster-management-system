package com.weeklyroster.rosterimport.extractor;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.DocumentExtractionMetadataDTO;
import com.weeklyroster.rosterimport.dto.ExtractedRawSheet;
import com.weeklyroster.rosterimport.dto.SourcePageSummaryDTO;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import com.weeklyroster.rosterimport.extractor.RosterExtractionOutcome.SheetConfidenceMeta;
import com.weeklyroster.rosterimport.extractor.SpatialTextTableParser.ParsedTableResult;
import com.weeklyroster.rosterimport.extractor.SpatialTextTableParser.TextToken;
import com.weeklyroster.rosterimport.ocr.ImageOrientationHelper;
import com.weeklyroster.rosterimport.ocr.OcrEngine;
import com.weeklyroster.rosterimport.ocr.OcrResult;
import com.weeklyroster.rosterimport.ocr.OcrTextLine;
import com.weeklyroster.rosterimport.ocr.OcrTextWord;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Extracts tabular roster data from JPG/JPEG/PNG screenshots via a configured local OcrEngine.
 * Never fabricates OCR output when the local OCR engine is unavailable.
 */
@Component
public class ImageRosterExtractor implements RosterFileExtractor {

    private static final String IMAGE_SHEET_NAME = "Image";

    private final OcrEngine ocrEngine;

    @Autowired
    public ImageRosterExtractor(OcrEngine ocrEngine) {
        this.ocrEngine = ocrEngine;
    }

    @Override
    public boolean supports(ImportSourceFormat format) {
        return format != null && format.isImage();
    }

    @Override
    public List<ExtractedRawSheet> extract(ValidatedRosterFile validatedFile) {
        return extractDetailed(validatedFile).sheets();
    }

    @Override
    public RosterExtractionOutcome extractDetailed(ValidatedRosterFile validatedFile) {
        if (validatedFile == null || validatedFile.content() == null || validatedFile.content().length == 0) {
            throw new BusinessException("Image payload is missing");
        }
        if (!ocrEngine.isAvailable()) {
            throw new BusinessException("Cannot extract roster from image '" + validatedFile.sanitizedFilename()
                    + "': local OCR engine (" + ocrEngine.getEngineName()
                    + ") is not installed or configured on this server. " + ocrEngine.getStatusMessage());
        }

        BufferedImage decoded;
        try {
            decoded = ImageIO.read(new ByteArrayInputStream(validatedFile.content()));
        } catch (IOException ex) {
            throw new BusinessException("Unable to decode image '" + validatedFile.sanitizedFilename() + "': " + ex.getMessage());
        }
        if (decoded == null) {
            throw new BusinessException("Unsupported or corrupted image '" + validatedFile.sanitizedFilename() + "'");
        }

        int exifOrientation = ImageOrientationHelper.readJpegExifOrientation(validatedFile.content());
        BufferedImage oriented = ImageOrientationHelper.applyExifOrientation(decoded, exifOrientation);

        OcrResult ocrResult = ocrEngine.recognizeImage(oriented, validatedFile.sanitizedFilename());
        if (!ocrResult.executed()) {
            throw new BusinessException("OCR extraction failed for '" + validatedFile.sanitizedFilename()
                    + "': " + ocrResult.warningMessage());
        }

        List<TextToken> tokens = new ArrayList<>();
        for (OcrTextLine line : ocrResult.lines()) {
            for (OcrTextWord w : line.words()) {
                tokens.add(new TextToken(w.text(), w.left(), w.top(), w.width(), w.height(), w.confidence()));
            }
        }

        ParsedTableResult table = SpatialTextTableParser.parseTokens(
                IMAGE_SHEET_NAME, tokens, ocrResult.averageConfidence());

        List<ImportValidationIssue> warnings = new ArrayList<>(table.warnings());
        if (ocrResult.confidenceLevel() == ImportConfidenceLevel.LOW) {
            warnings.add(new ImportValidationIssue(
                    ImportIssueCode.LOW_CONFIDENCE_EXTRACTION,
                    ImportIssueSeverity.WARNING,
                    IMAGE_SHEET_NAME,
                    1,
                    1,
                    null,
                    null,
                    "OCR confidence is LOW (" + Math.round(ocrResult.averageConfidence() * 100)
                            + "%); carefully verify employee names, dates, and shifts against the source screenshot"
            ));
        }
        if (table.rows().isEmpty()) {
            warnings.add(new ImportValidationIssue(
                    ImportIssueCode.UNREADABLE_CONTENT,
                    ImportIssueSeverity.WARNING,
                    IMAGE_SHEET_NAME,
                    1,
                    1,
                    null,
                    null,
                    "Screenshot OCR did not detect structured roster rows; review extracted text and correct or re-upload clearer image"
            ));
        }

        ExtractedRawSheet sheet = new ExtractedRawSheet(IMAGE_SHEET_NAME, table.rows(), List.copyOf(warnings));
        SheetConfidenceMeta sheetMeta = new SheetConfidenceMeta(
                1,
                ocrResult.confidenceLevel(),
                ocrResult.averageConfidence(),
                table.rowConfidences(),
                "OCR"
        );
        SourcePageSummaryDTO pageSummary = new SourcePageSummaryDTO(
                1,
                IMAGE_SHEET_NAME,
                "OCR",
                true,
                true,
                ocrResult.confidenceLevel(),
                ocrResult.averageConfidence(),
                table.rows().size(),
                ocrResult.warningMessage(),
                table.rawTextPreview()
        );
        DocumentExtractionMetadataDTO docMeta = new DocumentExtractionMetadataDTO(
                1,
                0,
                1,
                true,
                ocrEngine.getEngineName(),
                oriented.getWidth(),
                oriented.getHeight(),
                false,
                ocrResult.confidenceLevel(),
                ocrResult.averageConfidence()
        );

        return new RosterExtractionOutcome(
                List.of(sheet),
                ImportExtractionMethod.OCR,
                docMeta,
                List.of(pageSummary),
                Map.of(IMAGE_SHEET_NAME, sheetMeta),
                List.of()
        );
    }
}
