package com.weeklyroster.rosterimport.service;

import com.weeklyroster.exception.BusinessException;
import com.weeklyroster.rosterimport.dto.ValidatedRosterFile;
import com.weeklyroster.rosterimport.entity.ImportExtractionMethod;
import com.weeklyroster.rosterimport.entity.ImportSourceFormat;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Validates extension, filename, size, MIME type, binary signatures, and archive safety
 * before deterministic CSV or Excel extraction runs.
 */
@Service
public class RosterFileValidationService {

    public static final long DEFAULT_MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;
    private static final int MAX_ZIP_ENTRIES = 500;
    private static final long MAX_ZIP_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L;
    private static final long MAX_XML_ENTRY_INSPECT_BYTES = 2L * 1024L * 1024L;
    private static final int BUFFER_SIZE = 8192;

    private static final Set<String> FORBIDDEN_MIME_TYPES = Set.of(
            "application/x-msdownload",
            "application/x-dosexec",
            "application/x-executable",
            "application/x-sh",
            "text/html",
            "application/xhtml+xml",
            "image/svg+xml",
            "application/javascript",
            "text/javascript",
            "application/vnd.ms-excel.sheet.macroenabled.12",
            "application/vnd.ms-excel.template.macroenabled.12"
    );

    private final long maxFileSizeBytes;

    public RosterFileValidationService(
            @Value("${wrms.import.max-file-size-bytes:" + DEFAULT_MAX_FILE_SIZE_BYTES + "}") long maxFileSizeBytes) {
        this.maxFileSizeBytes = maxFileSizeBytes > 0 ? maxFileSizeBytes : DEFAULT_MAX_FILE_SIZE_BYTES;
    }

    public RosterFileValidationService() {
        this(DEFAULT_MAX_FILE_SIZE_BYTES);
    }

    public ValidatedRosterFile validate(InputStream inputStream, String originalFilename, String declaredContentType) {
        if (inputStream == null) {
            throw new BusinessException("Uploaded file stream is missing");
        }
        byte[] bounded = readBounded(inputStream);
        return validateBytes(bounded, originalFilename, declaredContentType);
    }

    public ValidatedRosterFile validateBytes(byte[] content, String originalFilename, String declaredContentType) {
        String sanitizedFilename = sanitizeFilename(originalFilename);
        if (content == null || content.length == 0) {
            throw new BusinessException("Uploaded file '" + sanitizedFilename + "' is empty");
        }
        if (content.length > maxFileSizeBytes) {
            throw new BusinessException("File '" + sanitizedFilename + "' exceeds maximum allowed size of "
                    + maxFileSizeBytes + " bytes");
        }

        String extension = extractLowerExtension(sanitizedFilename);
        ImportSourceFormat format = mapAllowedExtension(extension, sanitizedFilename);
        validateDeclaredContentType(declaredContentType, sanitizedFilename);
        rejectDangerousPayloadSignatures(content, sanitizedFilename);

        switch (format) {
            case CSV -> validateCsvSignature(content, sanitizedFilename);
            case XLS -> validateXlsSignature(content, sanitizedFilename);
            case XLSX -> validateXlsxSignature(content, sanitizedFilename);
        }

        String sha256 = computeSha256Hex(content);
        ImportExtractionMethod extractionMethod = (format == ImportSourceFormat.CSV)
                ? ImportExtractionMethod.CSV_PARSER
                : ImportExtractionMethod.APACHE_POI;

        return new ValidatedRosterFile(
                sanitizedFilename,
                format,
                extractionMethod,
                sha256,
                content.length,
                declaredContentType != null ? declaredContentType.trim() : "",
                content
        );
    }

    public String computeSha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    public String sanitizeFilename(String rawFilename) {
        if (rawFilename == null || rawFilename.isBlank()) {
            throw new BusinessException("Filename must not be blank");
        }
        String normalized = rawFilename.replace('\\', '/').trim();
        if (normalized.contains("..")) {
            // Strip directory components after explicit traversal detection
            String baseOnly = normalized.substring(normalized.lastIndexOf('/') + 1);
            if (baseOnly.isBlank() || baseOnly.contains("..")) {
                throw new BusinessException("Invalid filename containing path traversal sequence");
            }
            throw new BusinessException("Path traversal sequences are not permitted in filename");
        }
        int lastSlash = normalized.lastIndexOf('/');
        String baseName = lastSlash >= 0 ? normalized.substring(lastSlash + 1) : normalized;
        String cleaned = baseName.replaceAll("[\\x00-\\x1F\\x7F<>:\"|?*]", "_").trim();
        if (cleaned.isBlank() || cleaned.equals(".") || cleaned.equals("..")) {
            throw new BusinessException("Filename is invalid after sanitization");
        }
        return cleaned.length() > 200 ? cleaned.substring(0, 200) : cleaned;
    }

