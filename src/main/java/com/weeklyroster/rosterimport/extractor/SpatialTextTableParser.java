package com.weeklyroster.rosterimport.extractor;

import com.weeklyroster.rosterimport.dto.ExtractedRawRow;
import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import com.weeklyroster.rosterimport.validation.ImportIssueCode;
import com.weeklyroster.rosterimport.validation.ImportIssueSeverity;
import com.weeklyroster.rosterimport.validation.ImportValidationIssue;
import java.util.*;

/**
 * Reconstructs tabular rows and aligned columns from positioned text fragments
 * extracted either from digital PDFs (PDFBox TextPosition) or local OCR TSV bounding boxes.
 */
public final class SpatialTextTableParser {

    private static final int MAX_PREVIEW_LINES = 80;
    private static final int MAX_PREVIEW_CHARS = 4000;
    private static final int MAX_ROWS_PER_PAGE = 1000;
    private static final int MAX_COLUMNS_PER_PAGE = 80;

    private SpatialTextTableParser() {
    }

    public record TextToken(
            String text,
            double x,
            double y,
            double width,
            double height,
            double confidence
    ) {
    }

    public record ParsedTableResult(
            List<ExtractedRawRow> rows,
            Map<Integer, Double> rowConfidences,
            double averageConfidence,
            ImportConfidenceLevel confidenceLevel,
            String rawTextPreview,
            List<ImportValidationIssue> warnings
    ) {
    }

