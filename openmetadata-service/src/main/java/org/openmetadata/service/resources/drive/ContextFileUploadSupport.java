package org.openmetadata.service.resources.drive;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.attachments.AssetType;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileContent;
import org.openmetadata.schema.entity.data.ContextFileType;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.service.resources.feeds.MessageParser;

/**
 * Shared helpers for attachment/asset upload flows. Promoted to {@code public} so the
 * attachments resource (a different package) can reuse the streaming upload buffer and
 * the Content-Disposition sanitization without duplicating them.
 */
public final class ContextFileUploadSupport {
  private static final String CONTEXT_FILE_ENTITY = "contextFile";
  private static final String OCTET_STREAM = "application/octet-stream";

  private static final Map<String, String> EXTENSION_CONTENT_TYPES =
      Map.ofEntries(
          Map.entry("pdf", "application/pdf"),
          Map.entry("md", "text/markdown"),
          Map.entry("markdown", "text/markdown"),
          Map.entry("csv", "text/csv"),
          Map.entry("tsv", "text/tab-separated-values"),
          Map.entry("txt", "text/plain"),
          Map.entry("log", "text/plain"),
          Map.entry("json", "application/json"),
          Map.entry("jsonl", "application/x-ndjson"),
          Map.entry("ndjson", "application/x-ndjson"),
          Map.entry("yaml", "application/yaml"),
          Map.entry("yml", "application/yaml"),
          Map.entry("xml", "application/xml"),
          Map.entry("html", "text/html"),
          Map.entry("htm", "text/html"),
          Map.entry("sql", "text/plain"),
          Map.entry(
              "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
          Map.entry("doc", "application/msword"),
          Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
          Map.entry("xls", "application/vnd.ms-excel"),
          Map.entry(
              "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
          Map.entry("ppt", "application/vnd.ms-powerpoint"),
          Map.entry("png", "image/png"),
          Map.entry("jpg", "image/jpeg"),
          Map.entry("jpeg", "image/jpeg"),
          Map.entry("gif", "image/gif"),
          Map.entry("webp", "image/webp"),
          Map.entry("svg", "image/svg+xml"),
          Map.entry("bmp", "image/bmp"),
          Map.entry("ico", "image/x-icon"),
          Map.entry("avif", "image/avif"));

  private static final Set<String> IMAGE_EXTENSIONS =
      Set.of("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "ico", "avif");
  private static final Set<String> SPREADSHEET_EXTENSIONS = Set.of("xlsx", "xls", "ods");
  private static final Set<String> PRESENTATION_EXTENSIONS = Set.of("pptx", "ppt", "odp");
  private static final Set<String> DOCUMENT_EXTENSIONS = Set.of("docx", "doc", "odt", "rtf");
  private static final Set<String> TEXT_EXTENSIONS =
      Set.of(
          "md",
          "markdown",
          "txt",
          "tsv",
          "log",
          "json",
          "jsonl",
          "ndjson",
          "yaml",
          "yml",
          "xml",
          "html",
          "htm",
          "sql",
          "py",
          "js",
          "ts",
          "java",
          "scala",
          "sh",
          "r",
          "css",
          "ini",
          "cfg",
          "conf",
          "toml",
          "proto",
          "avsc");

  public static final class MaxFileSizeExceededException extends IOException {
    private final long actualSize;
    private final long maxFileSize;

    MaxFileSizeExceededException(long actualSize, long maxFileSize) {
      super(
          String.format("File size %d exceeds configured limit %d bytes", actualSize, maxFileSize));
      this.actualSize = actualSize;
      this.maxFileSize = maxFileSize;
    }

    public long getActualSize() {
      return actualSize;
    }

    public long getMaxFileSize() {
      return maxFileSize;
    }
  }

  public static final class BufferedUpload implements AutoCloseable {
    private final Path path;
    private final long size;
    private final String checksum;

    BufferedUpload(Path path, long size, String checksum) {
      this.path = path;
      this.size = size;
      this.checksum = checksum;
    }

    public long getSize() {
      return size;
    }

    public String getChecksum() {
      return checksum;
    }

    public InputStream newInputStream() throws IOException {
      return Files.newInputStream(path);
    }

    @Override
    public void close() throws IOException {
      Files.deleteIfExists(path);
    }
  }

  private ContextFileUploadSupport() {}

  static boolean exceedsMaxFileSize(long fileSize, long maxFileSize) {
    return maxFileSize > 0 && fileSize > maxFileSize;
  }

  static String sanitizeEntityName(String originalFileName) {
    // Multipart uploads can arrive with missing or blank filename metadata. Fall back
    // to a stable base so the upload does not fail with NullPointerException.
    String source =
        (originalFileName == null || originalFileName.isBlank()) ? "file" : originalFileName;
    String sanitized =
        source.replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("_+", "_").toLowerCase();
    if (sanitized.isEmpty()) {
      sanitized = "file";
    }
    if (sanitized.length() > 180) {
      sanitized = sanitized.substring(0, 180);
    }
    return sanitized;
  }

  static String detectContentType(final String originalFileName, final String fileExtension) {
    final String normalizedExt = normalizeExtension(fileExtension);
    String contentType = EXTENSION_CONTENT_TYPES.get(normalizedExt);
    if (contentType == null && originalFileName != null) {
      contentType = URLConnection.guessContentTypeFromName(originalFileName);
    }
    return contentType == null ? OCTET_STREAM : contentType;
  }

  static ContextFileType detectFileType(final String contentType) {
    return detectFileType(contentType, null);
  }

  static ContextFileType detectFileType(final String contentType, final String fileExtension) {
    final ContextFileType fromMime = detectFileTypeFromMime(contentType);
    return fromMime != ContextFileType.Other
        ? fromMime
        : detectFileTypeFromExtension(fileExtension);
  }

  private static ContextFileType detectFileTypeFromMime(final String contentType) {
    final ContextFileType result;
    if (contentType == null) {
      result = ContextFileType.Other;
    } else {
      final String ct = contentType.toLowerCase(Locale.ROOT);
      if (ct.equals("application/pdf")) {
        result = ContextFileType.PDF;
      } else if (ct.contains("spreadsheet") || ct.contains("excel")) {
        result = ContextFileType.Spreadsheet;
      } else if (ct.contains("presentation") || ct.contains("powerpoint")) {
        result = ContextFileType.Presentation;
      } else if (ct.startsWith("image/")) {
        result = ContextFileType.Image;
      } else if (ct.equals("text/csv") || ct.equals("application/csv")) {
        result = ContextFileType.CSV;
      } else if (ct.contains("document") || ct.contains("word")) {
        result = ContextFileType.Document;
      } else if (ct.startsWith("text/")) {
        result = ContextFileType.Text;
      } else {
        result = ContextFileType.Other;
      }
    }
    return result;
  }

  private static ContextFileType detectFileTypeFromExtension(final String fileExtension) {
    final String ext = normalizeExtension(fileExtension);
    final ContextFileType result;
    if ("pdf".equals(ext)) {
      result = ContextFileType.PDF;
    } else if ("csv".equals(ext)) {
      result = ContextFileType.CSV;
    } else if (IMAGE_EXTENSIONS.contains(ext)) {
      result = ContextFileType.Image;
    } else if (SPREADSHEET_EXTENSIONS.contains(ext)) {
      result = ContextFileType.Spreadsheet;
    } else if (PRESENTATION_EXTENSIONS.contains(ext)) {
      result = ContextFileType.Presentation;
    } else if (DOCUMENT_EXTENSIONS.contains(ext)) {
      result = ContextFileType.Document;
    } else if (TEXT_EXTENSIONS.contains(ext)) {
      result = ContextFileType.Text;
    } else {
      result = ContextFileType.Other;
    }
    return result;
  }

  private static String normalizeExtension(final String fileExtension) {
    final String normalized;
    if (fileExtension == null) {
      normalized = "";
    } else {
      final String trimmed = fileExtension.trim().toLowerCase(Locale.ROOT);
      normalized = trimmed.startsWith(".") ? trimmed.substring(1) : trimmed;
    }
    return normalized;
  }

  static String buildEntityLink(ContextFile file) {
    return "<#E::" + CONTEXT_FILE_ENTITY + "::" + file.getFullyQualifiedName() + ">";
  }

  /**
   * Safe-for-{@code Content-Disposition} rendering of {@code fileName}. Strips the
   * characters that would let a hostile filename break out of the header
   * ({@code "}, {@code \}, CR, LF) and falls back to {@code "download"} if the
   * sanitized form is empty. Shared with the attachments resource so both upload/download
   * paths apply the same protection.
   */
  public static String sanitizeFileName(String fileName) {
    if (fileName == null) {
      return "download";
    }
    String sanitized = fileName.replaceAll("[\"\\\\\\r\\n]", "_").trim();
    return sanitized.isEmpty() ? "download" : sanitized;
  }

  /**
   * Recover the original name of an uploaded file. Browsers send the multipart
   * {@code filename} as raw UTF-8 bytes, but the multipart parser decodes part headers as
   * ISO-8859-1, so {@code Отчёт.xlsx} arrives as {@code ÐžÑ‚Ñ‡Ñ‘Ñ‚.xlsx}. Re-decodes such a
   * name as UTF-8. Names that are ASCII, contain characters outside ISO-8859-1 (already
   * decoded), or whose bytes are not valid UTF-8 are returned unchanged.
   */
  public static String decodeMultipartFileName(final String fileName) {
    if (fileName == null || !isUtf8DecodingCandidate(fileName)) {
      return fileName;
    }
    return decodeUtf8OrKeep(fileName);
  }

  /** Whether {@code fileName} has non-ASCII characters and all of them fit in ISO-8859-1. */
  private static boolean isUtf8DecodingCandidate(final String fileName) {
    boolean hasNonAscii = false;
    for (int i = 0; i < fileName.length(); i++) {
      final char character = fileName.charAt(i);
      if (character > '\u00FF') {
        return false;
      }
      hasNonAscii |= character > '\u007F';
    }
    return hasNonAscii;
  }

  /** Re-decode the ISO-8859-1 bytes of {@code fileName} as UTF-8, or keep it if invalid. */
  private static String decodeUtf8OrKeep(final String fileName) {
    final ByteBuffer input = ByteBuffer.wrap(fileName.getBytes(StandardCharsets.ISO_8859_1));
    final CharBuffer output = CharBuffer.allocate(input.remaining());
    final CharsetDecoder decoder =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    if (decoder.decode(input, output, true).isError() || decoder.flush(output).isError()) {
      return fileName;
    }
    return output.flip().toString();
  }

  /**
   * Build a {@code Content-Disposition} header value that is safe for non-ASCII
   * filenames. Emits both the legacy quoted {@code filename=} parameter (for older
   * clients) and the RFC 5987 {@code filename*=UTF-8''...} parameter with
   * percent-encoded bytes — so international filenames round-trip while remaining
   * header-injection safe.
   */
  public static String buildContentDisposition(String fileName) {
    String safeAscii = sanitizeFileName(fileName);
    String encoded = URLEncoder.encode(safeAscii, StandardCharsets.UTF_8).replace("+", "%20");
    return "attachment; filename=\"" + safeAscii + "\"; filename*=UTF-8''" + encoded;
  }

  public static BufferedUpload bufferUpload(InputStream inputStream, long maxFileSize)
      throws IOException {
    Path tempFile = Files.createTempFile("context-file-upload-", ".bin");
    MessageDigest digest = sha256Digest();
    long totalBytes = 0L;
    byte[] buffer = new byte[8192];

    try (OutputStream outputStream = Files.newOutputStream(tempFile)) {
      int bytesRead;
      while ((bytesRead = inputStream.read(buffer)) != -1) {
        outputStream.write(buffer, 0, bytesRead);
        digest.update(buffer, 0, bytesRead);
        totalBytes += bytesRead;
        if (exceedsMaxFileSize(totalBytes, maxFileSize)) {
          throw new MaxFileSizeExceededException(totalBytes, maxFileSize);
        }
      }
      return new BufferedUpload(tempFile, totalBytes, HexFormat.of().formatHex(digest.digest()));
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(tempFile);
      throw e;
    }
  }

  static Asset buildAsset(
      ContextFile file,
      String originalFileName,
      String contentType,
      String fileExtension,
      long fileSize,
      String updatedBy) {
    Asset asset = new Asset();
    String entityLink = buildEntityLink(file);
    MessageParser.EntityLink assetLink = MessageParser.EntityLink.parse(entityLink);
    asset.setId(UUID.randomUUID().toString());
    asset.setFileName(originalFileName);
    asset.setContentType(contentType);
    asset.setSize(Math.toIntExact(fileSize));
    asset.setEntityLink(entityLink);
    asset.setFullyQualifiedName(assetLink.getEntityFQN());
    asset.setUrl("");
    asset.setAssetType(AssetType.External);
    asset.setExtension(fileExtension);
    asset.setUpdatedBy(updatedBy);
    asset.setUpdatedAt(System.currentTimeMillis());
    asset.setDeleted(false);
    return asset;
  }

  static ContextFileContent buildContent(
      ContextFile file, Asset asset, String checksum, String updatedBy) {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    return new ContextFileContent()
        .withId(UUID.randomUUID())
        .withName(file.getName() + "_content_" + suffix)
        .withContextFile(file.getEntityReference())
        .withAssetId(asset.getId())
        .withContentType(asset.getContentType())
        .withSize(asset.getSize())
        .withChecksum(checksum)
        .withIngestedAt(System.currentTimeMillis())
        .withIsCurrent(true)
        .withProcessingStatus(ProcessingStatus.Uploaded)
        .withUpdatedBy(updatedBy)
        .withUpdatedAt(System.currentTimeMillis())
        .withDeleted(false);
  }

  static String sha256(byte[] content) {
    return HexFormat.of().formatHex(sha256Digest().digest(content));
  }

  private static MessageDigest sha256Digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required for ContextFile content checksums", e);
    }
  }
}