    public Path createScopedTempFile(String prefix, String suffix, byte[] content) throws IOException {
        Path tempFile = Files.createTempFile(prefix, suffix);
        Files.write(tempFile, content);
        return tempFile;
    }

    public void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    private byte[] readBounded(InputStream inputStream) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[BUFFER_SIZE];
            long total = 0;
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                total += read;
                if (total > maxFileSizeBytes) {
                    throw new BusinessException("Uploaded file exceeds maximum allowed size of "
                            + maxFileSizeBytes + " bytes");
                }
                baos.write(buffer, 0, read);
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new BusinessException("Failed to read uploaded file stream: " + e.getMessage());
        }
    }

    private String extractLowerExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            throw new BusinessException("Uploaded file '" + filename + "' is missing a supported extension (.csv, .xls, .xlsx)");
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private ImportSourceFormat mapAllowedExtension(String ext, String filename) {
        return switch (ext) {
            case "csv" -> ImportSourceFormat.CSV;
            case "xls" -> ImportSourceFormat.XLS;
            case "xlsx" -> ImportSourceFormat.XLSX;
            case "xlsm", "xlsb", "xltm" -> throw new BusinessException(
                    "Macro-enabled or binary Excel format '." + ext + "' is rejected for security (" + filename + ")");
            case "exe", "dll", "bat", "cmd", "sh", "ps1", "msi", "js", "vbs" -> throw new BusinessException(
                    "Executable or script file '." + ext + "' is rejected (" + filename + ")");
            case "html", "htm", "svg" -> throw new BusinessException(
                    "Web markup file '." + ext + "' is rejected (" + filename + ")");
            default -> throw new BusinessException(
                    "Unsupported file format '." + ext + "' for Phase 2 historical import (supported: csv, xls, xlsx)");
        };
    }

    private void validateDeclaredContentType(String contentType, String filename) {
        if (contentType == null || contentType.isBlank()) {
            return;
        }
        String normalized = contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
        if (FORBIDDEN_MIME_TYPES.contains(normalized) || normalized.contains("macroenabled")) {
            throw new BusinessException("Rejected declared content type '" + normalized + "' for file '" + filename + "'");
        }
    }

    private void rejectDangerousPayloadSignatures(byte[] content, String filename) {
        // PE executable (MZ), ELF binary, Mach-O, shebang scripts
        if (content.length >= 2 && content[0] == 'M' && content[1] == 'Z') {
            throw new BusinessException("Executable binary content detected in '" + filename + "'");
        }
        if (content.length >= 4 && content[0] == 0x7F && content[1] == 'E' && content[2] == 'L' && content[3] == 'F') {
            throw new BusinessException("ELF executable content detected in '" + filename + "'");
        }
        if (content.length >= 2 && content[0] == '#' && content[1] == '!') {
            throw new BusinessException("Shell script signature detected in '" + filename + "'");
        }

        String headLower = new String(content, 0, Math.min(content.length, 512), StandardCharsets.UTF_8)
                .replace("\uFEFF", "")
                .trim()
                .toLowerCase(Locale.ROOT);
        if (headLower.startsWith("<!doctype html") || headLower.startsWith("<html")
                || headLower.contains("<script") || headLower.startsWith("<svg")
                || headLower.contains("<!entity")) {
            throw new BusinessException("Unsafe HTML/SVG/XML entity content detected in '" + filename + "'");
        }
    }

    private void validateCsvSignature(byte[] content, String filename) {
        if (hasZipSignature(content) || hasOle2Signature(content)) {
            throw new BusinessException("File '" + filename + "' has binary archive signature despite .csv extension");
        }
        for (byte b : content) {
            if (b == 0) {
                throw new BusinessException("File '" + filename + "' contains binary NUL bytes and is not valid CSV text");
            }
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content));
        } catch (CharacterCodingException e) {
            throw new BusinessException("File '" + filename + "' is not valid UTF-8 CSV text");
        }
    }

    private void validateXlsSignature(byte[] content, String filename) {
        if (!hasOle2Signature(content)) {
            throw new BusinessException("File '" + filename + "' does not have a valid .xls (OLE2) file signature");
        }
        try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(content))) {
            DirectoryNode root = fs.getRoot();
            if (root.hasEntryCaseInsensitive("_VBA_PROJECT_CUR")
                    || root.hasEntryCaseInsensitive("Macros")
                    || root.hasEntryCaseInsensitive("VBA")) {
                throw new BusinessException("Macro-containing .xls workbook rejected for security: '" + filename + "'");
            }
            if (!root.hasEntryCaseInsensitive("Workbook") && !root.hasEntryCaseInsensitive("Book")) {
                throw new BusinessException("File '" + filename + "' is not a valid Excel .xls workbook");
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException("Malformed .xls workbook '" + filename + "': " + e.getMessage());
        }
    }

    private void validateXlsxSignature(byte[] content, String filename) {
        if (!hasZipSignature(content)) {
            throw new BusinessException("File '" + filename + "' does not have a valid .xlsx OOXML ZIP signature");
        }

        Set<String> entryNames = new HashSet<>();
        long totalUncompressed = 0L;
        int entryCount = 0;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            byte[] buf = new byte[BUFFER_SIZE];
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new BusinessException("Archive '" + filename + "' exceeds maximum ZIP entry limit (ZIP-bomb protection)");
                }
                String name = entry.getName() != null ? entry.getName().toLowerCase(Locale.ROOT) : "";
                if (name.contains("..")) {
                    throw new BusinessException("Archive '" + filename + "' contains unsafe ZIP path traversal entry");
                }
                if (name.contains("vbaproject.bin") || name.endsWith(".bin") && name.contains("vba")) {
                    throw new BusinessException("Macro-enabled VBA project detected inside '" + filename + "'");
                }
                if (name.startsWith("xl/externallinks/")) {
                    throw new BusinessException("Workbooks containing external link definitions are rejected: '" + filename + "'");
                }
                entryNames.add(name);

                ByteArrayOutputStream entryBytes = (name.endsWith(".xml") || name.endsWith(".rels"))
                        ? new ByteArrayOutputStream()
                        : null;
                int n;
                long entryBytesCount = 0;
                while ((n = zis.read(buf)) != -1) {
                    totalUncompressed += n;
                    entryBytesCount += n;
                    if (totalUncompressed > MAX_ZIP_UNCOMPRESSED_BYTES) {
                        throw new BusinessException("Archive '" + filename + "' exceeds safe decompressed size limit (ZIP-bomb protection)");
                    }
                    if (entryBytes != null && entryBytesCount <= MAX_XML_ENTRY_INSPECT_BYTES) {
                        entryBytes.write(buf, 0, n);
                    }
                }
                if (entryBytes != null) {
                    String xml = entryBytes.toString(StandardCharsets.UTF_8);
                    String lowerXml = xml.toLowerCase(Locale.ROOT);
                    if (lowerXml.contains("<!doctype") || lowerXml.contains("<!entity")) {
                        throw new BusinessException("Unsafe XML DOCTYPE/ENTITY declaration detected inside '" + filename + "'");
                    }
                    if ("[content_types].xml".equals(name) && lowerXml.contains("macroenabled")) {
                        throw new BusinessException("Macro-enabled OOXML workbook disguised as .xlsx rejected: '" + filename + "'");
                    }
                }
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException("Malformed .xlsx archive '" + filename + "': " + e.getMessage());
        }

        if (!entryNames.contains("[content_types].xml") || !entryNames.contains("xl/workbook.xml")) {
            throw new BusinessException("Archive '" + filename + "' is not a valid .xlsx workbook (missing OOXML structure)");
        }
    }

    private boolean hasZipSignature(byte[] b) {
        return b.length >= 4 && b[0] == 0x50 && b[1] == 0x4B && (b[2] == 0x03 || b[2] == 0x05) && (b[3] == 0x04 || b[3] == 0x06);
    }

    private boolean hasOle2Signature(byte[] b) {
        return b.length >= 8
                && (b[0] & 0xFF) == 0xD0
                && (b[1] & 0xFF) == 0xCF
                && (b[2] & 0xFF) == 0x11
                && (b[3] & 0xFF) == 0xE0
                && (b[4] & 0xFF) == 0xA1
                && (b[5] & 0xFF) == 0xB1
                && (b[6] & 0xFF) == 0x1A
                && (b[7] & 0xFF) == 0xE1;
    }

    public long getMaxFileSizeBytes() {
        return maxFileSizeBytes;
    }
}
