package org.openmetadata.service.resources.drive;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.junit.jupiter.api.Test;
import org.jvnet.mimepull.MIMEConfig;
import org.jvnet.mimepull.MIMEMessage;
import org.openmetadata.schema.attachments.Asset;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileContent;
import org.openmetadata.schema.entity.data.ContextFileType;

class ContextFileUploadSupportTest {
  private static final String ASCII_FILE_NAME = "report-2026.pdf";
  private static final String CYRILLIC_FILE_NAME = "Отчёт.xlsx";
  private static final String CJK_FILE_NAME = "報告.pdf";
  private static final String LATIN1_FILE_NAME = "Café.txt";

  @Test
  void detectFileTypeUsesMimeMappings() {
    assertEquals(ContextFileType.PDF, ContextFileUploadSupport.detectFileType("application/pdf"));
    assertEquals(
        ContextFileType.Spreadsheet,
        ContextFileUploadSupport.detectFileType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
    assertEquals(ContextFileType.Image, ContextFileUploadSupport.detectFileType("image/png"));
    assertEquals(ContextFileType.CSV, ContextFileUploadSupport.detectFileType("text/csv"));
    assertEquals(
        ContextFileType.Other, ContextFileUploadSupport.detectFileType("application/octet-stream"));
  }

  @Test
  void detectContentTypeAndFileTypeFallBackToExtension() {
    assertEquals("text/markdown", ContextFileUploadSupport.detectContentType("notes.md", "md"));
    assertEquals("text/csv", ContextFileUploadSupport.detectContentType("contacts.csv", "csv"));
    assertEquals(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        ContextFileUploadSupport.detectContentType("spec.docx", "docx"));
    assertEquals("image/svg+xml", ContextFileUploadSupport.detectContentType("logo.svg", "svg"));
    assertEquals("image/webp", ContextFileUploadSupport.detectContentType("shot.webp", "webp"));
    assertEquals(
        "application/octet-stream",
        ContextFileUploadSupport.detectContentType("archive.unknownext", "unknownext"));

    assertEquals(
        ContextFileType.Text,
        ContextFileUploadSupport.detectFileType("application/octet-stream", "md"));
    assertEquals(
        ContextFileType.CSV,
        ContextFileUploadSupport.detectFileType("application/octet-stream", "csv"));
    assertEquals(
        ContextFileType.Document,
        ContextFileUploadSupport.detectFileType("application/octet-stream", "docx"));
    assertEquals(
        ContextFileType.Spreadsheet,
        ContextFileUploadSupport.detectFileType("application/octet-stream", "xlsx"));
    assertEquals(
        ContextFileType.Presentation,
        ContextFileUploadSupport.detectFileType("application/octet-stream", "pptx"));
    assertEquals(
        ContextFileType.Image,
        ContextFileUploadSupport.detectFileType("application/octet-stream", "svg"));
    assertEquals(
        ContextFileType.PDF,
        ContextFileUploadSupport.detectFileType("application/octet-stream", ".PDF"));
  }

  @Test
  void sanitizeEntityNameProducesDeterministicBoundedName() {
    String name = ContextFileUploadSupport.sanitizeEntityName("Quarterly Report (Final).pdf");
    assertEquals("quarterly_report_final_.pdf", name);
  }

  @Test
  void exceedsMaxFileSizeHonorsConfiguredLimit() {
    assertTrue(ContextFileUploadSupport.exceedsMaxFileSize(1025, 1024));
    assertTrue(!ContextFileUploadSupport.exceedsMaxFileSize(1024, 1024));
    assertTrue(!ContextFileUploadSupport.exceedsMaxFileSize(2048, 0));
  }

  @Test
  void buildAssetAndContentCarryCanonicalFileIdentity() {
    ContextFile file =
        new ContextFile()
            .withId(UUID.randomUUID())
            .withName("q1-report")
            .withFullyQualifiedName("finance.q1-report");
    byte[] bytes = "hello world".getBytes(StandardCharsets.UTF_8);

    Asset asset =
        ContextFileUploadSupport.buildAsset(
            file, "Q1 Report.pdf", "application/pdf", "pdf", bytes.length, "admin");
    ContextFileContent content =
        ContextFileUploadSupport.buildContent(
            file, asset, ContextFileUploadSupport.sha256(bytes), "admin");

    assertNotNull(asset.getId());
    assertEquals("<#E::contextFile::finance.q1-report>", asset.getEntityLink());
    assertEquals(file.getEntityReference(), content.getContextFile());
    assertEquals(asset.getId(), content.getAssetId());
    assertEquals(ContextFileUploadSupport.sha256(bytes), content.getChecksum());
    assertTrue(content.getName().startsWith("q1-report_content_"));
  }

  @Test
  void bufferUploadStreamsToTempFileAndComputesChecksum() throws Exception {
    byte[] bytes = "streamed payload".getBytes(StandardCharsets.UTF_8);

    try (ContextFileUploadSupport.BufferedUpload bufferedUpload =
        ContextFileUploadSupport.bufferUpload(new ByteArrayInputStream(bytes), 1024)) {
      assertEquals(bytes.length, bufferedUpload.getSize());
      assertEquals(ContextFileUploadSupport.sha256(bytes), bufferedUpload.getChecksum());
      try (var inputStream = bufferedUpload.newInputStream()) {
        assertArrayEquals(bytes, inputStream.readAllBytes());
      }
    }
  }

  @Test
  void bufferUploadRejectsOversizedFiles() {
    byte[] bytes = "too-large".getBytes(StandardCharsets.UTF_8);

    ContextFileUploadSupport.MaxFileSizeExceededException ex =
        assertThrows(
            ContextFileUploadSupport.MaxFileSizeExceededException.class,
            () -> ContextFileUploadSupport.bufferUpload(new ByteArrayInputStream(bytes), 3));

    assertEquals(bytes.length, ex.getActualSize());
    assertEquals(3, ex.getMaxFileSize());
  }

  @Test
  void decodeMultipartFileNameRecoversUtf8NameFromParsedUpload() throws Exception {
    final String body =
        "--XX\r\n"
            + "Content-Disposition: form-data; name=\"file\"; filename=\""
            + CYRILLIC_FILE_NAME
            + "\"\r\n"
            + "Content-Type: application/octet-stream\r\n\r\n"
            + "abc\r\n"
            + "--XX--\r\n";
    final MIMEMessage message =
        new MIMEMessage(
            new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
            "XX",
            new MIMEConfig());
    final List<String> header =
        message.getAttachments().getFirst().getHeader("Content-Disposition");
    final String parsed = new FormDataContentDisposition(header.getFirst()).getFileName();

    assertNotEquals(CYRILLIC_FILE_NAME, parsed);
    assertEquals(CYRILLIC_FILE_NAME, ContextFileUploadSupport.decodeMultipartFileName(parsed));
  }

  @Test
  void decodeMultipartFileNameLeavesOtherNamesUnchanged() {
    assertNull(ContextFileUploadSupport.decodeMultipartFileName(null));
    assertEquals(
        ASCII_FILE_NAME, ContextFileUploadSupport.decodeMultipartFileName(ASCII_FILE_NAME));
    assertEquals(
        CYRILLIC_FILE_NAME, ContextFileUploadSupport.decodeMultipartFileName(CYRILLIC_FILE_NAME));
    assertEquals(CJK_FILE_NAME, ContextFileUploadSupport.decodeMultipartFileName(CJK_FILE_NAME));
    assertEquals(
        LATIN1_FILE_NAME, ContextFileUploadSupport.decodeMultipartFileName(LATIN1_FILE_NAME));
  }
}
