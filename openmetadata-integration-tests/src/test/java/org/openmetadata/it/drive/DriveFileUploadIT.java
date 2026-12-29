package org.openmetadata.it.drive;

import static jakarta.ws.rs.core.Response.Status.CREATED;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.dropwizard.jackson.Jackson;
import io.dropwizard.jersey.jackson.JacksonFeature;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import org.apache.http.client.HttpResponseException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.awaitility.core.ConditionTimeoutException;
import org.glassfish.jersey.client.ClientProperties;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.EntityRulesUtil;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.schema.api.data.ContextFilePassage;
import org.openmetadata.schema.api.data.ContextFilePassages;
import org.openmetadata.schema.api.data.CreateContextFile;
import org.openmetadata.schema.api.data.CreateFolder;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileType;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.sdk.test.util.TestNamespaceExtension;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * Integration test for Context Center Drive file upload with S3-backed object storage using
 * fixture files from src/test/resources.
 */
@ExtendWith(TestNamespaceExtension.class)
// Serial: temporarily installs a vector service for file passages.
@Tag(TestLane.SERIAL)
class DriveFileUploadIT {

  private static final String S3_BUCKET = "test-bucket";
  private static final long TOKEN_TTL_SECONDS = 3600;
  private static final String MAIL_DOMAIN = "@test.openmetadata.org";
  private static final String FILE_PATH = "v1/contextCenter/drive/files";
  private static final Duration EXTRACTION_TIMEOUT = Duration.ofSeconds(60);
  private static final Duration SEARCH_VISIBLE_TIMEOUT = Duration.ofSeconds(60);
  private static final Duration POLL_INTERVAL = Duration.ofMillis(500);
  private static final int SEARCH_RESULT_SIZE = 100;
  private static final int DIAGNOSTIC_BODY_LIMIT = 4000;
  private static String serverBaseUrl;
  private static Client multipartClient;
  private static WebTarget uploadTarget;

  @BeforeAll
  static void setup() {
    String itBaseUrl =
        System.getProperty(
            "IT_BASE_URL",
            System.getenv().getOrDefault("IT_BASE_URL", "http://localhost:8585/api"));
    if (itBaseUrl.endsWith("/api")) {
      serverBaseUrl = itBaseUrl.substring(0, itBaseUrl.length() - 4);
    } else {
      serverBaseUrl = itBaseUrl;
    }

    multipartClient = ClientBuilder.newClient();
    multipartClient.register(MultiPartFeature.class);
    multipartClient.register(new JacksonFeature(Jackson.newObjectMapper()));

    uploadTarget =
        multipartClient
            .target(serverBaseUrl + "/api/v1/contextCenter/drive/files/upload")
            .property(ClientProperties.CONNECT_TIMEOUT, 30000)
            .property(ClientProperties.READ_TIMEOUT, 30000);
  }

  @AfterAll
  static void tearDown() {
    if (multipartClient != null) {
      multipartClient.close();
      multipartClient = null;
    }
  }

  private static MultivaluedMap<String, Object> adminAuthHeaders() {
    String token = SdkClients.getAdminToken();
    MultivaluedMap<String, Object> headers = new MultivaluedHashMap<>();
    headers.add("Authorization", "Bearer " + token);
    return headers;
  }

  private byte[] readFixture(String resourcePath) throws IOException {
    try (InputStream inputStream = getClass().getResourceAsStream(resourcePath)) {
      assertNotNull(inputStream, "Missing drive fixture: " + resourcePath);
      return inputStream.readAllBytes();
    }
  }

  private Response uploadFile(String fileName, byte[] content, String displayName, String folderFqn)
      throws IOException {
    try (FormDataMultiPart multipart = new FormDataMultiPart()) {
      if (displayName != null) {
        multipart.field("displayName", displayName);
      }
      if (folderFqn != null) {
        multipart.field("folder", folderFqn);
      }
      multipart.bodyPart(
          new StreamDataBodyPart(
              "file",
              new ByteArrayInputStream(content),
              fileName,
              MediaType.APPLICATION_OCTET_STREAM_TYPE));

      return uploadTarget
          .request()
          .headers(adminAuthHeaders())
          .post(Entity.entity(multipart, multipart.getMediaType()));
    }
  }

  private Response uploadFixture(String resourcePath, String displayName) throws IOException {
    String fileName = resourcePath.substring(resourcePath.lastIndexOf('/') + 1);
    return uploadFixture(resourcePath, fileName, displayName, null);
  }

  private Response uploadUniqueFixture(TestNamespace ns, String resourcePath, String displayName)
      throws IOException {
    return uploadFixture(resourcePath, uniqueUploadedFileName(ns, resourcePath), displayName, null);
  }

  private Response uploadFixture(
      String resourcePath, String uploadedFileName, String displayName, String folderFqn)
      throws IOException {
    return uploadFile(uploadedFileName, readFixture(resourcePath), displayName, folderFqn);
  }

  private String uniqueUploadedFileName(TestNamespace ns, String resourcePath) {
    String fileName = resourcePath.substring(resourcePath.lastIndexOf('/') + 1);
    int dotIndex = fileName.lastIndexOf('.');
    if (dotIndex <= 0) {
      return ns.prefix(fileName);
    }
    return ns.prefix(fileName.substring(0, dotIndex)) + fileName.substring(dotIndex);
  }

  private ContextFile readCreatedContextFile(Response response, String failurePrefix) {
    String body = response.readEntity(String.class);
    assertEquals(CREATED.getStatusCode(), response.getStatus(), failurePrefix + ": " + body);
    return JsonUtils.readValue(body, ContextFile.class);
  }