    public static ParsedTableResult parseTokens(String sheetName, List<TextToken> rawTokens, double baselineConfidence) {
        if (rawTokens == null || rawTokens.isEmpty()) {
            return new ParsedTableResult(
                    List.of(), Map.of(), 0.0d, ImportConfidenceLevel.LOW, "", List.of());
        }

        List<TextToken> tokens = rawTokens.stream()
                .filter(t -> t.text() != null && !t.text().isBlank())
                .sorted(Comparator.comparingDouble(TextToken::y).thenComparingDouble(TextToken::x))
                .toList();
        if (tokens.isEmpty()) {
            return new ParsedTableResult(
                    List.of(), Map.of(), 0.0d, ImportConfidenceLevel.LOW, "", List.of());
        }

        double medianHeight = medianValue(tokens.stream().map(TextToken::height).filter(h -> h > 0).toList(), 12.0d);
        double yTolerance = Math.max(4.0d, medianHeight * 0.55d);

        // 1. Cluster tokens into horizontal visual lines by y coordinate
        List<List<TextToken>> visualLines = new ArrayList<>();
        List<TextToken> currentLine = new ArrayList<>();
        double anchorY = tokens.get(0).y();
        for (TextToken token : tokens) {
            if (Math.abs(token.y() - anchorY) <= yTolerance) {
                currentLine.add(token);
            } else {
                currentLine.sort(Comparator.comparingDouble(TextToken::x));
                visualLines.add(currentLine);
                currentLine = new ArrayList<>();
                currentLine.add(token);
                anchorY = token.y();
            }
        }
        if (!currentLine.isEmpty()) {
            currentLine.sort(Comparator.comparingDouble(TextToken::x));
            visualLines.add(currentLine);
        }

        // 2. Estimate character width to merge adjacent words inside one cell while keeping separated columns distinct
        double medianCharW = medianCharWidth(tokens, medianHeight);
        double mergeGapMax = Math.max(6.0d, medianCharW * 2.0d);

        List<List<MergedSegment>> segmentedLines = new ArrayList<>();
        StringBuilder rawPreview = new StringBuilder();
        int previewLines = 0;

        for (List<TextToken> line : visualLines) {
            if (segmentedLines.size() >= MAX_ROWS_PER_PAGE) {
                break;
            }
            List<MergedSegment> lineSegments = splitLineIntoSegments(line, mergeGapMax);
            if (lineSegments.isEmpty()) {
                continue;
            }
            segmentedLines.add(lineSegments);

            if (previewLines < MAX_PREVIEW_LINES && rawPreview.length() < MAX_PREVIEW_CHARS) {
                if (rawPreview.length() > 0) {
                    rawPreview.append('\n');
                }
                String joined = String.join(" | ", lineSegments.stream().map(MergedSegment::text).toList());
                if (rawPreview.length() + joined.length() > MAX_PREVIEW_CHARS) {
                    int remain = Math.max(0, MAX_PREVIEW_CHARS - rawPreview.length());
                    rawPreview.append(joined, 0, Math.min(joined.length(), remain));
                } else {
                    rawPreview.append(joined);
                }
                previewLines++;
            }
        }

        if (segmentedLines.isEmpty()) {
            return new ParsedTableResult(
                    List.of(), Map.of(), 0.0d, ImportConfidenceLevel.LOW, "", List.of());
        }

        // 3. Build global X-column anchors across multi-segment rows so sparse/blank cells align accurately
        List<Double> colAnchors = inferColumnAnchors(segmentedLines, Math.max(14.0d, medianCharW * 3.0d));
        int numCols = Math.min(MAX_COLUMNS_PER_PAGE, Math.max(1, colAnchors.size()));

        List<ExtractedRawRow> rawRows = new ArrayList<>();
        Map<Integer, Double> rowConfidences = new LinkedHashMap<>();
        List<ImportValidationIssue> warnings = new ArrayList<>();
        int maxObservedWidth = 0;
        double totalConf = 0.0d;
        int totalConfSegments = 0;

        for (int r = 0; r < segmentedLines.size(); r++) {
            int rowNumber = r + 1;
            List<MergedSegment> segs = segmentedLines.get(r);
            String[] rowArr = new String[numCols];
            Arrays.fill(rowArr, "");

            double rowConfSum = 0.0d;
            for (MergedSegment seg : segs) {
                totalConf += seg.confidence();
                totalConfSegments++;
                rowConfSum += seg.confidence();

                int targetCol = findNearestColumnIndex(colAnchors, seg.x(), seg.centerX(), numCols);
                if (targetCol >= MAX_COLUMNS_PER_PAGE) {
                    continue;
                }
                if (rowArr[targetCol].isEmpty()) {
                    rowArr[targetCol] = seg.text();
                } else {
                    // Collision inside same snapped bucket: keep multi-column rows cleanly expanding right if needed
                    int nextFree = targetCol + 1;
                    if (nextFree < numCols && rowArr[nextFree].isEmpty()) {
                        rowArr[nextFree] = seg.text();
                    } else {
                        rowArr[targetCol] = (rowArr[targetCol] + " " + seg.text()).trim();
                    }
                }
            }

            List<String> rowCells = new ArrayList<>(Arrays.asList(rowArr));
            // Trim trailing blanks only if preserving clean width; normalization handles trailing indices safely
            int lastNonBlank = rowCells.size() - 1;
            while (lastNonBlank >= 0 && rowCells.get(lastNonBlank).isBlank()) {
                lastNonBlank--;
            }
            if (lastNonBlank < 0) {
                continue;
            }
            List<String> compactRow = List.copyOf(rowCells.subList(0, lastNonBlank + 1));
            maxObservedWidth = Math.max(maxObservedWidth, compactRow.size());

            double avgRowConf = segs.isEmpty() ? baselineConfidence : (rowConfSum / segs.size());
            avgRowConf = Math.round(avgRowConf * 1000.0d) / 1000.0d;
            rowConfidences.put(rowNumber, avgRowConf);
            rawRows.add(new ExtractedRawRow(rowNumber, compactRow));
        }

        if (maxObservedWidth <= 1 && !rawRows.isEmpty()) {
            warnings.add(new ImportValidationIssue(
                    ImportIssueCode.INCONSISTENT_TABLE,
                    ImportIssueSeverity.WARNING,
                    sheetName,
                    rawRows.get(0).rowNumber(),
                    1,
                    null,
                    null,
                    "Extracted text from '" + sheetName + "' appears single-column; verify layout alignment in raw preview"
            ));
        }

        double avgConf = totalConfSegments == 0
                ? baselineConfidence
                : Math.round((totalConf / totalConfSegments) * 1000.0d) / 1000.0d;
        ImportConfidenceLevel confLevel = avgConf >= 0.85d
                ? ImportConfidenceLevel.HIGH
                : (avgConf >= 0.60d ? ImportConfidenceLevel.MEDIUM : ImportConfidenceLevel.LOW);

        return new ParsedTableResult(
                List.copyOf(rawRows),
                Map.copyOf(rowConfidences),
                avgConf,
                confLevel,
                rawPreview.toString(),
                List.copyOf(warnings)
        );
    }

