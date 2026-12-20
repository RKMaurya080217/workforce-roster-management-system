package com.weeklyroster.rosterimport.dto;

import java.util.List;

/**
 * Runtime capabilities and resource limits advertised to the Admin Historical Import workspace.
 */
public record HistoricalImportCapabilitiesDTO(
        List<String> supportedExtensions,
        long maxFileSizeBytes,
        int maxPdfPages,
        int maxImageWidth,
        int maxImageHeight,
        long maxImagePixels,
        boolean ocrAvailable,
        String ocrEngineName,
        String ocrStatusMessage,
        List<String> ocrSetupInstructions,
        boolean aiVisionEnabled
) {
}