  private String resolveStoredObjectKey(S3Client s3Client, String assetId) {
    return s3Client
        .listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(S3_BUCKET).build())
        .contents()
        .stream()
        .map(S3Object::key)
        .filter(key -> key.equals(assetId) || key.endsWith(assetId) || key.contains(assetId))
        .findFirst()
        .orElse(null);
  }

  private S3Client buildS3Client() {
    return S3Client.builder()
        .region(Region.US_EAST_1)
        .credentialsProvider(
            StaticCredentialsProvider.create(AwsBasicCredentials.create("accesskey", "secretkey")))
        .endpointOverride(
            URI.create(
                System.getProperty(
                    "IT_S3_ENDPOINT",
                    System.getenv().getOrDefault("IT_S3_ENDPOINT", "http://localhost:9000"))))
        .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
        .build();
  }

  private void assertStoredInS3(String assetId, byte[] expectedBytes) {
    try (S3Client s3Client = buildS3Client()) {
      await()
          .pollDelay(Duration.ZERO)
          .pollInterval(Duration.ofMillis(200))
          .atMost(Duration.ofSeconds(20))
          .untilAsserted(
              () -> {
                String objectKey = resolveStoredObjectKey(s3Client, assetId);
                assertNotNull(objectKey, "Expected uploaded object for asset " + assetId);
                try (ResponseInputStream<GetObjectResponse> objectStream =
                    s3Client.getObject(
                        GetObjectRequest.builder().bucket(S3_BUCKET).key(objectKey).build())) {
                  assertArrayEquals(expectedBytes, objectStream.readAllBytes());
                }
              });
    }
  }

  private void assertRemovedFromS3(String assetId) {
    try (S3Client s3Client = buildS3Client()) {
      await()
          .pollInterval(POLL_INTERVAL)
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertTrue(resolveStoredObjectKey(s3Client, assetId) == null));
    }
  }

  private ContextFile fetchFile(UUID fileId) {
    try {
      return RestClient.admin()
          .getById("v1/contextCenter/drive/files", fileId, "", ContextFile.class);
    } catch (Exception e) {
      throw new AssertionError("Failed to fetch uploaded file " + fileId, e);
    }
  }

  private Folder createFolder(TestNamespace ns, String name) throws Exception {
    return RestClient.admin()
        .create(
            "v1/contextCenter/drive/folders",
            new CreateFolder().withName(ns.prefix(name)),
            Folder.class);
  }

  private void assertSearchContainsFile(String query, UUID fileId) {
    RestClient rest = RestClient.admin();
    String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8);
    String searchPath =
        "v1/search/query?q="
            + encodedQuery
            + "&index=context_file_search_index&from=0&size="
            + SEARCH_RESULT_SIZE;

    try {
      await()
          .pollInterval(POLL_INTERVAL)
          .atMost(SEARCH_VISIBLE_TIMEOUT)
          .untilAsserted(
              () -> {
                try (Response searchResponse = rest.rawGet(searchPath)) {
                  String responseBody = searchResponse.readEntity(String.class);
                  assertEquals(200, searchResponse.getStatus(), responseBody);
                  assertTrue(responseBody.contains(fileId.toString()));
                }
              });
    } catch (ConditionTimeoutException e) {
      throw new AssertionError(searchFailureDiagnostics(rest, searchPath, query, fileId), e);
    }
  }

  private String searchFailureDiagnostics(
      RestClient rest, String searchPath, String query, UUID fileId) {
    String searchResponse = readDiagnosticResponse(rest, searchPath);
    String indexedDocument =
        readDiagnosticResponse(
            rest, "v1/search/get/context_file_search_index/doc/" + fileId.toString());
    return "Context file "
        + fileId
        + " was not searchable for query "
        + query
        + ". Search response: "
        + searchResponse
        + ". Indexed document: "
        + indexedDocument;
  }

  private String readDiagnosticResponse(RestClient rest, String path) {
    try (Response response = rest.rawGet(path)) {
      String body = response.readEntity(String.class);
      String truncatedBody =
          body.length() <= DIAGNOSTIC_BODY_LIMIT
              ? body
              : body.substring(0, DIAGNOSTIC_BODY_LIMIT) + "...[truncated]";
      return "status=" + response.getStatus() + ", body=" + truncatedBody;
    } catch (Exception e) {
      return "request failed: " + e.getMessage();
    }
  }

  private ContextFile awaitProcessed(UUID fileId, String expectedText) {
    await()
        .pollInterval(POLL_INTERVAL)
        .atMost(EXTRACTION_TIMEOUT)
        .untilAsserted(
            () -> {
              ContextFile refreshed = fetchFile(fileId);
              assertEquals(ProcessingStatus.Processed, refreshed.getProcessingStatus());
              assertTrue(refreshed.getExtractedText().contains(expectedText));
            });
    return fetchFile(fileId);
  }

  @Test
  void testPassageSearchAndReadUseCanonicalUpload(TestNamespace ns) throws Exception {
    final String fact = "The " + DrivePassageEmbeddings.FACT_TERM + " is in Oslo.";
    final String text = "Background.\n\n".repeat(16_000) + fact;
    final ContextFile file = uploadText(ns, "passages", text);
    final ContextFile processed = awaitProcessed(file.getId(), "Background.");
    assertFalse(processed.getExtractedText().contains(fact));

    try (var embeddings = new DrivePassageEmbeddings(ns)) {
      embeddings.index(processed);
      assertCanonicalPassage(file, fact, embeddings);
    }
  }

  @Test
  void agentTextIsTheWholeTextOfTheUpload(TestNamespace ns) throws Exception {
    final String text = "Background.\n\n".repeat(16_000) + "The archive is in Oslo.";
    final ContextFile file = uploadText(ns, "agent-text", text);
    awaitProcessed(file.getId(), "Background.");

    try (Response response = readText(file, SdkClients.getAdminToken())) {
      assertEquals(200, response.getStatus());
      final String agentText = response.readEntity(String.class);
      assertTrue(agentText.startsWith("Background."), "the text starts where the file starts");
      assertTrue(agentText.endsWith("The archive is in Oslo."), "the end of the text is not cut");
    }
  }

  private void assertCanonicalPassage(
      ContextFile file, String fact, DrivePassageEmbeddings embeddings)
      throws HttpResponseException {
    final RestClient admin = RestClient.admin();
    final String path = passagePath(file);
    final String query = path + "?q=" + DrivePassageEmbeddings.FACT_TERM + "&limit=1";
    final ContextFilePassages hits = admin.get(query, ContextFilePassages.class);
    assertEquals(file.getId(), hits.getFileId());
    assertEquals(file.getName(), hits.getFileName());
    assertEquals(1, hits.getPassages().size());
    final ContextFilePassage passage = hits.getPassages().getFirst();
    assertTrue(passage.getText().contains(fact));
    assertEquals(hits.getPassageCount() - 1, passage.getIndex());
    embeddings.setEnabled(false);
    assertEquals(503, getFailureStatus(admin, query));
    assertReadMatchesSearch(admin, path, hits);
  }

  private static void assertReadMatchesSearch(
      RestClient admin, String path, ContextFilePassages hits) throws HttpResponseException {
    final int index = hits.getPassages().getFirst().getIndex();
    final var read = admin.get(path + "/" + index, ContextFilePassages.class);
    assertEquals(hits.getPassageCount(), read.getPassageCount());
    assertEquals(hits.getPassages(), read.getPassages());
  }

  @Test
  void testPrivateUploadIsHiddenByThePassageEndpointsAndChunkSearch(TestNamespace ns)
      throws Exception {
    final ContextFile uploaded = uploadText(ns, "private-passages", "Private retrieval text.");
    final ContextFile file = awaitProcessed(uploaded.getId(), "retrieval");
    final User reader = DriveTestUsers.createUser(ns, "passage-reader");

    try (var embeddings = new DrivePassageEmbeddings(ns)) {
      final SubjectContext subject = SubjectContext.getSubjectContext(reader.getName());
      assertFalse(subject.isAdmin());
      embeddings.index(file);
      final String id = file.getId().toString();
      assertFalse(embeddings.vectors().searchChunksByParent(id, "retrieval", 1, subject).isEmpty());
      embeddings.index(makePrivate(file));
      assertTrue(embeddings.vectors().searchChunksByParent(id, "retrieval", 1, subject).isEmpty());
      assertPassageRoutesDenyFileAccess(file, reader);
      assertAdminFindsPrivatePassage(file);
    }
  }

  private static void assertAdminFindsPrivatePassage(ContextFile file)
      throws HttpResponseException {
    final var hits =
        RestClient.admin().get(passagePath(file) + "?q=retrieval", ContextFilePassages.class);
    assertEquals("Private retrieval text.", hits.getPassages().getFirst().getText());
  }

  private static ContextFile makePrivate(ContextFile file) throws HttpResponseException {
    final String original = JsonUtils.pojoToJson(file);
    file.setShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
    return RestClient.admin().patch(FILE_PATH, file.getId(), original, file, ContextFile.class);
  }

  private static void assertPassageRoutesDenyFileAccess(ContextFile file, User reader) {
    final RestClient other = RestClient.forUser(reader.getEmail(), new String[] {});
    final int status = getFailureStatus(other, FILE_PATH + "/" + file.getId());
    assertTrue(status == 403 || status == 404);
    assertEquals(status, getFailureStatus(other, passagePath(file) + "?q=retrieval"));
    assertEquals(status, getFailureStatus(other, passagePath(file) + "/0"));
    final String email = reader.getEmail();
    final String token =
        JwtAuthProvider.tokenFor(reader.getName(), email, new String[] {}, TOKEN_TTL_SECONDS);
    try (Response agentText = readText(file, token)) {
      assertEquals(status, agentText.getStatus());
    }
  }

  private static Response readText(ContextFile file, String token) {
    return multipartClient
        .target(serverBaseUrl + "/api/" + FILE_PATH + "/" + file.getId() + "/text")
        .request(MediaType.TEXT_PLAIN)
        .header("Authorization", "Bearer " + token)
        .get();
  }

  private static String passagePath(ContextFile file) {
    return FILE_PATH + "/" + file.getId() + "/passages";
  }

  private ContextFile uploadText(TestNamespace ns, String name, String text) throws IOException {
    try (Response response =
        uploadFile(ns.prefix(name) + ".txt", text.getBytes(StandardCharsets.UTF_8), null, null)) {
      return readCreatedContextFile(response, "Upload failed");
    }
  }

  private static int getFailureStatus(RestClient rest, String path) {
    return assertThrows(HttpResponseException.class, () -> rest.get(path, String.class))
        .getStatusCode();
  }

  private byte[] createPdf(String text) throws IOException {
    try (PDDocument document = new PDDocument();
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
      PDPage page = new PDPage();
      document.addPage(page);
      try (PDPageContentStream contentStream = new PDPageContentStream(document, page)) {
        contentStream.beginText();
        contentStream.setFont(PDType1Font.HELVETICA_BOLD, 12);
        contentStream.newLineAtOffset(72, 720);
        contentStream.showText(text);
        contentStream.endText();
      }
      document.save(outputStream);
      return outputStream.toByteArray();
    }
  }

  private byte[] createWorkbook(String sheetName, String key, String value) throws IOException {
    try (Workbook workbook = new XSSFWorkbook();
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
      var sheet = workbook.createSheet(sheetName);
      var header = sheet.createRow(0);
      header.createCell(0).setCellValue("Key");
      header.createCell(1).setCellValue("Value");
      var row = sheet.createRow(1);
      row.createCell(0).setCellValue(key);
      row.createCell(1).setCellValue(value);
      workbook.write(outputStream);
      return outputStream.toByteArray();
    }
  }

  private byte[] createPngWithText(String text) throws IOException {
    BufferedImage image = new BufferedImage(1400, 240, BufferedImage.TYPE_INT_RGB);
    Graphics2D graphics = image.createGraphics();
    try {
      graphics.setColor(Color.WHITE);
      graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
      graphics.setColor(Color.BLACK);
      graphics.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      graphics.setFont(new Font("Monospaced", Font.BOLD, 56));
      graphics.drawString(text, 40, 140);
    } finally {
      graphics.dispose();
    }

    try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
      ImageIO.write(image, "png", outputStream);
      return outputStream.toByteArray();
    }
  }

  @Test
  void testUploadPdfToS3(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-report.pdf");
    ContextFile file;
    try (Response response = uploadUniqueFixture(ns, "/drive/sample-report.pdf", "Annual Report")) {
      file = readCreatedContextFile(response, "Upload to S3 failed");
      assertNotNull(file.getId());
      assertNotNull(file.getAssetId(), "File should have assetId from S3 upload");
      assertNotNull(file.getHeadContentId(), "File should point at a current content snapshot");
      assertEquals("Annual Report", file.getDisplayName());
      assertEquals(content.length, file.getFileSize().intValue());
      assertStoredInS3(file.getAssetId(), content);
    }

    ContextFile refreshed = awaitProcessed(file.getId(), "Context Center PDF Fixture");
    assertEquals(1, refreshed.getPageCount());
  }

  @Test
  void testUploadSpreadsheetToS3(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-pricing.xlsx");
    Response response = uploadUniqueFixture(ns, "/drive/sample-pricing.xlsx", "Pricing Sheet");

    ContextFile file = readCreatedContextFile(response, "Upload failed");
    assertNotNull(file.getAssetId());
    assertNotNull(file.getHeadContentId());
    assertEquals("Pricing Sheet", file.getDisplayName());
    assertEquals(content.length, file.getFileSize().intValue());
  }

  @Test
  void testUploadCsvToS3(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-data.csv");
    String uploadedFileName = uniqueUploadedFileName(ns, "/drive/sample-data.csv");
    Response response = uploadFixture("/drive/sample-data.csv", uploadedFileName, null, null);

    ContextFile file = readCreatedContextFile(response, "Upload failed");
    assertNotNull(file.getAssetId());
    assertNotNull(file.getHeadContentId());
    assertEquals(uploadedFileName, file.getDisplayName());
    assertEquals(content.length, file.getFileSize().intValue());
  }

  @Test
  void testUploadVerifyFileSize(TestNamespace ns) throws Exception {
    byte[] contentBytes = readFixture("/drive/sample-notes.txt");
    try (Response response = uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Sized File")) {
      ContextFile file = readCreatedContextFile(response, "Upload failed");
      assertEquals(
          contentBytes.length,
          file.getFileSize().intValue(),
          "File size should match uploaded bytes");
      assertEquals("txt", file.getFileExtension());
      assertEquals(ProcessingStatus.Uploaded, file.getProcessingStatus());
      assertNotNull(file.getHeadContentId());
    }
  }

  @Test
  void testUploadedTextFileIsSearchableByExtractedText(TestNamespace ns) throws Exception {
    String uniqueToken = "contextneedle" + UUID.randomUUID().toString().replace("-", "");
    byte[] content =
        ("User supplied context that should be searchable " + uniqueToken)
            .getBytes(StandardCharsets.UTF_8);

    ContextFile file;
    try (Response response =
        uploadFile(
            uniqueUploadedFileName(ns, "search-fixture.txt"),
            content,
            ns.shortPrefix("Search Fixture"),
            null)) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      file = JsonUtils.readValue(body, ContextFile.class);
    }

    awaitProcessed(file.getId(), uniqueToken);

    assertSearchContainsFile(uniqueToken, file.getId());
  }

  @Test
  void testUploadedPdfIsSearchableByExtractedText(TestNamespace ns) throws Exception {
    String uniqueToken = "pdfneedle" + UUID.randomUUID().toString().replace("-", "");
    byte[] content = createPdf("Quarterly context for " + uniqueToken);

    ContextFile file;
    try (Response response =
        uploadFile(
            uniqueUploadedFileName(ns, "search-fixture.pdf"),
            content,
            ns.shortPrefix("PDF Search"),
            null)) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      file = JsonUtils.readValue(body, ContextFile.class);
    }

    awaitProcessed(file.getId(), uniqueToken);

    assertSearchContainsFile(uniqueToken, file.getId());
  }

  @Test
  void testUploadedSpreadsheetIsSearchableByExtractedText(TestNamespace ns) throws Exception {
    String uniqueToken = "sheetneedle" + UUID.randomUUID().toString().replace("-", "");
    byte[] content = createWorkbook("Pricing", "SearchToken", uniqueToken);

    ContextFile file;
    try (Response response =
        uploadFile(
            uniqueUploadedFileName(ns, "search-fixture.xlsx"),
            content,
            ns.shortPrefix("Spreadsheet Search"),
            null)) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      file = JsonUtils.readValue(body, ContextFile.class);
    }

    awaitProcessed(file.getId(), uniqueToken);

    assertSearchContainsFile(uniqueToken, file.getId());
  }

  @Test
  void testUploadedImageIsStoredWithoutTextExtraction(TestNamespace ns) throws Exception {
    byte[] content = createPngWithText("Revenue chart");

    ContextFile file;
    try (Response response =
        uploadFile(
            uniqueUploadedFileName(ns, "image-fixture.png"),
            content,
            ns.shortPrefix("Image Upload"),
            null)) {
      file = readCreatedContextFile(response, "Upload failed");
    }

    UUID fileId = file.getId();
    await()
        .pollInterval(POLL_INTERVAL)
        .atMost(EXTRACTION_TIMEOUT)
        .untilAsserted(
            () ->
                assertEquals(
                    ProcessingStatus.Unsupported, fetchFile(fileId).getProcessingStatus()));
    assertNull(fetchFile(fileId).getExtractedText());
  }

  @Test
  void testUploadFileIntoFolder(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();
    Folder folder =
        rest.create(
            "v1/contextCenter/drive/folders",
            new CreateFolder().withName(ns.prefix("upload-target-folder")),
            Folder.class);

    Response response =
        uploadFixture(
            "/drive/sample-report.pdf",
            "nested.pdf",
            "File In Folder",
            folder.getFullyQualifiedName());

    String body = response.readEntity(String.class);
    assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);

    ContextFile file = JsonUtils.readValue(body, ContextFile.class);
    assertNotNull(file.getAssetId());
    assertNotNull(file.getHeadContentId());

    ContextFile fetched =
        rest.getById("v1/contextCenter/drive/files", file.getId(), "folder", ContextFile.class);
    assertNotNull(fetched.getFolder(), "File should be in folder");
    assertEquals(folder.getId(), fetched.getFolder().getId());
  }

  @Test
  void testUploadIntoDomain(TestNamespace ns) throws Exception {
    // The UI uploads under the navbar domain pick, so the file must not be left without a domain.
    RestClient rest = RestClient.admin();
    Domain domain =
        rest.create(
            "v1/domains",
            new CreateDomain()
                .withName(ns.prefix("upload-domain"))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("upload target"),
            Domain.class);

    ContextFile file;
    try (FormDataMultiPart multipart = new FormDataMultiPart()) {
      multipart.field("domain", domain.getFullyQualifiedName());
      multipart.bodyPart(
          new StreamDataBodyPart(
              "file",
              new ByteArrayInputStream(readFixture("/drive/sample-report.pdf")),
              uniqueUploadedFileName(ns, "/drive/sample-report.pdf"),
              MediaType.APPLICATION_OCTET_STREAM_TYPE));
      Response response =
          uploadTarget
              .request()
              .headers(adminAuthHeaders())
              .post(Entity.entity(multipart, multipart.getMediaType()));
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      file = JsonUtils.readValue(body, ContextFile.class);
    }

    ContextFile fetched =
        rest.getById("v1/contextCenter/drive/files", file.getId(), "domains", ContextFile.class);
    assertEquals(
        List.of(domain.getId()), fetched.getDomains().stream().map(d -> d.getId()).toList());
  }

  /** The rule against several domains is switched off, which this serial class may do. */
  @Test
  void aMemberOfOneOfAFoldersDomainsUploadsIntoIt(TestNamespace ns) throws Exception {
    Domain finance = createDomain(ns, "finance");
    Domain retail = createDomain(ns, "retail");
    Domain other = createDomain(ns, "other");
    byte[] content = readFixture("/drive/sample-report.pdf");
    boolean ruleWasEnabled = EntityRulesUtil.isMultiDomainRuleEnabled(SdkClients.adminClient());
    EntityRulesUtil.toggleMultiDomainRule(SdkClients.adminClient(), false);
    try {
      Folder folder =
          RestClient.admin()
              .create(
                  "v1/contextCenter/drive/folders",
                  new CreateFolder()
                      .withName(ns.prefix("shared"))
                      .withDomains(
                          List.of(finance.getFullyQualifiedName(), retail.getFullyQualifiedName())),
                  Folder.class);

      try (Response member = uploadAs(domainMember(ns, "member", finance), content, folder);
          Response stranger = uploadAs(domainMember(ns, "stranger", other), content, folder)) {
        String body = member.readEntity(String.class);
        assertEquals(CREATED.getStatusCode(), member.getStatus(), body);
        assertEquals(Response.Status.FORBIDDEN.getStatusCode(), stranger.getStatus());
      }
    } finally {
      EntityRulesUtil.toggleMultiDomainRule(SdkClients.adminClient(), ruleWasEnabled);
    }
  }

  private static Domain createDomain(TestNamespace ns, String name) throws HttpResponseException {
    return RestClient.admin()
        .create(
            "v1/domains",
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("upload target"),
            Domain.class);
  }

  /** The name of a new user who may only touch what is in {@code domain}. */
  private static String domainMember(TestNamespace ns, String name, Domain domain) {
    String userName = ns.shortPrefix(name);
    SdkClients.adminClient()
        .users()
        .create(
            new CreateUser()
                .withName(userName)
                .withEmail(userName + MAIL_DOMAIN)
                .withRoles(
                    Stream.of("DomainOnlyAccessRole", "DataSteward")
                        .map(role -> SdkClients.adminClient().roles().getByName(role).getId())
                        .toList())
                .withDomains(List.of(domain.getFullyQualifiedName())));
    return userName;
  }

  private static Response uploadAs(String user, byte[] content, Folder folder) throws IOException {
    try (FormDataMultiPart form = new FormDataMultiPart()) {
      form.field("folder", folder.getFullyQualifiedName());
      form.bodyPart(
          new StreamDataBodyPart(
              "file",
              new ByteArrayInputStream(content),
              UUID.randomUUID() + ".pdf",
              MediaType.APPLICATION_OCTET_STREAM_TYPE));
      return uploadTarget
          .request()
          .header(
              "Authorization",
              "Bearer "
                  + JwtAuthProvider.tokenFor(
                      user, user + MAIL_DOMAIN, new String[] {}, TOKEN_TTL_SECONDS))
          .post(Entity.entity(form, form.getMediaType()));
    }
  }

  @Test
  void testUploadRejectsDuplicateFileNameCaseInsensitiveInRoot(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-report.pdf");

    try (Response resp1 = uploadFile("Duplicate.PDF", content, "First Title", null);
        Response resp2 = uploadFile("duplicate.pdf", content, "Different Title", null)) {
      String body1 = resp1.readEntity(String.class);
      String body2 = resp2.readEntity(String.class);

      assertEquals(CREATED.getStatusCode(), resp1.getStatus(), "First upload failed: " + body1);
      ContextFile file = JsonUtils.readValue(body1, ContextFile.class);
      assertEquals("First Title", file.getDisplayName());
      assertStoredInS3(file.getAssetId(), content);

      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), resp2.getStatus(), body2);
      assertTrue(body2.contains("duplicate.pdf"));
    }
  }

  @Test
  void testUploadRejectsDuplicateFileNameCaseInsensitiveInSameFolder(TestNamespace ns)
      throws Exception {
    byte[] content = "nested duplicate content".getBytes(StandardCharsets.UTF_8);
    Folder folder = createFolder(ns, "duplicate-upload-folder");

    try (Response resp1 =
            uploadFile(
                "NestedDuplicate.txt", content, "Nested First", folder.getFullyQualifiedName());
        Response resp2 =
            uploadFile(
                "nestedduplicate.TXT",
                content,
                "Nested Different",
                folder.getFullyQualifiedName())) {
      String body1 = resp1.readEntity(String.class);
      String body2 = resp2.readEntity(String.class);

      assertEquals(CREATED.getStatusCode(), resp1.getStatus(), "First upload failed: " + body1);
      ContextFile file = JsonUtils.readValue(body1, ContextFile.class);
      assertEquals("Nested First", file.getDisplayName());
      assertEquals(folder.getId(), file.getFolder().getId());
      assertStoredInS3(file.getAssetId(), content);

      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), resp2.getStatus(), body2);
      assertTrue(body2.contains("nestedduplicate.txt"));
    }
  }

  @Test
  void testUploadRejectsDuplicateSanitizedFileName() throws Exception {
    byte[] content = "duplicate sanitized content".getBytes(StandardCharsets.UTF_8);
    String fileName = "Quarterly Report (" + UUID.randomUUID() + ").pdf";
    String expectedName =
        fileName.replaceAll("[^a-zA-Z0-9._-]", "_").replaceAll("_+", "_").toLowerCase();

    try (Response resp1 = uploadFile(fileName, content, "First Title", null);
        Response resp2 = uploadFile(fileName, content, "Different Title", null)) {
      String body1 = resp1.readEntity(String.class);
      String body2 = resp2.readEntity(String.class);

      assertEquals(CREATED.getStatusCode(), resp1.getStatus(), "First upload failed: " + body1);
      ContextFile file = JsonUtils.readValue(body1, ContextFile.class);
      assertEquals(expectedName, file.getName());
      assertStoredInS3(file.getAssetId(), content);

      assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), resp2.getStatus(), body2);
      assertTrue(body2.contains(expectedName));
    }
  }

  @Test
  void testUploadAllowsSameFileNameInDifferentFolders(TestNamespace ns) throws Exception {
    byte[] content = "shared name different folders".getBytes(StandardCharsets.UTF_8);
    Folder firstFolder = createFolder(ns, "shared-name-first-folder");
    Folder secondFolder = createFolder(ns, "shared-name-second-folder");

    try (Response resp1 =
            uploadFile(
                "shared-name.txt",
                content,
                "First Folder Title",
                firstFolder.getFullyQualifiedName());
        Response resp2 =
            uploadFile(
                "SHARED-NAME.txt",
                content,
                "Second Folder Different Title",
                secondFolder.getFullyQualifiedName())) {
      String body1 = resp1.readEntity(String.class);
      String body2 = resp2.readEntity(String.class);

      assertEquals(CREATED.getStatusCode(), resp1.getStatus(), "First upload failed: " + body1);
      assertEquals(CREATED.getStatusCode(), resp2.getStatus(), "Second upload failed: " + body2);

      ContextFile firstFile = JsonUtils.readValue(body1, ContextFile.class);
      ContextFile secondFile = JsonUtils.readValue(body2, ContextFile.class);
      assertEquals(firstFolder.getId(), firstFile.getFolder().getId());
      assertEquals(secondFolder.getId(), secondFile.getFolder().getId());
      assertEquals("First Folder Title", firstFile.getDisplayName());
      assertEquals("Second Folder Different Title", secondFile.getDisplayName());
      assertStoredInS3(firstFile.getAssetId(), content);
      assertStoredInS3(secondFile.getAssetId(), content);
    }
  }

  @Test
  void testUploadLargeFileRejected(TestNamespace ns) throws Exception {
    Response response =
        uploadFile("too_large.jpg", readFixture("/2mb-jpg-example-file.jpg"), "Too Large", null);

    assertTrue(
        response.getStatus() >= 400,
        "Oversized upload should be rejected, got " + response.getStatus());
  }

  @Test
  void testUploadDetectsFileType(TestNamespace ns) throws Exception {
    ContextFile pdf;
    ContextFile csv;
    ContextFile spreadsheet;
    ContextFile text;
    try (Response pdfResp = uploadUniqueFixture(ns, "/drive/sample-report.pdf", "PDF Test");
        Response csvResp = uploadUniqueFixture(ns, "/drive/sample-data.csv", "CSV Test");
        Response spreadsheetResp =
            uploadUniqueFixture(ns, "/drive/sample-pricing.xlsx", "Spreadsheet Test");
        Response textResp = uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Text Test")) {
      pdf = readCreatedContextFile(pdfResp, "PDF upload failed");
      csv = readCreatedContextFile(csvResp, "CSV upload failed");
      spreadsheet = readCreatedContextFile(spreadsheetResp, "Spreadsheet upload failed");
      text = readCreatedContextFile(textResp, "Text upload failed");
    }

    assertEquals(ContextFileType.PDF, pdf.getFileType());
    assertEquals(ContextFileType.CSV, csv.getFileType());
    assertEquals(ContextFileType.Spreadsheet, spreadsheet.getFileType());
    assertEquals(ContextFileType.Text, text.getFileType());
  }

  @Test
  void testDownloadUploadedFileThroughContextFileEndpoint(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-notes.txt");

    Response uploadResponse = uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Download Test");
    ContextFile file = readCreatedContextFile(uploadResponse, "Upload failed");

    await()
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> {
              try (Response downloadResponse =
                      multipartClient
                          .target(
                              serverBaseUrl
                                  + "/api/v1/contextCenter/drive/files/"
                                  + file.getId()
                                  + "/download?redirect=false")
                          .request()
                          .headers(adminAuthHeaders())
                          .get();
                  InputStream downloaded = downloadResponse.readEntity(InputStream.class)) {
                assertEquals(200, downloadResponse.getStatus());
                assertArrayEquals(content, downloaded.readAllBytes());
              }
            });
  }

  @Test
  void testBulkDownloadUploadedFilesAsZip(TestNamespace ns) throws Exception {
    byte[] firstContent = "first bulk download".getBytes(StandardCharsets.UTF_8);
    byte[] secondContent = "second bulk download".getBytes(StandardCharsets.UTF_8);

    ContextFile firstFile;
    try (Response response = uploadFile("bulk-one.txt", firstContent, "Bulk One", null)) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      firstFile = JsonUtils.readValue(body, ContextFile.class);
    }

    ContextFile secondFile;
    try (Response response = uploadFile("bulk-two.txt", secondContent, "Bulk Two", null)) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      secondFile = JsonUtils.readValue(body, ContextFile.class);
    }

    Map<String, Object> request =
        Map.of("ids", List.of(firstFile.getId().toString(), secondFile.getId().toString()));
    try (Response downloadResponse =
            multipartClient
                .target(serverBaseUrl + "/api/v1/contextCenter/drive/files/bulk/download")
                .request()
                .headers(adminAuthHeaders())
                .post(Entity.entity(JsonUtils.pojoToJson(request), MediaType.APPLICATION_JSON));
        ZipInputStream zipInputStream =
            new ZipInputStream(downloadResponse.readEntity(InputStream.class))) {
      assertEquals(200, downloadResponse.getStatus());

      Map<String, byte[]> entries = new HashMap<>();
      ZipEntry entry;
      while ((entry = zipInputStream.getNextEntry()) != null) {
        entries.put(entry.getName(), zipInputStream.readAllBytes());
        zipInputStream.closeEntry();
      }

      assertArrayEquals(firstContent, entries.get("bulk-one.txt"));
      assertArrayEquals(secondContent, entries.get("bulk-two.txt"));
    }
  }

  @Test
  void testBulkDownloadDisambiguatesGeneratedZipEntryCollisions(TestNamespace ns) throws Exception {
    byte[] firstContent = "first collision download".getBytes(StandardCharsets.UTF_8);
    byte[] explicitContent = "explicit collision download".getBytes(StandardCharsets.UTF_8);
    byte[] secondContent = "second collision download".getBytes(StandardCharsets.UTF_8);
    Folder firstFolder = createFolder(ns, "zip-collision-first-folder");
    Folder explicitFolder = createFolder(ns, "zip-collision-explicit-folder");
    Folder secondFolder = createFolder(ns, "zip-collision-second-folder");

    ContextFile firstFile;
    try (Response response =
        uploadFile(
            "collision.txt",
            firstContent,
            "Collision First",
            firstFolder.getFullyQualifiedName())) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      firstFile = JsonUtils.readValue(body, ContextFile.class);
    }

    ContextFile explicitFile;
    try (Response response =
        uploadFile(
            "collision (2).txt",
            explicitContent,
            "Collision Explicit",
            explicitFolder.getFullyQualifiedName())) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      explicitFile = JsonUtils.readValue(body, ContextFile.class);
    }

    ContextFile secondFile;
    try (Response response =
        uploadFile(
            "collision.txt",
            secondContent,
            "Collision Second",
            secondFolder.getFullyQualifiedName())) {
      String body = response.readEntity(String.class);
      assertEquals(CREATED.getStatusCode(), response.getStatus(), "Upload failed: " + body);
      secondFile = JsonUtils.readValue(body, ContextFile.class);
    }

    Map<String, Object> request =
        Map.of(
            "ids",
            List.of(
                firstFile.getId().toString(),
                explicitFile.getId().toString(),
                secondFile.getId().toString()));
    try (Response downloadResponse =
            multipartClient
                .target(serverBaseUrl + "/api/v1/contextCenter/drive/files/bulk/download")
                .request()
                .headers(adminAuthHeaders())
                .post(Entity.entity(JsonUtils.pojoToJson(request), MediaType.APPLICATION_JSON));
        ZipInputStream zipInputStream =
            new ZipInputStream(downloadResponse.readEntity(InputStream.class))) {
      assertEquals(200, downloadResponse.getStatus());

      Map<String, byte[]> entries = new HashMap<>();
      ZipEntry entry;
      while ((entry = zipInputStream.getNextEntry()) != null) {
        entries.put(entry.getName(), zipInputStream.readAllBytes());
        zipInputStream.closeEntry();
      }

      assertEquals(3, entries.size());
      assertArrayEquals(firstContent, entries.get("collision.txt"));
      assertArrayEquals(explicitContent, entries.get("collision (2).txt"));
      assertArrayEquals(secondContent, entries.get("collision (3).txt"));
    }
  }

  @Test
  void testDownloadUploadedFileThroughSignedRedirect(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-notes.txt");

    Response uploadResponse =
        uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Redirect Download");
    ContextFile file = readCreatedContextFile(uploadResponse, "Upload failed");

    await()
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> {
              try (Response redirectResponse =
                      multipartClient
                          .target(
                              serverBaseUrl
                                  + "/api/v1/contextCenter/drive/files/"
                                  + file.getId()
                                  + "/download")
                          .property(ClientProperties.FOLLOW_REDIRECTS, false)
                          .request()
                          .headers(adminAuthHeaders())
                          .get();
                  Client signedUrlClient = ClientBuilder.newClient()) {
                assertEquals(307, redirectResponse.getStatus());
                String signedUrl = redirectResponse.getHeaderString("Location");
                assertNotNull(signedUrl);

                try (Response signedDownload = signedUrlClient.target(signedUrl).request().get();
                    InputStream downloaded = signedDownload.readEntity(InputStream.class)) {
                  assertEquals(200, signedDownload.getStatus());
                  assertArrayEquals(content, downloaded.readAllBytes());
                }
              }
            });
  }

  @Test
  void testSoftDeletedFileCanDownloadFromTrash(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-notes.txt");
    RestClient rest = RestClient.admin();

    Response uploadResponse = uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Trash Download");
    ContextFile file = readCreatedContextFile(uploadResponse, "Upload failed");
    rest.delete("v1/contextCenter/drive/files", file.getId());

    try (Response downloadResponse =
            multipartClient
                .target(
                    serverBaseUrl
                        + "/api/v1/contextCenter/drive/files/"
                        + file.getId()
                        + "/download?include=all&redirect=false")
                .request()
                .headers(adminAuthHeaders())
                .get();
        InputStream downloaded = downloadResponse.readEntity(InputStream.class)) {
      assertEquals(200, downloadResponse.getStatus());
      assertArrayEquals(content, downloaded.readAllBytes());
    }
  }

  @Test
  void testMetadataUpdatesPreserveUploadedContent(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();
    byte[] content = readFixture("/drive/sample-notes.txt");
    ContextFile uploaded;
    try (Response response = uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Metadata edits")) {
      uploaded = readCreatedContextFile(response, "Upload failed");
    }
    assertNotNull(uploaded.getAssetId());
    assertNotNull(uploaded.getHeadContentId());

    ContextFile updated =
        rest.update(
            FILE_PATH,
            new CreateContextFile()
                .withName(uploaded.getName())
                .withDescription("Updated metadata"),
            ContextFile.class);
    assertContentReferences(uploaded, updated);
    assertContentReferences(uploaded, fetchFile(uploaded.getId()));

    String original = JsonUtils.pojoToJson(updated);
    updated.withAssetId(null).withHeadContentId(null).withDescription("Cleared metadata fields");
    updated = rest.patch(FILE_PATH, updated.getId(), original, updated, ContextFile.class);
    assertContentReferences(uploaded, updated);
    assertContentReferences(uploaded, fetchFile(uploaded.getId()));
    assertArrayEquals(content, downloadContent(rest, uploaded.getId()));
  }

  @Test
  void testMetadataOnlyFileKeepsIndependentContent(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "metadata-owner");
    RestClient ownerRest = RestClient.forUser(owner.getEmail(), new String[] {});
    byte[] content = readFixture("/drive/sample-notes.txt");
    ContextFile uploaded;
    try (Response response = uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Stored content")) {
      uploaded = readCreatedContextFile(response, "Upload failed");
    }
    String original = JsonUtils.pojoToJson(uploaded);
    uploaded.setShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
    uploaded = admin.patch(FILE_PATH, uploaded.getId(), original, uploaded, ContextFile.class);
    try (Response response = ownerRest.rawGet(FILE_PATH + "/" + uploaded.getId() + "/download")) {
      assertEquals(403, response.getStatus());
    }
    try (Response response =
        ownerRest.rawDelete(FILE_PATH + "/" + uploaded.getId() + "?hardDelete=true")) {
      assertEquals(403, response.getStatus());
    }

    ContextFile metadata =
        admin.create(
            FILE_PATH,
            new CreateContextFile()
                .withName(ns.prefix("metadata-only"))
                .withOwners(List.of(owner.getEntityReference())),
            ContextFile.class);
    original = JsonUtils.pojoToJson(metadata);
    metadata.withAssetId(uploaded.getAssetId()).withDescription("First metadata edit");
    metadata = ownerRest.patch(FILE_PATH, metadata.getId(), original, metadata, ContextFile.class);
    assertNull(metadata.getAssetId());
    assertNull(fetchFile(metadata.getId()).getAssetId());

    original = JsonUtils.pojoToJson(metadata);
    metadata.withHeadContentId(uploaded.getHeadContentId()).withDescription("Second metadata edit");
    metadata = ownerRest.patch(FILE_PATH, metadata.getId(), original, metadata, ContextFile.class);
    assertNull(metadata.getHeadContentId());
    assertNull(fetchFile(metadata.getId()).getHeadContentId());
    try (Response response = ownerRest.rawGet(FILE_PATH + "/" + metadata.getId() + "/download")) {
      assertEquals(404, response.getStatus());
    }

    UUID metadataId = metadata.getId();
    ownerRest.hardDelete(FILE_PATH, metadataId);
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              try (Response response =
                  admin.rawGet(FILE_PATH + "/" + metadataId + "?include=all")) {
                assertEquals(404, response.getStatus());
              }
            });
    assertArrayEquals(content, downloadContent(admin, uploaded.getId()));
    assertStoredInS3(uploaded.getAssetId(), content);
  }

  private void assertContentReferences(ContextFile expected, ContextFile actual) {
    assertEquals(expected.getAssetId(), actual.getAssetId());
    assertEquals(expected.getHeadContentId(), actual.getHeadContentId());
  }

  private byte[] downloadContent(RestClient rest, UUID id) {
    try (Response response = rest.rawGet(FILE_PATH + "/" + id + "/download?redirect=false")) {
      assertEquals(200, response.getStatus());
      return response.readEntity(byte[].class);
    }
  }

  @Test
  void testHardDeleteRemovesObjectFromS3(TestNamespace ns) throws Exception {
    byte[] content = readFixture("/drive/sample-notes.txt");
    RestClient rest = RestClient.admin();

    Response uploadResponse = uploadUniqueFixture(ns, "/drive/sample-notes.txt", "Hard Delete");
    ContextFile file = readCreatedContextFile(uploadResponse, "Upload failed");
    assertStoredInS3(file.getAssetId(), content);

    rest.hardDelete("v1/contextCenter/drive/files", file.getId());

    // Hard delete is asynchronous: the server returns 200 immediately, then a background
    // worker soft-deletes (if needed), removes search/relationship state, drops the row,
    // and unlinks the object from S3. Under CI load this chain can take well over 10s,
    // so poll with a generous ceiling rather than gambling on a tight window.
    await()
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              try (Response deletedResponse =
                  rest.rawGet("v1/contextCenter/drive/files/" + file.getId() + "?include=all")) {
                assertEquals(404, deletedResponse.getStatus());
              }
            });
    assertRemovedFromS3(file.getAssetId());
  }
}
