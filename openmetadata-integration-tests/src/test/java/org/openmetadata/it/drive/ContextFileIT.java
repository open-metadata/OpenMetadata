package org.openmetadata.it.drive;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.apache.http.client.HttpResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.util.ChangeEventLog;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.schema.api.ai.CreateAISkill;
import org.openmetadata.schema.api.context.CreateContextMemory;
import org.openmetadata.schema.api.data.ContextFilePassages;
import org.openmetadata.schema.api.data.CreateContextFile;
import org.openmetadata.schema.api.data.CreateFolder;
import org.openmetadata.schema.api.data.MoveContextFileRequest;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.tasks.ResolveTask;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryDispute;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemorySharedPrincipal;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.ContextFileSourceType;
import org.openmetadata.schema.entity.data.ContextFileType;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ApiException;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.fluent.DatabaseSchemas;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.fluent.Tables;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.services.domains.DataProductService;
import org.openmetadata.sdk.services.domains.DomainService;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.sdk.test.util.SdkClients;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.sdk.test.util.TestNamespaceExtension;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.util.ListCursors;
import org.openmetadata.service.util.RequestEntityCache;

@ExtendWith(TestNamespaceExtension.class)
class ContextFileIT {

  private static final String FILE_PATH = "v1/contextCenter/drive/files";
  private static final String FOLDER_PATH = "v1/contextCenter/drive/folders";
  private static final String MEMORY_PATH = "v1/contextCenter/memories";
  private static final String TASK_PATH = "v1/tasks";
  private static final String FILE_INDEX = "context_file_search_index";
  private static final String TIER_1 = "Tier.Tier1";

  private ContextFile createFile(RestClient rest, CreateContextFile request)
      throws HttpResponseException {
    return rest.create(FILE_PATH, request, ContextFile.class);
  }

  private ContextFile getFile(RestClient rest, UUID id, String fields)
      throws HttpResponseException {
    return rest.getById(FILE_PATH, id, fields, ContextFile.class);
  }

  @Test
  void testPassageReadUsesLegacyTextWithoutContentSnapshot(TestNamespace ns) throws Exception {
    final RestClient rest = RestClient.admin();
    final ContextFile file =
        createFile(rest, new CreateContextFile().withName(ns.prefix("legacy-text")));
    final String secondChunk = "The legacy archive is in Oslo.";
    final String text = "background ".repeat(380) + secondChunk;
    rest.patch(
        FILE_PATH,
        file.getId(),
        JsonUtils.pojoToJson(file),
        file.withExtractedText(text),
        ContextFile.class);

    final String path = FILE_PATH + "/" + file.getId() + "/passages";
    final ContextFilePassages result = rest.get(path + "/1", ContextFilePassages.class);
    assertEquals(2, result.getPassageCount());
    assertEquals(1, result.getPassages().getFirst().getIndex());
    assertEquals(secondChunk, result.getPassages().getFirst().getText());
    assertEquals(
        404,
        assertThrows(HttpResponseException.class, () -> rest.get(path + "/2", String.class))
            .getStatusCode());
  }

  @Test
  void testPassageQueryValidation(TestNamespace ns) throws Exception {
    final RestClient rest = RestClient.admin();
    final ContextFile file =
        createFile(rest, new CreateContextFile().withName(ns.prefix("text-validation")));
    final String path = FILE_PATH + "/" + file.getId();
    for (String invalid :
        List.of(
            "/passages",
            "/passages?q=%20",
            "/passages?q=word&limit=11",
            "/passages?q=word&limit=0",
            "/passages/-1")) {
      final HttpResponseException error =
          assertThrows(HttpResponseException.class, () -> rest.get(path + invalid, String.class));
      assertEquals(400, error.getStatusCode(), invalid);
    }
  }

  private Folder createFolder(RestClient rest, CreateFolder request) throws HttpResponseException {
    return rest.create(FOLDER_PATH, request, Folder.class);
  }

  /**
   * Creates a knowledge pill linked to {@code file} the way extraction would, without needing a
   * model: the MENTIONED_IN edge the delete cascade walks comes from sourceEntity + sourceType.
   */
  private ContextMemory createExtractedMemory(RestClient rest, String name, ContextFile file)
      throws HttpResponseException {
    return rest.create(
        MEMORY_PATH,
        new CreateContextMemory()
            .withName(name)
            .withTitle(name)
            .withQuestion("What does " + name + " state?")
            .withAnswer("It states " + name + ".")
            .withSourceType(ContextMemorySourceType.FILE_EXTRACTION)
            .withSourceEntity(file.getEntityReference()),
        ContextMemory.class);
  }

  /** HTTP status of an {@code include=all} read — 404 means the row is really gone, not tombstoned. */
  private int memoryStatusIncludingDeleted(RestClient rest, UUID memoryId) {
    try (Response response = rest.rawGet(MEMORY_PATH + "/" + memoryId + "?include=all")) {
      return response.getStatus();
    }
  }

  /** Soft-deleted: an ordinary read no longer finds the memory, an {@code include=all} one does. */
  private void assertArchived(RestClient rest, UUID memoryId) {
    try (Response plain = rest.rawGet(MEMORY_PATH + "/" + memoryId)) {
      assertEquals(404, plain.getStatus());
    }
    try (Response archived = rest.rawGet(MEMORY_PATH + "/" + memoryId + "?include=all")) {
      assertEquals(200, archived.getStatus());
      assertTrue(
          JsonUtils.readTree(archived.readEntity(String.class)).get("deleted").asBoolean(),
          "the memory is archived, not deleted");
    }
  }

  /** The live memory: an ordinary read finds it. */
  private ContextMemory getMemory(RestClient rest, UUID memoryId) throws HttpResponseException {
    return rest.getById(MEMORY_PATH, memoryId, "", ContextMemory.class);
  }

  /** Holds the memory in review against {@code disputed}, as reconciliation does. */
  private ContextMemory holdForReview(RestClient rest, ContextMemory memory, ContextMemory disputed)
      throws HttpResponseException {
    ContextMemory current = getMemory(rest, memory.getId());
    ContextMemory held =
        JsonUtils.deepCopy(current, ContextMemory.class)
            .withEntityStatus(ContextMemoryStatus.DRAFT)
            .withStatusReason("contradicts: the order threshold differs")
            .withDisputes(
                List.of(
                    new MemoryDispute()
                        .withMemory(disputed.getEntityReference())
                        .withReason("Five orders against three orders")));
    return rest.patch(
        MEMORY_PATH, memory.getId(), JsonUtils.pojoToJson(current), held, ContextMemory.class);
  }

  /** The id of the memory's one open conflict review task. */
  private UUID openReviewId(RestClient rest, ContextMemory memory) {
    String path =
        TASK_PATH
            + "?type=MemoryConflictReview&status=Open&fields=about&aboutEntity="
            + encode(memory.getFullyQualifiedName());
    try (Response response = rest.rawGet(path)) {
      assertEquals(200, response.getStatus());
      JsonNode tasks = JsonUtils.readTree(response.readEntity(String.class)).path("data");
      List<UUID> open =
          StreamSupport.stream(tasks.spliterator(), false)
              .filter(
                  task -> memory.getId().toString().equals(task.path("about").path("id").asText()))
              .map(task -> UUID.fromString(task.path("id").asText()))
              .toList();
      assertEquals(1, open.size(), "exactly one open review");
      return open.getFirst();
    }
  }

  private List<String> listFileIds(RestClient rest, String path) {
    try (Response response = rest.rawGet(path)) {
      assertEquals(200, response.getStatus());
      JsonNode root = JsonUtils.readTree(response.readEntity(String.class));
      List<String> ids = new ArrayList<>();
      root.get("data").forEach(node -> ids.add(node.get("id").asText()));
      return ids;
    }
  }

  // --- CRUD ---

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void testMetadataRequestsRejectAssetId(boolean createOrUpdate, TestNamespace ns) {
    RestClient rest = RestClient.admin();
    CreateContextFile request =
        new CreateContextFile().withName(ns.prefix("metadata-file")).withAssetId("stored-asset");

    try (Response response =
        createOrUpdate ? rest.rawPut(FILE_PATH, request) : rest.rawPost(FILE_PATH, request)) {
      assertEquals(400, response.getStatus());
      assertEquals(
          "File content must be assigned through the upload endpoint.",
          JsonUtils.readTree(response.readEntity(String.class)).get("message").asText());
    }
  }

  @Test
  void testCreateContextFile(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    CreateContextFile create =
        new CreateContextFile()
            .withName(ns.prefix("report-pdf"))
            .withDisplayName("Annual Report 2023")
            .withFileType(ContextFileType.PDF)
            .withFileSize(4200000)
            .withContentType("application/pdf")
            .withFileExtension("pdf")
            .withProcessingStatus(ProcessingStatus.Uploaded);

    ContextFile file = createFile(rest, create);
    assertNotNull(file.getId());
    assertEquals("Annual Report 2023", file.getDisplayName());
    assertEquals(ContextFileType.PDF, file.getFileType());
    assertEquals(4200000, file.getFileSize().intValue());
  }

  @Test
  void testCreateSpreadsheet(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    CreateContextFile create =
        new CreateContextFile()
            .withName(ns.prefix("pricing-xlsx"))
            .withDisplayName("Product Pricing")
            .withFileType(ContextFileType.Spreadsheet)
            .withFileSize(128000)
            .withContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
            .withFileExtension("xlsx")
            .withProcessingStatus(ProcessingStatus.Uploaded);

    ContextFile file = createFile(rest, create);
    assertEquals(ContextFileType.Spreadsheet, file.getFileType());
  }