    private static List<MergedSegment> splitLineIntoSegments(List<TextToken> line, double mergeGapMax) {
        List<MergedSegment> segments = new ArrayList<>();
        StringBuilder accText = new StringBuilder();
        double segStartX = 0.0d;
        double segEndX = 0.0d;
        double confSum = 0.0d;
        int count = 0;

        for (TextToken token : line) {
            String raw = token.text().trim();
            if (raw.isEmpty()) {
                continue;
            }
            // If token itself contains explicit pipe or tab or 3+ internal spaces, split sub-tokens proportionally
            String[] explicitParts = raw.split("\\s*\\|\\s*|\\t+|\\s{3,}");
            if (explicitParts.length > 1) {
                if (count > 0) {
                    segments.add(new MergedSegment(accText.toString().trim(), segStartX, (segStartX + segEndX) / 2.0d, confSum / count));
                    accText.setLength(0);
                    count = 0;
                }
                double stepW = Math.max(10.0d, token.width() / explicitParts.length);
                for (int i = 0; i < explicitParts.length; i++) {
                    String p = explicitParts[i].trim();
                    if (!p.isEmpty()) {
                        double px = token.x() + (i * stepW);
                        segments.add(new MergedSegment(p, px, px + (stepW * 0.5d), token.confidence()));
                    }
                }
                continue;
            }

            if (count == 0) {
                accText.append(raw);
                segStartX = token.x();
                segEndX = token.x() + Math.max(1.0d, token.width());
                confSum = token.confidence();
                count = 1;
            } else {
                double gap = token.x() - segEndX;
                if (gap <= mergeGapMax) {
                    accText.append(' ').append(raw);
                    segEndX = Math.max(segEndX, token.x() + Math.max(1.0d, token.width()));
                    confSum += token.confidence();
                    count++;
                } else {
                    segments.add(new MergedSegment(accText.toString().trim(), segStartX, (segStartX + segEndX) / 2.0d, confSum / count));
                    accText.setLength(0);
                    accText.append(raw);
                    segStartX = token.x();
                    segEndX = token.x() + Math.max(1.0d, token.width());
                    confSum = token.confidence();
                    count = 1;
                }
            }
        }
        if (count > 0) {
            segments.add(new MergedSegment(accText.toString().trim(), segStartX, (segStartX + segEndX) / 2.0d, confSum / count));
        }
        return segments;
    }

    private static List<Double> inferColumnAnchors(List<List<MergedSegment>> lines, double clusterTol) {
        // Collect all x-starts from lines having >= 2 segments (ignoring single-line document titles!)
        List<Double> candidateXs = new ArrayList<>();
        for (List<MergedSegment> line : lines) {
            if (line.size() >= 2) {
                for (MergedSegment seg : line) {
                    candidateXs.add(seg.x());
                }
            }
        }
        if (candidateXs.isEmpty()) {
            for (List<MergedSegment> line : lines) {
                for (MergedSegment seg : line) {
                    candidateXs.add(seg.x());
                }
            }
        }
        Collections.sort(candidateXs);
        List<Double> anchors = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        for (double x : candidateXs) {
            int matchedIdx = -1;
            for (int i = 0; i < anchors.size(); i++) {
                if (Math.abs(anchors.get(i) - x) <= clusterTol) {
                    matchedIdx = i;
                    break;
                }
            }
            if (matchedIdx < 0) {
                anchors.add(x);
                counts.add(1);
            } else {
                int prevCount = counts.get(matchedIdx);
                double nextMean = ((anchors.get(matchedIdx) * prevCount) + x) / (prevCount + 1);
                anchors.set(matchedIdx, nextMean);
                counts.set(matchedIdx, prevCount + 1);
            }
        }
        anchors.sort(Double::compareTo);
        return anchors;
    }

    private static int findNearestColumnIndex(List<Double> anchors, double segX, double centerX, int maxCols) {
        if (anchors.isEmpty()) {
            return 0;
        }
        int bestIdx = 0;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < Math.min(anchors.size(), maxCols); i++) {
            double dist = Math.abs(anchors.get(i) - segX);
            if (dist < bestDist) {
                bestDist = dist;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static double medianCharWidth(List<TextToken> tokens, double fallbackHeight) {
        List<Double> widths = new ArrayList<>();
        for (TextToken t : tokens) {
            if (t.width() > 0 && t.text().length() > 0) {
                widths.add(t.width() / t.text().length());
            }
        }
        return medianValue(widths, Math.max(4.0d, fallbackHeight * 0.5d));
    }

    private static double medianValue(List<Double> vals, double fallback) {
        if (vals == null || vals.isEmpty()) {
            return fallback;
        }
        List<Double> sorted = new ArrayList<>(vals);
        Collections.sort(sorted);
        return sorted.get(sorted.size() / 2);
    }

    private record MergedSegment(String text, double x, double centerX, double confidence) {
    }
}