  @Test
  void testGetFileById(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile created =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("get-test"))
                .withFileType(ContextFileType.CSV)
                .withProcessingStatus(ProcessingStatus.Uploaded));

    ContextFile fetched = getFile(rest, created.getId(), "");
    assertEquals(created.getId(), fetched.getId());
    assertEquals(ContextFileType.CSV, fetched.getFileType());
  }

  @Test
  void testDeleteFile(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("delete-test"))
                .withProcessingStatus(ProcessingStatus.Uploaded));

    rest.delete(FILE_PATH, file.getId());

    HttpResponseException ex =
        assertThrows(HttpResponseException.class, () -> getFile(rest, file.getId(), ""));
    assertEquals(404, ex.getStatusCode());

    try (Response deletedResponse = rest.rawGet(FILE_PATH + "/" + file.getId() + "?include=all")) {
      assertEquals(200, deletedResponse.getStatus());
      assertTrue(deletedResponse.readEntity(String.class).contains("\"deleted\":true"));
    }
  }

  @Test
  void testRestoreSoftDeletedFile(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("restore-test"))
                .withProcessingStatus(ProcessingStatus.Uploaded));

    rest.delete(FILE_PATH, file.getId());
    ContextFile restored = rest.restore(FILE_PATH, file.getId(), ContextFile.class);

    assertEquals(file.getId(), restored.getId());
    assertTrue(!Boolean.TRUE.equals(restored.getDeleted()));
    assertEquals(file.getId(), getFile(rest, file.getId(), "").getId());
  }

  @Test
  void testListFilesOrderByUpdatedAtDesc(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();

    ContextFile older =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("ordered-older"))
                .withProcessingStatus(ProcessingStatus.Uploaded));
    Thread.sleep(5);
    ContextFile newer =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("ordered-newer"))
                .withProcessingStatus(ProcessingStatus.Uploaded));

    List<String> ids = listFileIds(rest, FILE_PATH + "?limit=1000&orderBy=DESC");

    int olderIndex = ids.indexOf(older.getId().toString());
    int newerIndex = ids.indexOf(newer.getId().toString());
    assertTrue(olderIndex >= 0, "Expected ordered older file in list response");
    assertTrue(newerIndex >= 0, "Expected ordered newer file in list response");
    assertTrue(newerIndex < olderIndex, "Newer file should be listed before older file");
  }

  @Test
  void testListFilesOrderByRejectsDefaultCursor(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();

    createFile(
        rest,
        new CreateContextFile()
            .withName(ns.prefix("default-cursor-first"))
            .withProcessingStatus(ProcessingStatus.Uploaded));
    createFile(
        rest,
        new CreateContextFile()
            .withName(ns.prefix("default-cursor-second"))
            .withProcessingStatus(ProcessingStatus.Uploaded));

    try (Response response = rest.rawGet(FILE_PATH + "?limit=1")) {
      assertEquals(200, response.getStatus());
      JsonNode root = JsonUtils.readTree(response.readEntity(String.class));
      JsonNode after = root.get("paging").get("after");
      assertNotNull(after, "Default list response should include an after cursor");

      String encodedCursor = URLEncoder.encode(after.asText(), StandardCharsets.UTF_8);
      try (Response orderByResponse =
          rest.rawGet(FILE_PATH + "?limit=1&orderBy=DESC&after=" + encodedCursor)) {
        String body = orderByResponse.readEntity(String.class);
        assertEquals(
            Response.Status.BAD_REQUEST.getStatusCode(), orderByResponse.getStatus(), body);
        assertTrue(body.contains("Invalid cursor for orderBy pagination"));
      }
    }
  }

  /** Soft-deleting a folder archives its files: out of search, listed in the archive. */
  @Test
  void testSoftDeletingAFolderArchivesItsFilesAndDropsThemFromSearch(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Folder folder = createFolder(rest, new CreateFolder().withName(ns.prefix("archived-folder")));
    // Letters only: query_string reads '-' in a free-text query as NOT.
    String displayName = "ArchivedFolderChild" + UUID.randomUUID().toString().replace("-", "");
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("archived-folder-child"))
                .withDisplayName(displayName)
                .withFolder(folder.getFullyQualifiedName())
                .withProcessingStatus(ProcessingStatus.Uploaded));
    String fileId = file.getId().toString();
    awaitLiveSearchHit(rest, displayName, fileId, true);

    rest.delete(FOLDER_PATH, folder.getId());

    HttpResponseException live =
        assertThrows(HttpResponseException.class, () -> getFile(rest, file.getId(), ""));
    assertEquals(404, live.getStatusCode());
    assertTrue(
        listFileIds(rest, FILE_PATH + "?include=deleted&limit=1000").contains(fileId),
        "the archive lists a file whose folder was deleted");
    awaitLiveSearchHit(rest, displayName, fileId, false);
  }

  private void awaitLiveSearchHit(
      RestClient rest, String displayName, String fileId, boolean expected) {
    await()
        .pollInterval(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> {
              try (Response response =
                  rest.rawGet(
                      "v1/search/query?index=contextFile&deleted=false&size=100&q="
                          + encode(displayName))) {
                String body = response.readEntity(String.class);
                assertEquals(200, response.getStatus(), body);
                boolean found = false;
                for (JsonNode hit : JsonUtils.readTree(body).path("hits").path("hits")) {
                  found |= fileId.equals(hit.path("_source").path("id").asText());
                }
                assertEquals(expected, found, body);
              }
            });
  }

  @Test
  void testListArchivedFilesFilteredByUpdatedBy(TestNamespace ns) throws HttpResponseException {
    RestClient adminRest = RestClient.admin();

    ContextFile file =
        createFile(
            adminRest,
            new CreateContextFile()
                .withName(ns.prefix("archived"))
                .withProcessingStatus(ProcessingStatus.Uploaded));
    // Archiving is a soft-delete; the archiver is recorded in updatedBy (admin here, who deletes).
    adminRest.delete(FILE_PATH, file.getId());
    String archiver = getFileIncludeAll(adminRest, file.getId()).getUpdatedBy();

    // Scoped to the archiver: the archived file is returned.
    List<String> byArchiver =
        listFileIds(
            adminRest, FILE_PATH + "?include=deleted&limit=1000&updatedBy=" + encode(archiver));
    assertTrue(
        byArchiver.contains(file.getId().toString()),
        "updatedBy filter must include files archived by that user");

    // Scoped to a different user: the archived file is excluded.
    List<String> byOther =
        listFileIds(
            adminRest,
            FILE_PATH + "?include=deleted&limit=1000&updatedBy=" + encode(ns.prefix("nobody")));
    assertFalse(
        byOther.contains(file.getId().toString()),
        "updatedBy filter must exclude files archived by a different user");

    // Without the filter the archived file is still listed (proves the filter, not the delete,
    // scopes).
    List<String> unfiltered = listFileIds(adminRest, FILE_PATH + "?include=deleted&limit=1000");
    assertTrue(
        unfiltered.contains(file.getId().toString()),
        "Unfiltered archive list must still contain the archived file");
  }

  private String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private ContextFile getFileIncludeAll(RestClient rest, UUID id) {
    try (Response response = rest.rawGet(FILE_PATH + "/" + id + "?include=all")) {
      assertEquals(200, response.getStatus());
      return JsonUtils.readValue(response.readEntity(String.class), ContextFile.class);
    }
  }

  @Test
  void testHardDeleteFileIsAsync(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("perm-delete-test"))
                .withProcessingStatus(ProcessingStatus.Uploaded));

    try (Response deleteResponse =
        rest.rawDelete(FILE_PATH + "/" + file.getId() + "?hardDelete=true")) {
      assertEquals(202, deleteResponse.getStatus());
      assertTrue(deleteResponse.readEntity(String.class).contains("\"hardDelete\":true"));
    }

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              try (Response deletedResponse =
                  rest.rawGet(FILE_PATH + "/" + file.getId() + "?include=all")) {
                assertEquals(404, deletedResponse.getStatus());
              }
            });
  }

  // --- Knowledge-pill cascade ---

  @Test
  void testArchivingAFileSoftDeletesItsExtractedMemories(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("archived-pills"))
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextMemory first = createExtractedMemory(rest, ns.prefix("pill-one"), file);
    ContextMemory second = createExtractedMemory(rest, ns.prefix("pill-two"), file);
    assertEquals(2, getFile(rest, file.getId(), "memoryCount").getMemoryCount());

    rest.delete(FILE_PATH, file.getId());

    // Archived with the file rather than deleted, so restoring the file can bring them back.
    assertArchived(rest, first.getId());
    assertArchived(rest, second.getId());
  }

  @Test
  void testPermanentlyDeletingAnArchivedFileDeletesItsMemories(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("archived-then-deleted"))
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextMemory pill = createExtractedMemory(rest, ns.prefix("pill-six"), file);
    rest.delete(FILE_PATH, file.getId());
    assertArchived(rest, pill.getId());

    try (Response deleteResponse =
        rest.rawDelete(FILE_PATH + "/" + file.getId() + "?hardDelete=true")) {
      assertEquals(202, deleteResponse.getStatus());
    }

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertEquals(404, memoryStatusIncludingDeleted(rest, pill.getId())));
  }

  @Test
  void testHardDeleteFileLeavesNoMemoryTombstones(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("hard-delete-pills"))
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextMemory first = createExtractedMemory(rest, ns.prefix("pill-three"), file);
    ContextMemory second = createExtractedMemory(rest, ns.prefix("pill-four"), file);

    try (Response deleteResponse =
        rest.rawDelete(FILE_PATH + "/" + file.getId() + "?hardDelete=true")) {
      assertEquals(202, deleteResponse.getStatus());
    }

    // A hard delete runs the soft pass first. The pills it soft-deletes there must still be
    // reachable by the hard pass, or they survive as permanent invisible rows.
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              assertEquals(404, memoryStatusIncludingDeleted(rest, first.getId()));
              assertEquals(404, memoryStatusIncludingDeleted(rest, second.getId()));
            });
  }

  /**
   * Restoring the file brings back the memory its archive took, but not the ones a person deleted:
   * before the archive, after restoring it on its own, or again while it was archived.
   */
  @Test
  void testRestoringAFileKeepsTheMemoriesAPersonDeleted(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("restored-pills"))
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextMemory archived = createExtractedMemory(rest, ns.prefix("pill-archived"), file);
    ContextMemory deletedFirst = createExtractedMemory(rest, ns.prefix("pill-deleted"), file);
    ContextMemory restoredAlone = createExtractedMemory(rest, ns.prefix("pill-restored"), file);
    ContextMemory deletedAgain = createExtractedMemory(rest, ns.prefix("pill-redeleted"), file);
    rest.delete(MEMORY_PATH, deletedFirst.getId());
    rest.delete(FILE_PATH, file.getId());
    rest.restore(MEMORY_PATH, restoredAlone.getId(), ContextMemory.class);
    rest.delete(MEMORY_PATH, restoredAlone.getId());
    rest.delete(MEMORY_PATH, deletedAgain.getId());

    rest.restore(FILE_PATH, file.getId(), ContextFile.class);

    assertEquals(archived.getId(), getMemory(rest, archived.getId()).getId());
    assertArchived(rest, deletedFirst.getId());
    assertArchived(rest, restoredAlone.getId());
    assertArchived(rest, deletedAgain.getId());
    assertEquals(1, getFile(rest, file.getId(), "memoryCount").getMemoryCount());
  }

  @Test
  void testRestoringAFolderBringsBackTheMemoriesOfItsFiles(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Folder folder = createFolder(rest, new CreateFolder().withName(ns.prefix("restored-folder")));
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("pills-in-folder"))
                .withFolder(folder.getFullyQualifiedName())
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextMemory pill = createExtractedMemory(rest, ns.prefix("pill-in-folder"), file);
    rest.delete(FOLDER_PATH, folder.getId());
    assertArchived(rest, pill.getId());

    rest.restore(FOLDER_PATH, folder.getId(), Folder.class);

    assertEquals(pill.getId(), getMemory(rest, pill.getId()).getId());
    assertEquals(1, getFile(rest, file.getId(), "memoryCount").getMemoryCount());
  }

  /**
   * Archiving cancels the review of a memory held for a conflict, so resolving it is refused rather
   * than failing; restoring brings the memory back in review, with a fresh task.
   */
  @Test
  void testRestoringAFileReopensTheReviewOfItsMemoryInReview(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("reviewed-pills"))
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextMemory disputed =
        rest.create(
            MEMORY_PATH,
            new CreateContextMemory()
                .withName(ns.prefix("pill-disputed"))
                .withTitle(ns.prefix("pill-disputed"))
                .withQuestion("Who qualifies as a customer?")
                .withAnswer("Customers need at least five orders."),
            ContextMemory.class);
    ContextMemory held =
        holdForReview(
            rest, createExtractedMemory(rest, ns.prefix("pill-in-review"), file), disputed);
    UUID review = openReviewId(rest, held);
    rest.delete(FILE_PATH, file.getId());
    try (Response refused =
        rest.rawPost(
            TASK_PATH + "/" + review + "/resolve",
            new ResolveTask()
                .withTransitionId("approve")
                .withResolutionType(TaskResolutionType.Approved))) {
      assertEquals(400, refused.getStatus(), "the archive cancelled the review");
    }

    rest.restore(FILE_PATH, file.getId(), ContextFile.class);

    ContextMemory restored = getMemory(rest, held.getId());
    assertEquals(ContextMemoryStatus.DRAFT, restored.getEntityStatus());
    assertEquals(
        List.of(disputed.getId()),
        restored.getDisputes().stream().map(dispute -> dispute.getMemory().getId()).toList());
    assertNotEquals(review, openReviewId(rest, restored), "a fresh review");
  }

  // --- File in Folder ---

  @Test
  void testFileInFolder(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    Folder folder = createFolder(rest, new CreateFolder().withName(ns.prefix("docs-folder")));

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("file-in-folder"))
                .withDisplayName("Report in Folder")
                .withFileType(ContextFileType.PDF)
                .withFolder(folder.getFullyQualifiedName())
                .withProcessingStatus(ProcessingStatus.Uploaded));

    ContextFile fetched = getFile(rest, file.getId(), "folder");
    assertNotNull(fetched.getFolder());
    assertEquals(folder.getId(), fetched.getFolder().getId());

    // FQN should include folder name
    assertTrue(
        fetched.getFullyQualifiedName().contains(folder.getName()),
        "File FQN should include folder name");
  }

  @Test
  void testFileInNestedFolder(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    Folder root = createFolder(rest, new CreateFolder().withName(ns.prefix("root")));
    Folder child =
        createFolder(
            rest,
            new CreateFolder()
                .withName(ns.prefix("child"))
                .withParent(root.getFullyQualifiedName()));

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("deep-file"))
                .withFolder(child.getFullyQualifiedName())
                .withProcessingStatus(ProcessingStatus.Uploaded));

    ContextFile fetched = getFile(rest, file.getId(), "folder");
    assertTrue(
        fetched.getFullyQualifiedName().contains(root.getName()),
        "File FQN should contain root folder");
    assertTrue(
        fetched.getFullyQualifiedName().contains(child.getName()),
        "File FQN should contain child folder");
  }

  // --- Source Provenance ---

  @Test
  void testFileSourceProvenance(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    CreateContextFile create =
        new CreateContextFile()
            .withName(ns.prefix("synced-file"))
            .withFileType(ContextFileType.Document)
            .withSourceType(ContextFileSourceType.Confluence)
            .withSourceId("page-12345")
            .withSourceUrl(java.net.URI.create("https://wiki.example.com/page/12345"))
            .withProcessingStatus(ProcessingStatus.Processed);

    ContextFile file = createFile(rest, create);
    assertEquals(ContextFileSourceType.Confluence, file.getSourceType());
    assertEquals("page-12345", file.getSourceId());
  }

  // --- Processing Status Update ---

  @Test
  void testUpdateProcessingStatus(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("status-test"))
                .withFileType(ContextFileType.PDF)
                .withProcessingStatus(ProcessingStatus.Uploaded));

    assertEquals(ProcessingStatus.Uploaded, file.getProcessingStatus());

    // Patch to Processed
    String original = JsonUtils.pojoToJson(file);
    file.setProcessingStatus(ProcessingStatus.Processed);
    ContextFile updated = rest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);

    assertEquals(ProcessingStatus.Processed, updated.getProcessingStatus());
  }

  @Test
  void testDataProductsAreStored(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    DomainService domains = new DomainService(SdkClients.adminClient().getHttpClient());
    DataProductService dataProducts =
        new DataProductService(SdkClients.adminClient().getHttpClient());
    Domain domain =
        domains.create(
            new CreateDomain()
                .withName(ns.prefix("doc-domain"))
                .withDomainType(CreateDomain.DomainType.AGGREGATE)
                .withDescription("Domain of a document"));
    DataProduct dataProduct =
        dataProducts.create(
            new CreateDataProduct()
                .withName(ns.prefix("doc-dp"))
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDescription("Data product of a document"));
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("dp-test"))
                .withFileType(ContextFileType.Text)
                .withProcessingStatus(ProcessingStatus.Uploaded));

    String original = JsonUtils.pojoToJson(file);
    file.withDomains(List.of(domain.getEntityReference()))
        .withDataProducts(List.of(dataProduct.getEntityReference()));
    rest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);

    ContextFile fetched = getFile(rest, file.getId(), "domains,dataProducts");
    assertEquals(1, fetched.getDataProducts().size());
    assertEquals(dataProduct.getId(), fetched.getDataProducts().get(0).getId());
  }

  @Test
  void testRelatedEntitiesLinkAFileToAnAsset(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Table table = createTable(ns);
    ContextFile linked = createFile(rest, uploadedFile(ns.prefix("linked")));
    ContextFile unlinked = createFile(rest, uploadedFile(ns.prefix("unlinked")));
    final AISkill skill =
        rest.create(
            "v1/aiSkills",
            new CreateAISkill()
                .withName(ns.shortPrefix("linkedSkill"))
                .withInstructions("Use the linked document."),
            AISkill.class);

    String original = JsonUtils.pojoToJson(linked);
    linked.setRelatedEntities(List.of(table.getEntityReference(), skill.getEntityReference()));
    rest.patch(FILE_PATH, linked.getId(), original, linked, ContextFile.class);

    ContextFile fetched = getFile(rest, linked.getId(), "relatedEntities");
    assertEquals(
        Set.of(table.getId(), skill.getId()),
        fetched.getRelatedEntities().stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet()));
    assertTrue(fetched.getVersion() > linked.getVersion(), "a link is a versioned change");
    String byAsset = FILE_PATH + "?limit=100&relatedEntityId=" + table.getId();
    List<String> expected = List.of(linked.getId().toString());
    assertEquals(
        expected, listFileIds(rest, FILE_PATH + "?limit=100&relatedEntityId=" + skill.getId()));
    assertEquals(expected, listFileIds(rest, byAsset), "default listing");
    assertEquals(expected, listFileIds(rest, byAsset + "&orderBy=DESC"), "updatedAt listing");
    assertFalse(listFileIds(rest, byAsset).contains(unlinked.getId().toString()));
  }

  @Test
  void testAnAssetListsOnlyTheLinkedFilesTheCallerMaySee(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "o-linked");
    User reader = DriveTestUsers.createUser(ns, "r-linked");
    Table table = createTable(ns);
    ContextFile privateFile =
        createFile(
            admin,
            uploadedFile(ns.prefix("private-linked"))
                .withOwners(List.of(owner.getEntityReference())));
    String original = JsonUtils.pojoToJson(privateFile);
    privateFile
        .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE))
        .withRelatedEntities(List.of(table.getEntityReference()));
    admin.patch(FILE_PATH, privateFile.getId(), original, privateFile, ContextFile.class);

    String byAsset = FILE_PATH + "?limit=100&relatedEntityId=" + table.getId();
    RestClient readerRest = RestClient.forUser(reader.getEmail(), new String[] {});
    assertEquals(List.of(), listFileIds(readerRest, byAsset), "default listing");
    assertEquals(List.of(), listFileIds(readerRest, byAsset + "&orderBy=DESC"), "ordered listing");
    RestClient ownerRest = RestClient.forUser(owner.getEmail(), new String[] {});
    assertEquals(List.of(privateFile.getId().toString()), listFileIds(ownerRest, byAsset));
  }

  /** Layout entry of a file private to someone else, and of one carrying the tag a rule denies. */
  private static final String PRIVATE_KIND = "hid";

  private static final String TAGGED_KIND = "tag";

  /** Files of the layout the reader may not see are private to someone else. */
  private static final String CURSOR_LAYOUT = "hid hid vis hid hid hid vis vis hid hid hid vis hid";

  @Test
  void testPagingTheDocumentListingNamesOnlyFilesTheCallerMaySee(final TestNamespace ns)
      throws Exception {
    assertTrue(ListCursors.sealsCursors(), "the test server seals cursors");
    final CursorFixture fixture = cursorFixture(ns, CURSOR_LAYOUT);
    for (final String order : List.of("", "&orderBy=DESC")) {
      for (final int limit : List.of(1, 2, 3)) {
        assertCursorsNameOnlySeenFiles(fixture, order, limit);
      }
    }
  }

  @Test
  void testTheDocumentListingRefusesACursorItDidNotSeal(final TestNamespace ns) throws Exception {
    final CursorFixture fixture = cursorFixture(ns, CURSOR_LAYOUT);
    for (final String order : List.of("", "&orderBy=DESC")) {
      final JsonNode first = readListing(fixture.reader(), fixture.path() + "&limit=2" + order);
      final String plain = ListCursors.unseal(first.path("paging").path("after").asText());
      try (Response response =
          fixture
              .reader()
              .rawGet(fixture.path() + "&limit=2" + order + "&after=" + encode(plain))) {
        assertEquals(400, response.getStatus(), "a plain cursor is refused" + order);
      }
    }
  }

  @Test
  void testAnAdminPagesTheDocumentListingWithPlainCursors(final TestNamespace ns) throws Exception {
    final CursorFixture fixture = cursorFixture(ns, CURSOR_LAYOUT);
    for (final String order : List.of("", "&orderBy=DESC")) {
      final JsonNode first = readListing(RestClient.admin(), fixture.path() + "&limit=5" + order);
      final String after = first.path("paging").path("after").asText();
      assertFalse(ListCursors.isSealed(after), "an admin's cursor is not sealed" + order);
      final JsonNode second =
          readListing(
              RestClient.admin(), fixture.path() + "&limit=5" + order + "&after=" + encode(after));
      assertEquals(5, second.path("data").size(), "an admin sees every file" + order);
      assertEquals(
          Set.copyOf(fixture.allIds()),
          Set.copyOf(
              idsOf(readListing(RestClient.admin(), fixture.path() + "&limit=100" + order))));
    }
  }

  @Test
  void testADocumentListingWithNothingToSeeEndsWithNoCursor(final TestNamespace ns)
      throws Exception {
    final CursorFixture fixture = cursorFixture(ns, "hid hid hid hid hid hid");
    for (final String order : List.of("", "&orderBy=DESC")) {
      final JsonNode page = readListing(fixture.reader(), fixture.path() + "&limit=2" + order);
      assertEquals(0, page.path("data").size(), page.toString());
      assertFalse(page.path("paging").hasNonNull("after"), page.toString());
    }
  }

  @Test
  void testTheDocumentListingBoundsItsLimit(final TestNamespace ns) throws Exception {
    final CursorFixture fixture = cursorFixture(ns, "vis hid vis");
    for (final String order : List.of("", "&orderBy=DESC")) {
      try (Response response = fixture.reader().rawGet(fixture.path() + "&limit=-1" + order)) {
        assertEquals(400, response.getStatus(), "a negative limit is refused" + order);
      }
      final JsonNode none = readListing(fixture.reader(), fixture.path() + "&limit=0" + order);
      assertEquals(0, none.path("data").size(), none.toString());
    }
  }

  /** Hidden by the file's own sharing (hid), by a tag rule (tag), or readable (vis). */
  private static final String RULE_LAYOUT =
      "tag hid vis tag tag hid vis vis hid tag tag vis hid tag hid";

  @Test
  @ResourceLock(value = SharedResourceLocks.RBAC_LIST_APIS, mode = ResourceAccessMode.READ_WRITE)
  void testPagingTheDocumentListingForACallerUnderATagRuleNamesOnlyFilesItMaySee(
      final TestNamespace ns) throws Exception {
    final Runnable restoreListApis =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.LIST_APIS);
    try {
      final User restricted =
          userSeeingOnlyDocuments(ns, "TagPaging", "matchAnyTag('" + TIER_1 + "')", List.of());
      assertPagingNamesOnlySeenFiles(
          cursorFixture(ns, RULE_LAYOUT, restricted), Set.of(PRIVATE_KIND, TAGGED_KIND));
    } finally {
      restoreListApis.run();
    }
  }

  @Test
  void testPagingTheDocumentListingForABotNamesOnlyFilesItMaySee(final TestNamespace ns)
      throws Exception {
    final CursorFixture fixture =
        cursorFixture(ns, RULE_LAYOUT, DriveTestUsers.createUser(ns, "r-bot"));
    final RestClient bot =
        RestClient.forUser("ingestion-bot@open-metadata.org", new String[] {"bot"});
    assertPagingNamesOnlySeenFiles(fixture.readBy(bot), Set.of(PRIVATE_KIND));
  }

  @Test
  @ResourceLock(value = SharedResourceLocks.RBAC_LIST_APIS, mode = ResourceAccessMode.READ_WRITE)
  void testPagingTheDocumentListingForABotActingAsTheReaderNamesOnlyTheReadersFiles(
      TestNamespace ns) throws Exception {
    final Runnable restoreListApis =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.LIST_APIS);
    try {
      final User restricted =
          userSeeingOnlyDocuments(ns, "ActingAs", "matchAnyTag('" + TIER_1 + "')", List.of());
      final CursorFixture fixture = cursorFixture(ns, RULE_LAYOUT, restricted);
      final RestClient acting =
          RestClient.forToken(ImpersonatingClients.impersonatingBotToken(ns.shortPrefix()))
              .withHeader(ImpersonatingClients.IMPERSONATE_HEADER, restricted.getName());
      final CursorFixture asReader = fixture.readBy(acting);
      assertPagingNamesOnlySeenFiles(asReader, Set.of(PRIVATE_KIND, TAGGED_KIND));

      final String plain = ListCursors.unseal(pagingOf(asReader, "&limit=2", "after"));
      try (Response response = acting.rawGet(fixture.path() + "&limit=2&after=" + encode(plain))) {
        assertEquals(400, response.getStatus(), "a plain cursor is refused");
      }
    } finally {
      restoreListApis.run();
    }
  }

  @Test
  @ResourceLock(value = SharedResourceLocks.RBAC_LIST_APIS, mode = ResourceAccessMode.READ_WRITE)
  void testHistoryKeepsTheVersionsOfAFileTheCallerMayReadNowWhateverItsRules(final TestNamespace ns)
      throws Exception {
    final Runnable restoreListApis =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.LIST_APIS);
    try {
      final RestClient admin = RestClient.admin();
      final User owner = DriveTestUsers.createUser(ns, "o-history");
      final User withRules =
          userSeeingOnlyDocuments(ns, "HistoryRules", "matchAnyTag('" + TIER_1 + "')", List.of());
      final User withoutRules = DriveTestUsers.createUser(ns, "r-history");
      final ContextFile file =
          createFile(
              admin,
              uploadedFile(ns.prefix("history")).withOwners(List.of(owner.getEntityReference())));
      final long since = file.getUpdatedAt() - 1;
      final ContextFile restricted =
          shareWith(admin, file, new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
      final String restrictedJson = JsonUtils.pojoToJson(restricted);
      final ContextFile described =
          RestClient.forUser(owner.getEmail(), new String[] {})
              .patch(
                  FILE_PATH,
                  restricted.getId(),
                  restrictedJson,
                  restricted.withDescription("written while private"),
                  ContextFile.class);
      assertNotEquals(restricted.getVersion(), described.getVersion());
      shareWith(admin, described, new MemoryShareConfig().withVisibility(MemoryVisibility.ENTITY));

      final String path =
          FILE_PATH
              + "/history?limit=500&startTs="
              + since
              + "&endTs="
              + (System.currentTimeMillis() + 60_000);
      final List<String> plainVersions =
          versionsOf(
              readListing(RestClient.forUser(withoutRules.getEmail(), new String[] {}), path),
              file);
      final List<String> ruleVersions =
          versionsOf(
              readListing(RestClient.forUser(withRules.getEmail(), new String[] {}), path), file);
      assertTrue(plainVersions.contains(restricted.getVersion().toString()), plainVersions + "");
      assertEquals(plainVersions, ruleVersions, "a caller with row rules reads the same history");
    } finally {
      restoreListApis.run();
    }
  }

  private static ContextFile shareWith(
      final RestClient admin, final ContextFile file, final MemoryShareConfig share)
      throws HttpResponseException {
    final String original = JsonUtils.pojoToJson(file);
    file.withShareConfig(share);
    return admin.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);
  }

  private static List<String> versionsOf(final JsonNode history, final ContextFile file) {
    final List<String> versions = new ArrayList<>();
    history
        .path("data")
        .forEach(
            snapshot -> {
              if (file.getId().toString().equals(snapshot.path("id").asText())) {
                versions.add(snapshot.path("version").asText());
              }
            });
    return versions.stream().sorted().toList();
  }

  private static String pagingOf(
      final CursorFixture fixture, final String query, final String cursor) {
    final JsonNode page = readListing(fixture.reader(), fixture.path() + query);
    final String value = page.path("paging").path(cursor).asText(null);
    assertNotNull(value, page.toString());
    return value;
  }

  /** Cursors, refill and total of the listing in both orders, for a caller who may not see all. */
  private void assertPagingNamesOnlySeenFiles(
      final CursorFixture fixture, final Set<String> hiddenKinds) {
    assertTrue(ListCursors.sealsCursors(), "the test server seals cursors");
    final CursorFixture seen = fixture.hiding(hiddenKinds);
    for (final String order : List.of("", "&orderBy=DESC")) {
      for (final int limit : List.of(1, 2)) {
        assertCursorsNameOnlySeenFiles(seen, order, limit);
      }
      final JsonNode everything = readListing(seen.reader(), seen.path() + "&limit=100" + order);
      assertEquals(
          seen.seenIds().size(),
          everything.path("paging").path("total").asInt(),
          "the total counts only the files the caller may see" + order);
    }
  }

  private void assertCursorsNameOnlySeenFiles(
      final CursorFixture fixture, final String order, final int limit) {
    final String base = fixture.path() + "&limit=" + limit + order;
    final List<List<String>> pages = new ArrayList<>();
    final List<String> befores = new ArrayList<>();
    JsonNode page = readListing(fixture.reader(), base);
    pages.add(idsOf(page));
    befores.add(page.path("paging").path("before").asText(null));
    while (page.path("paging").hasNonNull("after")) {
      final String after = page.path("paging").path("after").asText();
      assertCursorNamesNoHiddenFile(fixture, after);
      page = readListing(fixture.reader(), base + "&after=" + encode(after));
      pages.add(idsOf(page));
      befores.add(page.path("paging").path("before").asText(null));
    }
    final int lastPage = pages.size() - (pages.getLast().isEmpty() ? 2 : 1);
    for (int i = 0; i < lastPage; i++) {
      assertEquals(limit, pages.get(i).size(), "page " + i + " is filled to the limit" + order);
    }
    final List<String> walked = pages.stream().flatMap(List::stream).toList();
    assertEquals(
        idsOf(readListing(fixture.reader(), fixture.path() + "&limit=100" + order)),
        walked,
        "paging forward by " + limit + order);
    assertEquals(Set.copyOf(fixture.seenIds()), Set.copyOf(walked));

    final int lastWithFiles = pages.size() - (pages.getLast().isEmpty() ? 2 : 1);
    for (int i = lastWithFiles; i >= 1; i--) {
      assertNotNull(befores.get(i), "page " + i + " offers the page before it" + order);
      assertCursorNamesNoHiddenFile(fixture, befores.get(i));
      page = readListing(fixture.reader(), base + "&before=" + encode(befores.get(i)));
      assertEquals(pages.get(i - 1), idsOf(page), "paging back to page " + (i - 1) + order);
    }
  }

  private static void assertCursorNamesNoHiddenFile(
      final CursorFixture fixture, final String cursor) {
    final String plain =
        new String(
            Base64.getUrlDecoder().decode(ListCursors.unseal(cursor)), StandardCharsets.UTF_8);
    for (final String hidden : fixture.hiddenNamesAndIds()) {
      assertFalse(
          plain.contains(hidden), "cursor " + plain + " stands on a file the reader cannot see");
    }
  }

  private static List<String> idsOf(final JsonNode page) {
    final List<String> ids = new ArrayList<>();
    page.path("data").forEach(node -> ids.add(node.path("id").asText()));
    return ids;
  }

  private record CursorFixture(
      RestClient reader,
      String path,
      List<String> allIds,
      List<String> seenIds,
      List<String> hiddenNamesAndIds,
      List<LayoutFile> files) {
    CursorFixture readBy(final RestClient other) {
      return new CursorFixture(other, path, allIds, seenIds, hiddenNamesAndIds, files);
    }

    /** The fixture as a caller sees it who may not read the files of these kinds. */
    CursorFixture hiding(final Set<String> kinds) {
      final List<String> seen =
          files.stream().filter(f -> !kinds.contains(f.kind())).map(LayoutFile::id).toList();
      final List<String> hidden = new ArrayList<>();
      files.stream()
          .filter(f -> kinds.contains(f.kind()))
          .forEach(
              f -> {
                hidden.add(f.id());
                hidden.add(f.name());
              });
      return new CursorFixture(reader, path, allIds, seen, hidden, files);
    }
  }

  private record LayoutFile(String id, String name, String kind) {}

  /** Files linked to one asset, in name order; {@code hid} ones are private to someone else. */
  private CursorFixture cursorFixture(final TestNamespace ns, final String layout)
      throws Exception {
    return cursorFixture(ns, layout, DriveTestUsers.createUser(ns, "r-cursor"));
  }

  /** As above; {@code tag} files carry the tag a rule can deny. */
  private CursorFixture cursorFixture(
      final TestNamespace ns, final String layout, final User reader) throws Exception {
    final RestClient admin = RestClient.admin();
    final User owner = DriveTestUsers.createUser(ns, "o-cursor");
    final Table asset = createTable(ns);
    final List<String> all = new ArrayList<>();
    final List<LayoutFile> files = new ArrayList<>();
    final String[] kinds = layout.split(" ");
    for (int i = 0; i < kinds.length; i++) {
      final boolean hid = kinds[i].equals(PRIVATE_KIND);
      final CreateContextFile request =
          uploadedFile(ns.prefix(String.format("c%02d-%s", i, kinds[i])))
              .withOwners(List.of(owner.getEntityReference()));
      if (kinds[i].equals(TAGGED_KIND)) {
        request.withTags(List.of(classificationTag(TIER_1)));
      }
      final ContextFile file = createFile(admin, request);
      final String original = JsonUtils.pojoToJson(file);
      file.withRelatedEntities(List.of(asset.getEntityReference()));
      if (hid) {
        file.withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
      }
      admin.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);
      all.add(file.getId().toString());
      files.add(new LayoutFile(file.getId().toString(), file.getName(), kinds[i]));
    }
    return new CursorFixture(
            RestClient.forUser(reader.getEmail(), new String[] {}),
            FILE_PATH + "?relatedEntityId=" + asset.getId(),
            all,
            List.of(),
            List.of(),
            files)
        .hiding(Set.of(PRIVATE_KIND));
  }

  @Test
  void testRelatedEntitiesEndpointsAddAndRemoveIdempotently(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Table table = createTable(ns);
    ContextFile file = createFile(rest, uploadedFile(ns.prefix("link-endpoints")));
    List<EntityReference> assets = List.of(table.getEntityReference());

    ContextFile added = changeLinks(HttpMethod.PUT, file.getId(), assets);
    ContextFile addedAgain = changeLinks(HttpMethod.PUT, file.getId(), assets);
    assertEquals(1, added.getRelatedEntities().size());
    assertEquals(table.getId(), added.getRelatedEntities().getFirst().getId());
    assertEquals(added.getRelatedEntities().size(), addedAgain.getRelatedEntities().size());
    assertEquals(added.getVersion(), addedAgain.getVersion(), "linking twice changes nothing");
    assertNotNull(added.getOwners(), "the response carries the list row's fields");

    ContextFile removed = changeLinks(HttpMethod.DELETE, file.getId(), assets);
    ContextFile removedAgain = changeLinks(HttpMethod.DELETE, file.getId(), assets);
    assertTrue(removed.getRelatedEntities().isEmpty());
    assertTrue(removedAgain.getRelatedEntities().isEmpty());
    assertEquals(
        removed.getVersion(), removedAgain.getVersion(), "unlinking twice changes nothing");
    assertTrue(getFile(rest, file.getId(), "relatedEntities").getRelatedEntities().isEmpty());
  }

  @Test
  void testConcurrentLinkAndUnlinkCallsKeepEveryChange(TestNamespace ns) throws Exception {
    List<Table> tables =
        List.of(createTable(ns), createTable(ns), createTable(ns), createTable(ns));
    ContextFile file = createFile(RestClient.admin(), uploadedFile(ns.prefix("concurrent-links")));
    EntityReference unlinked = tables.getFirst().getEntityReference();
    changeLinks(HttpMethod.PUT, file.getId(), List.of(unlinked));
    List<Table> linked = tables.subList(1, tables.size());
    List<Callable<ContextFile>> calls = new ArrayList<>();
    calls.add(() -> changeLinks(HttpMethod.DELETE, file.getId(), List.of(unlinked)));
    linked.forEach(
        table ->
            calls.add(
                () ->
                    changeLinks(
                        HttpMethod.PUT, file.getId(), List.of(table.getEntityReference()))));
    long since = System.currentTimeMillis();

    ExecutorService pool = Executors.newFixedThreadPool(calls.size());
    try {
      for (Future<ContextFile> call : pool.invokeAll(calls)) {
        call.get();
      }
    } finally {
      pool.shutdown();
    }

    ContextFile stored = getFile(RestClient.admin(), file.getId(), "relatedEntities");
    assertEquals(
        linked.stream().map(Table::getId).collect(Collectors.toSet()),
        Set.copyOf(linkedIds(stored)),
        "no call may drop or bring back another call's link");
    assertEquals(file.getVersion(), stored.getVersion(), "a link is not a new version");
    assertEquals(
        calls.size(),
        ChangeEventLog.awaitUpdateAuthors(
                Entity.CONTEXT_FILE,
                file.getId(),
                ContextFileRepository.FIELD_RELATED_ENTITIES,
                since,
                calls.size())
            .size(),
        "every link and unlink is still recorded as a change event");
  }

  @Test
  void testRelatedEntitiesRejectAUser(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    User user = DriveTestUsers.createUser(ns, "not-an-asset");
    ContextFile file = createFile(rest, uploadedFile(ns.prefix("user-link")));
    String original = JsonUtils.pojoToJson(file);
    file.setRelatedEntities(List.of(user.getEntityReference()));

    HttpResponseException patched =
        assertThrows(
            HttpResponseException.class,
            () -> rest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class));
    assertEquals(400, patched.getStatusCode());
    try (Response linked =
        rest.rawPut(
            FILE_PATH + "/" + file.getId() + "/relatedEntities",
            List.of(user.getEntityReference()))) {
      assertEquals(400, linked.getStatus());
    }
  }

  @Test
  void testRelatedEntitiesEndpointsNeedEditAllOnTheFile(TestNamespace ns) throws Exception {
    Table table = createTable(ns);
    ContextFile file = createFile(RestClient.admin(), uploadedFile(ns.prefix("link-forbidden")));
    User viewer = DriveTestUsers.createUser(ns, "link-viewer");
    OpenMetadataClient viewerClient = userClient(viewer);
    List<EntityReference> assets = List.of(table.getEntityReference());

    assertThrows(
        ForbiddenException.class,
        () -> changeLinks(viewerClient, HttpMethod.PUT, file.getId(), assets));
    assertThrows(
        ForbiddenException.class,
        () -> changeLinks(viewerClient, HttpMethod.DELETE, file.getId(), assets));
    assertTrue(
        getFile(RestClient.admin(), file.getId(), "relatedEntities")
            .getRelatedEntities()
            .isEmpty());
  }

  @Test
  void testALinkToAnAssetTheCallerMayNotViewIsHiddenAndKept(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    User editor = userHidingUnownedTables(ns);
    Table hidden = createTable(ns);
    Table shown = createTable(ns);
    SdkClients.adminClient().tables().patch(shown.getId(), ownedBy(editor));
    ContextFile file =
        createFile(
            admin,
            uploadedFile(ns.prefix("hidden-link"))
                .withOwners(List.of(editor.getEntityReference())));
    changeLinks(HttpMethod.PUT, file.getId(), List.of(hidden.getEntityReference()));
    RestClient editorRest = RestClient.forUser(editor.getEmail(), new String[] {});
    OpenMetadataClient editorClient = userClient(editor);

    assertEquals(List.of(), linkedIds(getFile(editorRest, file.getId(), "relatedEntities")));
    JsonNode listed =
        readListing(
            editorRest,
            FILE_PATH + "?limit=100&fields=relatedEntities&relatedEntityId=" + hidden.getId());
    assertEquals(1, listed.get("data").size(), "the file itself stays visible");
    assertFalse(listed.get("data").get(0).toString().contains(hidden.getId().toString()));

    ContextFile linked =
        changeLinks(
            editorClient, HttpMethod.PUT, file.getId(), List.of(shown.getEntityReference()));
    assertEquals(List.of(shown.getId()), linkedIds(linked));
    assertEquals(
        Set.of(hidden.getId(), shown.getId()),
        Set.copyOf(linkedIds(getFile(admin, file.getId(), "relatedEntities"))));

    ContextFile unlinked =
        changeLinks(
            editorClient, HttpMethod.DELETE, file.getId(), List.of(shown.getEntityReference()));
    assertEquals(List.of(), linkedIds(unlinked));
    assertEquals(
        List.of(hidden.getId()), linkedIds(getFile(admin, file.getId(), "relatedEntities")));
  }

  // Row-scoped listings apply only while list API enforcement is on
  // (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
  @Test
  @ResourceLock(value = SharedResourceLocks.RBAC_LIST_APIS, mode = ResourceAccessMode.READ_WRITE)
  void testAnOwnerRuleLeavesOnlyOwnedDocumentsInEveryListing(TestNamespace ns) throws Exception {
    Runnable restoreListApis =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.LIST_APIS);
    try {
      RestClient admin = RestClient.admin();
      User reader = userSeeingOnlyDocuments(ns, "OwnedDocs", "!isOwner()", List.of());
      Table asset = createTable(ns);
      ContextFile owned =
          createFile(
              admin,
              uploadedFile(ns.prefix("owned-doc"))
                  .withOwners(List.of(reader.getEntityReference())));
      ContextFile unowned = createFile(admin, uploadedFile(ns.prefix("unowned-doc")));
      changeLinks(HttpMethod.PUT, owned.getId(), List.of(asset.getEntityReference()));
      changeLinks(HttpMethod.PUT, unowned.getId(), List.of(asset.getEntityReference()));
      RestClient readerRest = RestClient.forUser(reader.getEmail(), new String[] {});
      String linkedToAsset = FILE_PATH + "?limit=100&relatedEntityId=" + asset.getId();

      assertEquals(Set.of(owned.getId()), listedIds(readListing(readerRest, linkedToAsset)));
      assertEquals(
          Set.of(owned.getId()),
          listedIds(readListing(readerRest, linkedToAsset + "&orderBy=DESC")),
          "the ordered listing the Documents page and an asset page read is scoped the same way");
      assertEquals(200, statusOf(readerRest, FILE_PATH + "/" + owned.getId()));
      assertEquals(403, statusOf(readerRest, FILE_PATH + "/" + unowned.getId()));
    } finally {
      restoreListApis.run();
    }
  }

  // Row-scoped listings apply only while list API enforcement is on
  // (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface).
  @Test
  @ResourceLock(value = SharedResourceLocks.RBAC_LIST_APIS, mode = ResourceAccessMode.READ_WRITE)
  void testADomainRuleLeavesOnlyDocumentsInTheCallersDomain(TestNamespace ns) throws Exception {
    Runnable restoreListApis =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.LIST_APIS);
    try {
      RestClient admin = RestClient.admin();
      DomainService domains = new DomainService(SdkClients.adminClient().getHttpClient());
      Domain mine = domains.create(aggregateDomain(ns.prefix("my-domain")));
      Domain other = domains.create(aggregateDomain(ns.prefix("other-domain")));
      User reader =
          userSeeingOnlyDocuments(
              ns, "DomainDocs", "!hasDomain()", List.of(mine.getFullyQualifiedName()));
      Table asset = createTable(ns);
      ContextFile inMine =
          createFile(
              admin,
              uploadedFile(ns.prefix("mine-doc"))
                  .withDomains(List.of(mine.getFullyQualifiedName())));
      ContextFile inOther =
          createFile(
              admin,
              uploadedFile(ns.prefix("other-doc"))
                  .withDomains(List.of(other.getFullyQualifiedName())));
      for (ContextFile file : List.of(inMine, inOther)) {
        changeLinks(HttpMethod.PUT, file.getId(), List.of(asset.getEntityReference()));
      }
      RestClient readerRest = RestClient.forUser(reader.getEmail(), new String[] {});

      assertEquals(
          Set.of(inMine.getId()),
          listedIds(
              readListing(
                  readerRest,
                  FILE_PATH + "?limit=100&orderBy=DESC&relatedEntityId=" + asset.getId())));
      assertEquals(403, statusOf(readerRest, FILE_PATH + "/" + inOther.getId()));
    } finally {
      restoreListApis.run();
    }
  }

  @Test
  void testRelatedEntitiesRejectKnowledgeEntities(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    ContextFile file = createFile(rest, uploadedFile(ns.prefix("knowledge-link")));
    Folder folder = createFolder(rest, new CreateFolder().withName(ns.prefix("not-an-asset")));
    ContextMemory memory = createExtractedMemory(rest, ns.prefix("not-an-asset-memory"), file);
    EntityReference article = new EntityReference().withId(UUID.randomUUID()).withType("page");

    for (EntityReference knowledge :
        List.of(folder.getEntityReference(), memory.getEntityReference(), article)) {
      InvalidRequestException refused =
          assertThrows(
              InvalidRequestException.class,
              () -> changeLinks(HttpMethod.PUT, file.getId(), List.of(knowledge)));
      assertTrue(
          refused.getMessage().contains("can only be data assets, not " + knowledge.getType()),
          refused.getMessage());
    }
  }

  @Test
  void testRelatedEntitiesRefuseAnAssetThatDoesNotExist(TestNamespace ns)
      throws HttpResponseException {
    RestClient rest = RestClient.admin();
    ContextFile file = createFile(rest, uploadedFile(ns.prefix("missing-link")));
    EntityReference missing =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);

    ApiException linked =
        assertThrows(
            ApiException.class, () -> changeLinks(HttpMethod.PUT, file.getId(), List.of(missing)));
    assertEquals(404, linked.getStatusCode());
    String original = JsonUtils.pojoToJson(file);
    file.setRelatedEntities(List.of(missing));
    HttpResponseException patched =
        assertThrows(
            HttpResponseException.class,
            () -> rest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class));
    assertEquals(404, patched.getStatusCode());
    ContextFile unlinked = changeLinks(HttpMethod.DELETE, file.getId(), List.of(missing));
    assertTrue(unlinked.getRelatedEntities().isEmpty(), "unlinking an unknown asset is a no-op");
  }

  @Test
  void testTheSearchDocumentNeverNamesTheLinkedAssets(TestNamespace ns)
      throws HttpResponseException {
    Table table = createTable(ns);
    ContextFile file = createFile(RestClient.admin(), uploadedFile(ns.prefix("search-link")));

    ContextFile linked =
        changeLinks(HttpMethod.PUT, file.getId(), List.of(table.getEntityReference()));

    JsonNode doc =
        SearchDocs.awaitDoc(
            "context_file_search_index",
            file.getId(),
            indexed -> indexed.path("version").asDouble() == linked.getVersion());
    assertFalse(doc.has("relatedEntities"));
  }

  @Test
  void testLinkingKeepsTheSearchDocumentsGovernanceFields(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "doc-owner");
    Domain domain =
        new DomainService(SdkClients.adminClient().getHttpClient())
            .create(aggregateDomain(ns.prefix("indexed-domain")));
    DataProduct dataProduct =
        new DataProductService(SdkClients.adminClient().getHttpClient())
            .create(
                new CreateDataProduct()
                    .withName(ns.prefix("indexed-dp"))
                    .withDomains(List.of(domain.getFullyQualifiedName()))
                    .withDescription("Data product of an indexed document"));
    ContextFile file =
        createFile(
            rest,
            uploadedFile(ns.prefix("indexed-link"))
                .withOwners(List.of(owner.getEntityReference()))
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withTags(List.of(classificationTag("PII.Sensitive"), classificationTag(TIER_1))));
    String original = JsonUtils.pojoToJson(file);
    file.withDataProducts(List.of(dataProduct.getEntityReference()));
    rest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);
    EntityReference table = createTable(ns).getEntityReference();
    GovernedDoc governed = new GovernedDoc(owner.getId(), domain.getId(), dataProduct.getId());
    SearchDocs.awaitDoc(FILE_INDEX, file.getId(), governed::isIndexed);

    changeLinks(HttpMethod.PUT, file.getId(), List.of(table));
    governed.assertKeptAfter("linked", file.getId());
    changeLinks(HttpMethod.DELETE, file.getId(), List.of(table));
    governed.assertKeptAfter("unlinked", file.getId());
  }

  /** What a document's search doc must keep: its owner, domain, data product, tag and tier. */
  private record GovernedDoc(UUID ownerId, UUID domainId, UUID dataProductId) {
    boolean isIndexed(JsonNode doc) {
      return !SearchDocs.refOf(doc.path("owners"), ownerId).isMissingNode()
          && !SearchDocs.refOf(doc.path("domains"), domainId).isMissingNode()
          && !SearchDocs.refOf(doc.path("dataProducts"), dataProductId).isMissingNode()
          && SearchDocs.tagFqns(doc).contains("PII.Sensitive")
          && TIER_1.equals(doc.path("tier").path("tagFQN").asText());
    }

    /**
     * Search indexing runs on the request thread once the write commits, so the document read after
     * the call returns is the one that call wrote. A later edit is no marker: a versioned write
     * rebuilds the whole document from a fully loaded entity and would put the fields back.
     */
    void assertKeptAfter(String change, UUID fileId) {
      JsonNode doc = SearchDocs.awaitDoc(FILE_INDEX, fileId, written -> true);
      assertTrue(isIndexed(doc), "the " + change + " document lost a governance field: " + doc);
    }
  }

  private static TagLabel classificationTag(String tagFqn) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL);
  }

  private static List<UUID> linkedIds(ContextFile file) {
    return listOrEmpty(file.getRelatedEntities()).stream().map(EntityReference::getId).toList();
  }

  private static JsonNode readListing(RestClient rest, String path) {
    try (Response response = rest.rawGet(path)) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      return JsonUtils.readTree(body);
    }
  }

  private static OpenMetadataClient userClient(User user) {
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  /** A user denied every document the rule's condition refuses, as a row-level policy would. */
  private static User userSeeingOnlyDocuments(
      TestNamespace ns, String label, String denyCondition, List<String> domains) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix(label))
                    .withDescription("Denies the documents " + denyCondition + " refuses")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName(label + "Rule")
                                .withResources(List.of(Entity.CONTEXT_FILE))
                                .withOperations(
                                    List.of(
                                        MetadataOperation.VIEW_ALL,
                                        MetadataOperation.VIEW_BASIC,
                                        MetadataOperation.EDIT_ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition(denyCondition))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix(label + "Role"))
                    .withDescription("Role scoping documents by " + denyCondition)
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String name = ("cf" + ns.uniqueShortId()).replaceAll("[^a-zA-Z0-9]", "").toLowerCase();
    return admin
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@test.openmetadata.org")
                .withRoles(List.of(role.getId()))
                .withDomains(domains));
  }

  private static CreateDomain aggregateDomain(String name) {
    return new CreateDomain()
        .withName(name)
        .withDomainType(CreateDomain.DomainType.AGGREGATE)
        .withDescription("Domain " + name);
  }

  private static Set<UUID> listedIds(JsonNode listing) {
    return StreamSupport.stream(listing.get("data").spliterator(), false)
        .map(row -> UUID.fromString(row.get("id").asText()))
        .collect(Collectors.toSet());
  }

  private static int statusOf(RestClient rest, String path) {
    try (Response response = rest.rawGet(path)) {
      return response.getStatus();
    }
  }

  /** A user who may not view a table it does not own, as a domain-only policy would hide it. */
  private static User userHidingUnownedTables(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("HideUnownedTables"))
                    .withDescription("Hides the tables the user does not own")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("hideUnownedTables")
                                .withResources(List.of(Entity.TABLE))
                                .withOperations(List.of(MetadataOperation.VIEW_ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("!isOwner()"))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix("HideUnownedTablesRole"))
                    .withDescription("Role hiding the tables the user does not own")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String name = ("cf" + ns.uniqueShortId()).replaceAll("[^a-zA-Z0-9]", "").toLowerCase();
    return admin
        .users()
        .create(
            new CreateUser()
                .withName(name)
                .withEmail(name + "@test.openmetadata.org")
                .withRoles(List.of(role.getId())));
  }

  private static JsonNode ownedBy(User user) {
    return JsonUtils.valueToTree(
        List.of(
            Map.of(
                "op",
                "add",
                "path",
                "/owners",
                "value",
                List.of(Map.of("id", user.getId().toString(), "type", Entity.USER)))));
  }

  /** A table to link, under short names: ShortStackFactory takes the other TestNamespace. */
  private static Table createTable(TestNamespace ns) {
    String tag = ns.uniqueShortId();
    DatabaseService service =
        DatabaseServices.builder()
            .name("svc_" + tag)
            .connection(
                DatabaseServices.postgresConnection()
                    .hostPort("localhost:5432")
                    .username("test")
                    .build())
            .create();
    Database database =
        Databases.create().name("db_" + tag).in(service.getFullyQualifiedName()).execute();
    DatabaseSchema schema =
        DatabaseSchemas.create().name("sch_" + tag).in(database.getFullyQualifiedName()).execute();
    return Tables.create()
        .name("tbl_" + tag)
        .inSchema(schema.getFullyQualifiedName())
        .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.STRING)))
        .execute();
  }

  private static CreateContextFile uploadedFile(String name) {
    return new CreateContextFile().withName(name).withProcessingStatus(ProcessingStatus.Uploaded);
  }

  private static ContextFile changeLinks(
      HttpMethod method, UUID fileId, List<EntityReference> assets) {
    return changeLinks(SdkClients.adminClient(), method, fileId, assets);
  }

  private static ContextFile changeLinks(
      OpenMetadataClient client, HttpMethod method, UUID fileId, List<EntityReference> assets) {
    return client
        .getHttpClient()
        .execute(
            method, "/" + FILE_PATH + "/" + fileId + "/relatedEntities", assets, ContextFile.class);
  }

  @Test
  void testSharingChangeIsStored(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("sharing-test"))
                .withProcessingStatus(ProcessingStatus.Uploaded));

    String original = JsonUtils.pojoToJson(file);
    file.setShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
    rest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);

    ContextFile stored = getFile(rest, file.getId(), "");
    assertNotNull(stored.getShareConfig(), "A sharing change must survive a re-read");
    assertEquals(MemoryVisibility.PRIVATE, stored.getShareConfig().getVisibility());
  }

  @Test
  void testListingCountsOnlyFilesTheCallerMaySee(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "o-list");
    User reader = DriveTestUsers.createUser(ns, "r-list");
    Folder folder = createFolder(admin, new CreateFolder().withName(ns.prefix("listing-total")));
    ContextFile orgWide = createFile(admin, ownedFileIn(folder, ns.prefix("a-org-wide"), owner));
    ContextFile privateFile = createFile(admin, ownedFileIn(folder, ns.prefix("b-private"), owner));
    String original = JsonUtils.pojoToJson(privateFile);
    privateFile.setShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
    privateFile.setExtractedText("Extracted text the counts never read");
    admin.patch(FILE_PATH, privateFile.getId(), original, privateFile, ContextFile.class);
    assertEquals(
        privateFile.getExtractedText(), getFile(admin, privateFile.getId(), "").getExtractedText());
    RestClient readerRest = RestClient.forUser(reader.getEmail(), new String[] {});

    // One file per page: every page reports the same total, including the page that hides nothing
    // itself, and so does a count-only read.
    List<String> listed = new ArrayList<>();
    String after = null;
    for (int page = 0; page < 2; page++) {
      JsonNode onePerPage = listFiles(readerRest, folder.getId(), 1, after);
      assertEquals(1, onePerPage.get("paging").get("total").asInt(), "total on page " + page);
      onePerPage.get("data").forEach(node -> listed.add(node.get("id").asText()));
      after = onePerPage.get("paging").path("after").asText(null);
    }
    assertEquals(List.of(orgWide.getId().toString()), listed);
    assertEquals(
        1, listFiles(readerRest, folder.getId(), 0, null).get("paging").get("total").asInt());
    assertEquals(1, folderChildrenCount(readerRest, folder.getId()), "folder badge");

    RestClient ownerRest = RestClient.forUser(owner.getEmail(), new String[] {});
    assertEquals(
        2, listFiles(ownerRest, folder.getId(), 1, null).get("paging").get("total").asInt());
    assertEquals(2, folderChildrenCount(ownerRest, folder.getId()), "owner's folder badge");
  }

  @Test
  void testCountsAgreeWithTheListingForEverySharing(TestNamespace ns) throws Exception {
    RestClient admin = RestClient.admin();
    Team team =
        SdkClients.adminClient()
            .teams()
            .create(
                new CreateTeam()
                    .withName(ns.prefix("share-team"))
                    .withTeamType(CreateTeam.TeamType.GROUP));
    User owner = DriveTestUsers.createUser(ns, "o-share");
    User teamMember = DriveTestUsers.createUser(ns, "t-share", List.of(team.getId()));
    User named = DriveTestUsers.createUser(ns, "n-share");
    User stranger = DriveTestUsers.createUser(ns, "s-share");
    Folder parent = createFolder(admin, new CreateFolder().withName(ns.prefix("sharing-parent")));
    Folder folder =
        createFolder(
            admin,
            new CreateFolder()
                .withName(ns.prefix("sharing-counts"))
                .withParent(parent.getFullyQualifiedName()));
    sharedFileIn(admin, folder, ns.prefix("a-unset"), owner, null);
    sharedFileIn(
        admin,
        folder,
        ns.prefix("b-entity"),
        owner,
        new MemoryShareConfig().withVisibility(MemoryVisibility.ENTITY));
    sharedFileIn(
        admin,
        folder,
        ns.prefix("c-private"),
        owner,
        new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
    sharedFileIn(admin, folder, ns.prefix("d-team"), owner, sharedWith(team.getEntityReference()));
    sharedFileIn(
        admin, folder, ns.prefix("e-named"), owner, sharedWith(named.getEntityReference()));

    Map<User, Integer> expected = Map.of(owner, 5, teamMember, 3, named, 3, stranger, 2);
    for (Map.Entry<User, Integer> entry : expected.entrySet()) {
      RestClient rest = RestClient.forUser(entry.getKey().getEmail(), new String[] {});
      int visible = entry.getValue();
      String who = entry.getKey().getName();
      assertEquals(visible, listFiles(rest, folder.getId(), 100, null).get("data").size(), who);
      assertEquals(
          visible,
          listFiles(rest, folder.getId(), 1, null).get("paging").get("total").asInt(),
          who + " total");
      assertEquals(visible, folderChildrenCount(rest, folder.getId()), who + " folder badge");
      assertEquals(visible, subfolderChildrenCount(rest, parent.getId()), who + " in contents");
    }
  }

  private void sharedFileIn(
      RestClient admin, Folder folder, String name, User owner, MemoryShareConfig share)
      throws Exception {
    ContextFile file = createFile(admin, ownedFileIn(folder, name, owner));
    if (share != null) {
      String original = JsonUtils.pojoToJson(file);
      file.setShareConfig(share);
      admin.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);
    }
  }

  private static MemoryShareConfig sharedWith(EntityReference principal) {
    return new MemoryShareConfig()
        .withVisibility(MemoryVisibility.SHARED)
        .withSharedWith(List.of(new MemorySharedPrincipal().withPrincipal(principal)));
  }

  private static int folderChildrenCount(RestClient rest, UUID folderId) {
    try (Response response = rest.rawGet(FOLDER_PATH + "/" + folderId + "?fields=childrenCount")) {
      assertEquals(200, response.getStatus());
      return JsonUtils.readTree(response.readEntity(String.class)).get("childrenCount").asInt();
    }
  }

  /** The {@code childrenCount} of the only subfolder in a folder's contents. */
  private static int subfolderChildrenCount(RestClient rest, UUID parentId) {
    try (Response response = rest.rawGet(FOLDER_PATH + "/" + parentId + "/contents")) {
      assertEquals(200, response.getStatus());
      JsonNode contents = JsonUtils.readTree(response.readEntity(String.class));
      return contents.get("folders").get(0).get("childrenCount").asInt();
    }
  }

  private static CreateContextFile ownedFileIn(Folder folder, String name, User owner) {
    return new CreateContextFile()
        .withName(name)
        .withFolder(folder.getFullyQualifiedName())
        .withOwners(List.of(owner.getEntityReference()))
        .withProcessingStatus(ProcessingStatus.Uploaded);
  }

  private static JsonNode listFiles(RestClient rest, UUID folderId, int limit, String after) {
    String page = after == null ? "" : "&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8);
    try (Response response =
        rest.rawGet(FILE_PATH + "?folderId=" + folderId + "&limit=" + limit + page)) {
      assertEquals(200, response.getStatus());
      return JsonUtils.readTree(response.readEntity(String.class));
    }
  }

  @Test
  void testProcessingUpdateKeepsConsolidatedMetadataEdits(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();
    ContextFile file =
        createFile(rest, new CreateContextFile().withName(ns.prefix("processing-edit")));
    ContextFileRepository repository =
        (ContextFileRepository) Entity.getEntityRepository(Entity.CONTEXT_FILE);
    try {
      ContextFile analyzing =
          JsonUtils.deepCopy(file, ContextFile.class)
              .withProcessingStatus(ProcessingStatus.Analyzing);
      repository.updateIfCurrent(null, file, analyzing, Entity.ADMIN_USER_NAME);
      ContextFile snapshot =
          repository.get(null, file.getId(), repository.getFields(""), Include.NON_DELETED, false);
      ContextFile edited =
          rest.patch(
              FILE_PATH,
              file.getId(),
              JsonUtils.pojoToJson(snapshot),
              JsonUtils.deepCopy(snapshot, ContextFile.class)
                  .withDescription("Current description")
                  .withShareConfig(
                      new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE)),
              ContextFile.class);
      assertEquals(snapshot.getVersion(), edited.getVersion());
      ContextFile result =
          JsonUtils.deepCopy(snapshot, ContextFile.class)
              .withProcessingStatus(ProcessingStatus.Processed)
              .withExtractedText("Extracted text");

      assertThrows(
          PreconditionFailedException.class,
          () -> repository.updateIfCurrent(null, snapshot, result, Entity.ADMIN_USER_NAME));

      RequestEntityCache.invalidate(Entity.CONTEXT_FILE, file.getId(), null);
      ContextFile current =
          repository.get(null, file.getId(), repository.getFields(""), Include.NON_DELETED, false);
      repository.updateIfCurrent(
          null,
          current,
          JsonUtils.deepCopy(current, ContextFile.class)
              .withProcessingStatus(ProcessingStatus.Processed)
              .withExtractedText("Extracted text"),
          Entity.ADMIN_USER_NAME);
      ContextFile stored = getFile(rest, file.getId(), "");
      assertEquals("Current description", stored.getDescription());
      assertEquals(MemoryVisibility.PRIVATE, stored.getShareConfig().getVisibility());
      assertEquals("Extracted text", stored.getExtractedText());
      assertEquals(ProcessingStatus.Processed, stored.getProcessingStatus());
      User readerUser = DriveTestUsers.createUser(ns, "processing-reader");
      RestClient reader = RestClient.forUser(readerUser.getEmail(), new String[] {});
      try (Response response = reader.rawGet(FILE_PATH + "/" + file.getId());
          Response download = reader.rawGet(FILE_PATH + "/" + file.getId() + "/download")) {
        assertEquals(403, response.getStatus());
        assertEquals(403, download.getStatus());
      }
    } finally {
      RequestEntityCache.clear();
    }
  }

  // --- Permissions ---

  @Test
  void testUnprivilegedUserCannotDeleteFile(TestNamespace ns) throws HttpResponseException {
    RestClient adminRest = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "file-owner");

    ContextFile file =
        createFile(
            adminRest,
            new CreateContextFile()
                .withName(ns.prefix("perm-delete"))
                .withFileType(ContextFileType.PDF)
                .withProcessingStatus(ProcessingStatus.Uploaded)
                .withOwners(List.of(owner.getEntityReference())));

    RestClient consumerRest = RestClient.forUser("test@open-metadata.org", new String[] {});

    HttpResponseException ex =
        assertThrows(
            HttpResponseException.class, () -> consumerRest.hardDelete(FILE_PATH, file.getId()));

    assertTrue(
        ex.getStatusCode() == 403 || ex.getStatusCode() == 401,
        "Expected 403/401, got " + ex.getStatusCode());
  }

  @Test
  void testUnprivilegedUserCannotUpdateOthersFile(TestNamespace ns) throws HttpResponseException {
    RestClient adminRest = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "file-editor");

    ContextFile file =
        createFile(
            adminRest,
            new CreateContextFile()
                .withName(ns.prefix("perm-update"))
                .withDisplayName("Admin's File")
                .withFileType(ContextFileType.PDF)
                .withProcessingStatus(ProcessingStatus.Uploaded)
                .withOwners(List.of(owner.getEntityReference())));

    RestClient consumerRest = RestClient.forUser("test@open-metadata.org", new String[] {});

    String original = JsonUtils.pojoToJson(file);
    file.setDisplayName("Hacked");

    HttpResponseException ex =
        assertThrows(
            HttpResponseException.class,
            () -> consumerRest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class));

    assertTrue(
        ex.getStatusCode() == 403 || ex.getStatusCode() == 401,
        "Expected 403/401, got " + ex.getStatusCode());
  }

  @Test
  void testOwnerCanUpdateOwnFile(TestNamespace ns) throws HttpResponseException {
    RestClient adminRest = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "file-self-owner");

    ContextFile file =
        createFile(
            adminRest,
            new CreateContextFile()
                .withName(ns.prefix("owner-update"))
                .withDisplayName("Owner's File")
                .withFileType(ContextFileType.PDF)
                .withProcessingStatus(ProcessingStatus.Uploaded)
                .withOwners(List.of(owner.getEntityReference())));

    // The explicit owner should be able to update the file.
    RestClient ownerRest = RestClient.forUser(owner.getEmail(), new String[] {});

    String original = JsonUtils.pojoToJson(file);
    file.setDisplayName("Updated by Owner");

    ContextFile updated =
        ownerRest.patch(FILE_PATH, file.getId(), original, file, ContextFile.class);
    assertEquals("Updated by Owner", updated.getDisplayName());
  }

  // --- Search ---

  // --- Move ---

  private ContextFile moveFile(RestClient rest, UUID id, EntityReference newFolder)
      throws HttpResponseException {
    MoveContextFileRequest body = new MoveContextFileRequest().withFolder(newFolder);
    try (Response response = rest.rawPut(FILE_PATH + "/" + id + "/move", body)) {
      if (response.getStatus() >= 400) {
        throw new HttpResponseException(response.getStatus(), response.readEntity(String.class));
      }
      return JsonUtils.readValue(response.readEntity(String.class), ContextFile.class);
    }
  }

  @Test
  void testMoveFileBetweenFolders(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Folder folderA = createFolder(rest, new CreateFolder().withName(ns.prefix("folder-a")));
    Folder folderB = createFolder(rest, new CreateFolder().withName(ns.prefix("folder-b")));

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("move-between"))
                .withFileType(ContextFileType.PDF)
                .withFolder(folderA.getFullyQualifiedName())
                .withProcessingStatus(ProcessingStatus.Uploaded));
    assertEquals(folderA.getId(), file.getFolder().getId());

    ContextFile moved = moveFile(rest, file.getId(), folderB.getEntityReference());

    assertEquals(folderB.getId(), moved.getFolder().getId());
    assertTrue(
        moved.getFullyQualifiedName().contains(folderB.getName()),
        "Moved file FQN should reflect new folder, got " + moved.getFullyQualifiedName());

    ContextFile reloaded = getFile(rest, file.getId(), "folder");
    assertEquals(folderB.getId(), reloaded.getFolder().getId());
  }

  @Test
  void testMoveFileToRoot(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Folder folder = createFolder(rest, new CreateFolder().withName(ns.prefix("folder-root-test")));

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("move-to-root"))
                .withFileType(ContextFileType.PDF)
                .withFolder(folder.getFullyQualifiedName())
                .withProcessingStatus(ProcessingStatus.Uploaded));

    ContextFile moved = moveFile(rest, file.getId(), null);

    assertNull(moved.getFolder(), "File moved to root should have no folder reference");
    assertEquals(
        file.getName(), moved.getFullyQualifiedName(), "Root-level FQN should equal the file name");
  }

  @Test
  void testMoveFileNonExistentFolder(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("move-bad-folder"))
                .withFileType(ContextFileType.PDF)
                .withProcessingStatus(ProcessingStatus.Uploaded));

    EntityReference bogus = new EntityReference().withId(UUID.randomUUID()).withType("folder");

    HttpResponseException ex =
        assertThrows(HttpResponseException.class, () -> moveFile(rest, file.getId(), bogus));
    assertEquals(404, ex.getStatusCode());
  }

  @Test
  void testCreateSameNameAsArchivedFileReturnsActionableError(TestNamespace ns)
      throws HttpResponseException {
    // A deleted file is archived (soft-deleted) and keeps its name reserved so it stays
    // restorable. Re-adding a same-name file to the same folder must fail with an actionable
    // message pointing to the Archive, not the generic DB "Entity already exists" 409. Enforced
    // at the create chokepoint, so it holds for the direct create path too (not just upload/move).
    RestClient rest = RestClient.admin();
    Folder folder = createFolder(rest, new CreateFolder().withName(ns.prefix("archive-folder")));
    String sharedName = ns.prefix("report");

    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(sharedName)
                .withFileType(ContextFileType.PDF)
                .withFolder(folder.getFullyQualifiedName())
                .withProcessingStatus(ProcessingStatus.Uploaded));
    rest.delete(FILE_PATH, file.getId()); // soft-delete -> archived, name still reserved

    CreateContextFile duplicate =
        new CreateContextFile()
            .withName(sharedName)
            .withFileType(ContextFileType.PDF)
            .withFolder(folder.getFullyQualifiedName())
            .withProcessingStatus(ProcessingStatus.Uploaded);
    HttpResponseException ex =
        assertThrows(HttpResponseException.class, () -> createFile(rest, duplicate));
    assertEquals(400, ex.getStatusCode());
    assertTrue(
        ex.getMessage().contains("in the Archive"),
        "Expected an actionable Archive message, got: " + ex.getMessage());
  }

  @Test
  void testMoveFilePermissions(TestNamespace ns) throws HttpResponseException {
    RestClient adminRest = RestClient.admin();
    User owner = DriveTestUsers.createUser(ns, "file-mover");

    Folder folderA = createFolder(adminRest, new CreateFolder().withName(ns.prefix("perm-a")));
    Folder folderB = createFolder(adminRest, new CreateFolder().withName(ns.prefix("perm-b")));

    ContextFile file =
        createFile(
            adminRest,
            new CreateContextFile()
                .withName(ns.prefix("perm-move"))
                .withFileType(ContextFileType.PDF)
                .withFolder(folderA.getFullyQualifiedName())
                .withOwners(List.of(owner.getEntityReference()))
                .withProcessingStatus(ProcessingStatus.Uploaded));

    RestClient consumerRest = RestClient.forUser("test@open-metadata.org", new String[] {});

    HttpResponseException ex =
        assertThrows(
            HttpResponseException.class,
            () -> moveFile(consumerRest, file.getId(), folderB.getEntityReference()));
    assertTrue(
        ex.getStatusCode() == 403 || ex.getStatusCode() == 401,
        "Expected 403/401, got " + ex.getStatusCode());
  }

  @Test
  void testBulkMoveAndDeleteFiles(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Folder target = createFolder(rest, new CreateFolder().withName(ns.prefix("bulk-target")));
    ContextFile first =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("bulk-first"))
                .withDisplayName("Bulk First")
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextFile second =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("bulk-second"))
                .withDisplayName("Bulk Second")
                .withProcessingStatus(ProcessingStatus.Uploaded));
    List<String> ids = List.of(first.getId().toString(), second.getId().toString());

    try (Response response =
        rest.rawPut(
            FILE_PATH + "/bulk/move", Map.of("ids", ids, "folder", target.getEntityReference()))) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      JsonNode result = JsonUtils.readTree(body);
      assertEquals("success", result.get("status").asText());
      assertEquals(2, result.get("numberOfRowsPassed").asInt());
    }

    assertEquals(target.getId(), getFile(rest, first.getId(), "folder").getFolder().getId());
    assertEquals(target.getId(), getFile(rest, second.getId(), "folder").getFolder().getId());

    try (Response response =
        rest.rawPost(FILE_PATH + "/bulk/delete", Map.of("ids", ids, "hardDelete", false))) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
      JsonNode result = JsonUtils.readTree(body);
      assertEquals("success", result.get("status").asText());
      assertEquals(2, result.get("numberOfRowsPassed").asInt());
    }

    HttpResponseException firstEx =
        assertThrows(HttpResponseException.class, () -> getFile(rest, first.getId(), ""));
    HttpResponseException secondEx =
        assertThrows(HttpResponseException.class, () -> getFile(rest, second.getId(), ""));
    assertEquals(404, firstEx.getStatusCode());
    assertEquals(404, secondEx.getStatusCode());

    rest.delete(FOLDER_PATH, target.getId());

    HttpResponseException folderEx =
        assertThrows(
            HttpResponseException.class,
            () -> rest.getById(FOLDER_PATH, target.getId(), "", Folder.class));
    assertEquals(404, folderEx.getStatusCode());
  }

  @Test
  void testDeleteFolderCascadesMovedFiles(TestNamespace ns) throws HttpResponseException {
    RestClient rest = RestClient.admin();
    Folder target =
        createFolder(rest, new CreateFolder().withName(ns.prefix("delete-cascade-target")));
    ContextFile first =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("cascade-first"))
                .withDisplayName("Cascade First")
                .withProcessingStatus(ProcessingStatus.Uploaded));
    ContextFile second =
        createFile(
            rest,
            new CreateContextFile()
                .withName(ns.prefix("cascade-second"))
                .withDisplayName("Cascade Second")
                .withProcessingStatus(ProcessingStatus.Uploaded));
    List<String> ids = List.of(first.getId().toString(), second.getId().toString());

    try (Response response =
        rest.rawPut(
            FILE_PATH + "/bulk/move", Map.of("ids", ids, "folder", target.getEntityReference()))) {
      String body = response.readEntity(String.class);
      assertEquals(200, response.getStatus(), body);
    }

    rest.delete(FOLDER_PATH, target.getId());

    HttpResponseException folderEx =
        assertThrows(
            HttpResponseException.class,
            () -> rest.getById(FOLDER_PATH, target.getId(), "", Folder.class));
    HttpResponseException firstEx =
        assertThrows(HttpResponseException.class, () -> getFile(rest, first.getId(), ""));
    HttpResponseException secondEx =
        assertThrows(HttpResponseException.class, () -> getFile(rest, second.getId(), ""));
    assertEquals(404, folderEx.getStatusCode());
    assertEquals(404, firstEx.getStatusCode());
    assertEquals(404, secondEx.getStatusCode());
  }

  @Test
  void testFileAppearsInSearch(TestNamespace ns) throws Exception {
    RestClient rest = RestClient.admin();

    String uniqueName = ns.prefix("searchable-file");
    ContextFile file =
        createFile(
            rest,
            new CreateContextFile()
                .withName(uniqueName)
                .withDisplayName("Searchable PDF")
                .withFileType(ContextFileType.PDF)
                .withProcessingStatus(ProcessingStatus.Processed));

    // ES indexing is async. Poll the direct get-by-id endpoint, which performs a real-time
    // ES GET (no query_string parsing, no analyzer involvement) and is the most reliable
    // signal that the document was indexed. The previous version of this test issued a
    // free-text q= search using the namespaced unique name, but the prefix contains '-'
    // which the query_string parser treats as a NOT operator and can produce a 500 on
    // ES 9.x — yielding a flaky 30s-timeout failure even when the document is indexed.
    await()
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> {
              try (Response getResp =
                  rest.rawGet("v1/search/get/context_file_search_index/doc/" + file.getId())) {
                int status = getResp.getStatus();
                String body = getResp.readEntity(String.class);
                if (status != 200) {
                  throw new AssertionError(
                      "Expected 200 from search-by-id for file "
                          + file.getId()
                          + " but got "
                          + status
                          + " body="
                          + body);
                }
                assertTrue(
                    body.contains(file.getId().toString()),
                    "Expected file " + file.getId() + " in search-by-id response: " + body);
              }
            });
  }
}
