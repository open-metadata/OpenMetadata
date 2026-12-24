package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import jakarta.json.stream.JsonGenerator;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.context.CreateContextMemory;
import org.openmetadata.schema.api.data.CreateContextFile;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryScope;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.ContextMemoryType;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemorySharedPrincipal;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ContextMemoryRepository;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilder;
import org.openmetadata.service.search.elasticsearch.queries.ElasticQueryBuilderFactory;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilder;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.queries.OMQueryBuilder;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.search.vector.ElasticSearchVectorService;
import org.openmetadata.service.search.vector.MemoryVectorQueryTestSupport;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorSearchParameters;
import org.openmetadata.service.search.vector.VectorSearchQueryBuilder;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Executes both production visibility renderers on the real engine, including nested owner queries. */
// Temporarily wraps the shared search repository for the MCP query
@Tag(TestLane.SERIAL)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ContextMemorySearchMatrixIT extends McpTestBase {
  private static final int LIMIT = 200;
  private static final String FILES = "v1/contextCenter/drive/files";
  private static final String PARENT_ID = "parentId";
  private static final float[] VECTOR = {1.0f, 0.0f, 0.0f};
  private final String index = "memory_matrix_" + UUID.randomUUID().toString().replace("-", "");
  private User owner;
  private User reader;
  private User stranger;
  private final User admin = user("admin", true);
  private final EntityReference team = reference(Entity.TEAM);
  private final EntityReference domain = reference(Entity.DOMAIN);
  private final List<ContextMemory> memories = new ArrayList<>();
  private final List<ContextMemory> filePills = new ArrayList<>();
  private final TestNamespace namespace = new TestNamespace("ContextMemorySearchMatrixIT");
  private EntityReference readableAnchor;
  private EntityReference deniedAnchor;
  private SearchClient search;
  private boolean openSearch;

  @BeforeAll
  void indexEveryLifecycleAndVisibility() throws Exception {
    assumeFalse(
        OssTestServer.isExternalMode(),
        "The private engine index requires the embedded search stack");
    search = new SearchClient(OssTestServer.defaultHandle());
    openSearch = "opensearch".equalsIgnoreCase(System.getProperty("searchType"));
    owner = UserTestFactory.createUser(namespace, "memory_matrix_owner");
    reader = UserTestFactory.createUser(namespace, "memory_matrix_reader");
    stranger = UserTestFactory.createUser(namespace, "memory_matrix_stranger");
    readableAnchor = privateAnchor("readable", reader);
    deniedAnchor =
        privateAnchor("denied", SdkClients.adminClient().users().getByName(Entity.ADMIN_USER_NAME));
    reader.withTeams(List.of(team)).withDomains(List.of(domain));
    search.put("/" + index, mapping());
    for (ContextMemoryStatus status : ContextMemoryStatus.values()) {
      indexScopes(status);
      indexAnchoredMemories(status);
      indexMemory(status, ContextMemoryScope.USER_GLOBAL, MemoryVisibility.SHARED, owner, team);
      indexMemory(status, ContextMemoryScope.USER_GLOBAL, MemoryVisibility.SHARED, owner, domain);
      indexMemory(status, ContextMemoryScope.USER_GLOBAL, MemoryVisibility.PRIVATE, admin, null);
    }
    indexMemory(null, ContextMemoryScope.USER_GLOBAL, MemoryVisibility.ENTITY, owner, null);
    for (EntityReference anchor : List.of(readableAnchor, deniedAnchor)) {
      ContextMemory pill =
          memory(
                  ContextMemoryStatus.APPROVED,
                  ContextMemoryScope.ENTITY_SCOPED,
                  MemoryVisibility.ENTITY,
                  owner,
                  null)
              .withSourceType(ContextMemorySourceType.FILE_EXTRACTION)
              .withPrimaryEntity(anchor)
              .withSourceEntity(anchor)
              .withAnswer("Answer from " + anchor.getName());
      persistMemory(pill);
      indexMemory(pill, anchor.equals(readableAnchor) ? new float[] {0.0f, 1.0f, 0.0f} : VECTOR);
      filePills.add(pill);
    }
    search.get("/" + index + "/_refresh");
  }

  private void indexScopes(ContextMemoryStatus status) {
    for (ContextMemoryScope scope : ContextMemoryScope.values()) {
      for (MemoryVisibility visibility : MemoryVisibility.values()) {
        indexMemory(status, scope, visibility, owner, reader.getEntityReference());
      }
    }
  }

  private void indexAnchoredMemories(ContextMemoryStatus status) {
    for (EntityReference anchor : List.of(readableAnchor, deniedAnchor)) {
      for (MemoryVisibility visibility : MemoryVisibility.values()) {
        indexMemory(
            memory(
                    status,
                    ContextMemoryScope.ENTITY_SCOPED,
                    visibility,
                    owner,
                    reader.getEntityReference())
                .withPrimaryEntity(anchor));
      }
    }
  }

  private EntityReference privateAnchor(String label, User fileOwner) throws Exception {
    ContextFile restricted = restrict(createFile(label, fileOwner));
    retainAnchorReference(label, restricted.getEntityReference());
    return restricted.getEntityReference();
  }

  private ContextFile createFile(String label, User fileOwner) throws Exception {
    return namespace.trackRoot(
        Entity.CONTEXT_FILE,
        RestClient.admin()
            .create(
                FILES,
                new CreateContextFile()
                    .withName(namespace.prefix(label))
                    .withOwners(List.of(fileOwner.getEntityReference())),
                ContextFile.class));
  }

  private ContextFile restrict(ContextFile file) throws Exception {
    return RestClient.admin()
        .patch(
            FILES,
            file.getId(),
            JsonUtils.pojoToJson(file),
            JsonUtils.deepCopy(file, ContextFile.class)
                .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE)),
            ContextFile.class);
  }

  private void retainAnchorReference(String label, EntityReference anchor) throws Exception {
    namespace.trackRoot(
        Entity.CONTEXT_MEMORY,
        RestClient.admin()
            .create(
                "v1/contextCenter/memories",
                new CreateContextMemory()
                    .withName(namespace.prefix(label + "_anchor"))
                    .withQuestion("What anchors this fixture?")
                    .withAnswer("The private file")
                    .withEntityStatus(ContextMemoryStatus.APPROVED)
                    .withPrimaryEntity(anchor),
                ContextMemory.class));
  }

  @AfterAll
  void removePrivateIndex() {
    try {
      if (search != null) search.delete("/" + index);
    } finally {
      NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void pinnedAnchorsAdmitOnlyTheReadableAnchorsEntityAndPublicMemories(boolean vector) {
    SubjectContext subject = new SubjectContext(reader, null);
    for (List<String> pinned :
        List.of(
            List.of(readableAnchor.getId().toString()),
            List.of(deniedAnchor.getId().toString()),
            List.of(readableAnchor.getId().toString(), deniedAnchor.getId().toString()))) {
      assertPinnedResults(subject, pinned, vector);
    }
  }

  private void assertPinnedResults(SubjectContext subject, List<String> pinned, boolean vector) {
    Set<String> readable = ContextMemoryVisibility.readableAnchorIds(reader.getName(), pinned);
    Set<String> allowed =
        pinned.contains(readableAnchor.getId().toString())
            ? Set.of(readableAnchor.getId().toString())
            : Set.of();
    assertEquals(allowed, readable, "the actual private-file policy must evaluate both pins");
    List<ContextMemoryStatus> statuses = List.of(ContextMemoryStatus.APPROVED);
    String query =
        vector ? pinnedVectorQuery(subject, readable) : lexicalQuery(subject, statuses, pinned);
    assertEquals(expected(subject, statuses, allowed), hits(query), "pinned=" + pinned);
  }

  private String pinnedVectorQuery(SubjectContext subject, Set<String> readable) {
    VectorSearchParameters parameters =
        new VectorSearchParameters(
            null,
            Map.of("entityStatus", List.of(ContextMemoryStatus.APPROVED.value())),
            LIMIT,
            0,
            LIMIT,
            0.0,
            null,
            subject,
            null);
    return MemoryVectorQueryTestSupport.build(VECTOR, parameters, openSearch, readable);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Approved", "Pending", "All"})
  void lexicalSearchAdmitsExactlyTheRequestedOwnersPendingMemories(String selection) {
    List<ContextMemoryStatus> statuses = statuses(selection);
    for (SubjectContext subject : subjects()) {
      assertEquals(
          expected(subject, statuses),
          hits(lexicalQuery(subject, statuses)),
          description(subject, selection));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"Approved", "Pending", "All"})
  void vectorSearchAdmitsExactlyTheRequestedOwnersPendingMemories(String selection) {
    List<ContextMemoryStatus> statuses = statuses(selection);
    Map<String, List<String>> filters =
        Map.of("entityStatus", statuses.stream().map(ContextMemoryStatus::value).toList());
    for (SubjectContext subject : subjects()) {
      String query =
          openSearch
              ? VectorSearchQueryBuilder.build(VECTOR, LIMIT, 0, LIMIT, filters, 0.0, subject)
              : VectorSearchQueryBuilder.buildNativeESQuery(
                  VECTOR, LIMIT, 0, LIMIT, filters, 2, subject);
      assertEquals(expected(subject, statuses), hits(query), description(subject, selection));
    }
  }

  @Test
  void fileMemorySearchFindsOnlyPillsWithReadableFileAnchors() {
    final VectorIndexService vector = memoryVectorService();
    assertEquals(
        Set.of(filePills.getLast().getFullyQualifiedName()), fileMemorySearch(vector, admin, 0, 1));
    assertEquals(
        Set.of(filePills.getFirst().getFullyQualifiedName()),
        fileMemorySearch(vector, reader, 0, 1));
    assertEquals(Set.of(), fileMemorySearch(vector, reader, 1, 2));
  }

  private enum MemoryChange {
    SHARING,
    SHARE_RECIPIENT,
    STATUS,
    OWNER
  }

  @ParameterizedTest
  @EnumSource(MemoryChange.class)
  void vectorReadsApplyCurrentMemoryAccess(MemoryChange change) throws Exception {
    ContextMemory memory =
        memory(
            ContextMemoryStatus.APPROVED,
            ContextMemoryScope.USER_GLOBAL,
            switch (change) {
              case OWNER -> MemoryVisibility.PRIVATE;
              case SHARE_RECIPIENT -> MemoryVisibility.SHARED;
              default -> MemoryVisibility.ENTITY;
            },
            change == MemoryChange.SHARE_RECIPIENT ? owner : reader,
            change == MemoryChange.SHARE_RECIPIENT ? reader.getEntityReference() : null);
    if (change == MemoryChange.OWNER) {
      memory.withOwners(List.of(reader.getEntityReference(), stranger.getEntityReference()));
    }
    persistMemory(memory);
    String parentId = memory.getId().toString();
    writeMemoryPassages(memory, 1, VECTOR);
    try {
      VectorIndexService vectors = memoryVectorService();
      if (change == MemoryChange.SHARE_RECIPIENT) {
        assertVectorReads(vectors, parentId, reader, true);
      }
      updateMemoryAccess(memory, change);
      assertAll(
          () -> assertVectorReads(vectors, parentId, reader, change == MemoryChange.SHARING),
          () -> assertVectorReads(vectors, parentId, stranger, change == MemoryChange.OWNER),
          () -> assertVectorReads(vectors, parentId, admin, change != MemoryChange.STATUS),
          () -> assertVectorReads(vectors, parentId, null, false));
    } finally {
      removeMemoryPassages(parentId, 1);
    }
  }

  @Test
  void vectorPagesContinuePastMemoriesOutsideCurrentAccess() {
    ContextMemory earlier =
        persistMemory(
            memory(
                ContextMemoryStatus.APPROVED,
                ContextMemoryScope.USER_GLOBAL,
                MemoryVisibility.ENTITY,
                reader,
                null));
    ContextMemory later =
        persistMemory(
            memory(
                ContextMemoryStatus.APPROVED,
                ContextMemoryScope.USER_GLOBAL,
                MemoryVisibility.ENTITY,
                reader,
                null));
    writeMemoryPassages(earlier, 5, VECTOR);
    writeMemoryPassages(later, 1, new float[] {0.0f, 1.0f, 0.0f});
    String earlierId = earlier.getId().toString();
    String laterId = later.getId().toString();
    try {
      updateMemoryAccess(earlier, MemoryChange.SHARING);
      var parameters =
          new VectorSearchParameters(
              "Who qualifies?",
              Map.of(PARENT_ID, List.of(earlierId, laterId)),
              1,
              0,
              10,
              0,
              null,
              new SubjectContext(stranger, null),
              null,
              SearchAccessDecision.NOT_ENFORCED);
      var page = memoryVectorService().search(parameters);
      assertEquals(
          List.of(laterId), page.getHits().stream().map(hit -> hit.get(PARENT_ID)).toList());
      assertNull(page.getTotalHits(), "the current chunk count is unknown after admission");
      assertFalse(page.getHasMore());
    } finally {
      removeMemoryPassages(earlierId, 5);
      removeMemoryPassages(laterId, 1);
    }
  }

  private ContextMemory persistMemory(ContextMemory memory) {
    memory.withUpdatedAt(System.currentTimeMillis()).withUpdatedBy(Entity.ADMIN_USER_NAME);
    ContextMemory stored = memoryRepository().create(null, memory);
    namespace.trackRoot(Entity.CONTEXT_MEMORY, stored.getId());
    return stored;
  }

  private void updateMemoryAccess(ContextMemory memory, MemoryChange change) {
    ContextMemoryRepository repository = memoryRepository();
    switch (change) {
      case OWNER -> repository.updateOwners(
          memory, memory.getOwners(), List.of(stranger.getEntityReference()));
      case STATUS -> {
        memory.withEntityStatus(ContextMemoryStatus.ARCHIVED);
        repository.storeEntity(memory, true);
      }
      case SHARING -> {
        memory.withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE));
        repository.storeEntity(memory, true);
      }
      case SHARE_RECIPIENT -> {
        memory.getShareConfig().withSharedWith(List.of());
        repository.storeEntity(memory, true);
      }
    }
  }

  private static ContextMemoryRepository memoryRepository() {
    return (ContextMemoryRepository) Entity.getEntityRepository(Entity.CONTEXT_MEMORY);
  }

  private void writeMemoryPassages(ContextMemory memory, int chunks, float[] vector) {
    Map<String, Object> document = new ContextMemoryIndex(memory).buildSearchIndexDoc();
    document.put(PARENT_ID, memory.getId().toString());
    document.put("embedding", vector);
    document.put("textToLLMContext", memory.getAnswer());
    document.put("docVersion", VectorDocBuilder.CHUNK_DOC_VERSION);
    document.put("chunkCount", chunks);
    for (int ordinal = 0; ordinal < chunks; ordinal++) {
      document.put("chunkIndex", ordinal);
      search.put(
          memoryPassagePath(memory.getId().toString(), ordinal), JsonUtils.pojoToJson(document));
    }
    search.get("/" + index + "/_refresh");
  }

  private void removeMemoryPassages(String parentId, int chunks) {
    for (int ordinal = 0; ordinal < chunks; ordinal++) {
      search.delete(memoryPassagePath(parentId, ordinal));
    }
    search.get("/" + index + "/_refresh");
  }

  private String memoryPassagePath(String parentId, int ordinal) {
    return "/" + index + "/_doc/" + parentId + "_" + ordinal;
  }

  private static void assertVectorReads(
      VectorIndexService vectors, String parentId, User user, boolean visible) {
    SubjectContext subject = subjectOf(user);
    assertAll(
        user == null ? "system" : user.getName(),
        () -> assertVectorReads(vectors, parentId, subject, SearchAccessDecision.ENFORCED, visible),
        () ->
            assertVectorReads(
                vectors, parentId, subject, SearchAccessDecision.NOT_ENFORCED, visible));
  }

  private static SubjectContext subjectOf(User user) {
    SubjectContext subject = null;
    if (user != null) {
      subject =
          Boolean.TRUE.equals(user.getIsAdmin())
              ? new SubjectContext(user, null)
              : SubjectContext.getSubjectContext(user.getName());
    }
    return subject;
  }

  private static void assertVectorReads(
      VectorIndexService vectors,
      String parentId,
      SubjectContext subject,
      SearchAccessDecision decision,
      boolean visible) {
    var parameters =
        new VectorSearchParameters(
            "Who qualifies?",
            Map.of(PARENT_ID, List.of(parentId)),
            1,
            0,
            10,
            0,
            null,
            subject,
            null,
            decision);
    assertAll(
        decision.name(),
        () -> assertEquals(visible ? 1 : 0, vectors.search(parameters).getHits().size(), "search"),
        () ->
            assertEquals(
                visible ? 1 : 0,
                vectors
                    .requireChunkHitsByParent(parentId, "Who qualifies?", 10, subject, decision)
                    .size(),
                "parent passages"));
  }

  @Test
  void companyContextQueryReturnsOnlyPillsWithReadableSourceFiles() throws Throwable {
    initAuth();
    withFileMemorySearch(this::assertCompanyContextAnswers);
  }

  @Test
  void companyContextQueryRedactsAFileItsPillOwnerCanNoLongerRead() throws Throwable {
    final ContextFile file = createFile("source_redaction", reader);
    final ContextMemory pill =
        memory(
                ContextMemoryStatus.APPROVED,
                ContextMemoryScope.ENTITY_SCOPED,
                MemoryVisibility.ENTITY,
                stranger,
                null)
            .withSourceType(ContextMemorySourceType.FILE_EXTRACTION)
            .withPrimaryEntity(file.getEntityReference())
            .withSourceFile(file.getEntityReference());
    persistMemory(pill);
    final String documentPath = "/" + index + "/_doc/" + pill.getId();
    indexMemory(pill);
    search.get("/" + index + "/_refresh");
    try {
      withFileMemorySearch(() -> assertSourceRedaction(file, pill));
    } finally {
      search.delete(documentPath);
      search.get("/" + index + "/_refresh");
      memories.remove(pill);
    }
  }

  private void assertSourceRedaction(ContextFile file, ContextMemory pill) throws Exception {
    final String token = bearerToken(stranger);
    final JsonNode readable = companyContextPills(token).path(0);
    assertEquals(
        file.getFullyQualifiedName(), readable.at("/sourceFile/fullyQualifiedName").asText());

    // The private index retains the pre-change reference until an index refresh catches up.
    restrict(file);
    final JsonNode ownedPill = companyContextPills(token).path(0);
    assertEquals(pill.getAnswer(), ownedPill.path("answer").asText());
    final JsonNode reference = ownedPill.path("sourceFile");
    assertEquals(
        OBJECT_MAPPER.valueToTree(
            Map.of("id", file.getId().toString(), "type", Entity.CONTEXT_FILE)),
        reference);
  }

  private void withFileMemorySearch(Executable check) throws Throwable {
    final SearchRepository repository = Entity.getSearchRepository();
    final SearchRepository withEmbeddings = mock(SearchRepository.class, delegatesTo(repository));
    when(withEmbeddings.getVectorIndexService()).thenReturn(memoryVectorService());
    when(withEmbeddings.isVectorEmbeddingEnabled()).thenReturn(true);
    Entity.setSearchRepository(withEmbeddings);
    try {
      check.execute();
    } finally {
      Entity.setSearchRepository(repository);
    }
  }

  private void assertCompanyContextAnswers() throws Exception {
    final String readable = filePills.getFirst().getAnswer();
    final String denied = filePills.getLast().getAnswer();
    assertEquals(Set.of(readable, denied), companyContextAnswers(authToken));
    assertEquals(Set.of(readable), companyContextAnswers(bearerToken(reader)));
    assertEquals(Set.of(), companyContextAnswers(bearerToken(stranger)));
  }

  private static String bearerToken(User user) {
    final String email = user.getEmail();
    return "Bearer " + JwtAuthProvider.tokenFor(email, email, new String[0], 3600);
  }

  private Set<String> companyContextAnswers(String token) throws Exception {
    final Set<String> answers = new HashSet<>();
    companyContextPills(token).forEach(pill -> answers.add(pill.path("answer").asText()));
    return answers;
  }

  private JsonNode companyContextPills(String token) throws Exception {
    final Map<String, Object> call =
        McpTestUtils.createToolCallRequest("company_context", Map.of("query", "Who qualifies?"));
    final JsonNode response = executeMcpRequest(call, token);
    final JsonNode result = response.path("result");
    assertFalse(result.path("isError").asBoolean(), response::toString);
    final JsonNode page =
        OBJECT_MAPPER.readTree(result.path("content").path(0).path("text").asText());
    final JsonNode pills = page.path("results");
    assertTrue(pills.isArray(), response::toString);
    return pills;
  }

  private Set<String> fileMemorySearch(VectorIndexService vector, User user, int from, int k) {
    final Map<String, List<String>> filters =
        Map.of(
            "entityType", List.of(Entity.CONTEXT_MEMORY),
            "sourceType", List.of(ContextMemorySourceType.FILE_EXTRACTION.value()),
            "entityStatus", List.of(ContextMemoryStatus.APPROVED.value()),
            "visibility",
                List.of(MemoryVisibility.ENTITY.value(), MemoryVisibility.SHARED.value()));
    final VectorSearchParameters parameters =
        new VectorSearchParameters(
            "Who qualifies?", filters, 1, from, k, 0, null, new SubjectContext(user, null), null);
    final Set<String> names = new HashSet<>();
    vector
        .searchFileMemories(parameters)
        .getHits()
        .forEach(hit -> names.add((String) hit.get("fullyQualifiedName")));
    return names;
  }

  private VectorIndexService memoryVectorService() {
    final EmbeddingClient embedding =
        new EmbeddingClient() {
          @Override
          protected float[] doEmbed(String text) {
            return VECTOR.clone();
          }

          @Override
          public int getDimension() {
            return VECTOR.length;
          }

          @Override
          public String getModelId() {
            return "memory-search-test";
          }
        };
    final var client = Entity.getSearchRepository().getSearchClient();
    final VectorIndexService service;
    if (client instanceof ElasticSearchClient elastic) {
      service =
          new ElasticSearchVectorService(elastic.getNewClient(), embedding) {
            @Override
            public String getIndexAlias() {
              return index + "_vectors";
            }

            @Override
            public String getChunkIndexName() {
              return index;
            }

            @Override
            protected String fileMemorySearchTarget() {
              return index;
            }
          };
    } else {
      service =
          new OpenSearchVectorService(((OpenSearchClient) client).getNewClient(), embedding) {
            @Override
            public String getIndexAlias() {
              return index + "_vectors";
            }

            @Override
            public String getChunkIndexName() {
              return index;
            }

            @Override
            protected String fileMemorySearchTarget() {
              return index;
            }
          };
    }
    return service;
  }

  private String lexicalQuery(SubjectContext subject, List<ContextMemoryStatus> statuses) {
    return lexicalQuery(subject, statuses, List.of());
  }

  private String lexicalQuery(
      SubjectContext subject, List<ContextMemoryStatus> statuses, List<String> pinned) {
    ContextMemorySearchVisibility visibility =
        new ContextMemorySearchVisibility(
            openSearch ? new OpenSearchQueryBuilderFactory() : new ElasticQueryBuilderFactory());
    OMQueryBuilder filter =
        subject == null
            ? visibility.buildOrgWideOnlyFilter()
            : visibility.buildVisibilityFilter(
                subject,
                List.of(ContextMemoryStatus.APPROVED),
                pinned,
                statuses.stream()
                    .filter(
                        status ->
                            status == ContextMemoryStatus.DRAFT
                                || status == ContextMemoryStatus.UNPROCESSED)
                    .toList());
    String statusClause =
        JsonUtils.pojoToJson(
            Map.of(
                "terms",
                Map.of(
                    "entityStatus", statuses.stream().map(ContextMemoryStatus::value).toList())));
    return "{\"size\":"
        + LIMIT
        + ",\"query\":{\"bool\":{\"filter\":["
        + serialize(filter)
        + ","
        + statusClause
        + "]}}}";
  }

  private Set<String> expected(SubjectContext subject, List<ContextMemoryStatus> statuses) {
    return expected(subject, statuses, Set.of());
  }

  private Set<String> expected(
      SubjectContext subject, List<ContextMemoryStatus> statuses, Set<String> readableAnchors) {
    Set<String> result = new HashSet<>();
    for (ContextMemory memory : memories) {
      boolean own = owns(subject, memory);
      boolean approved = memory.getEntityStatus() == ContextMemoryStatus.APPROVED;
      boolean pending =
          memory.getEntityStatus() == ContextMemoryStatus.UNPROCESSED
              || memory.getEntityStatus() == ContextMemoryStatus.DRAFT;
      if (memory.getEntityStatus() != null
          && statuses.contains(memory.getEntityStatus())
          && ((approved && visibleTo(subject, memory, readableAnchors)) || (pending && own))) {
        result.add(memory.getId().toString());
      }
    }
    return result;
  }

  private boolean owns(SubjectContext subject, ContextMemory memory) {
    return subject != null && memory.getOwners().getFirst().getId().equals(subject.user().getId());
  }

  private boolean visibleTo(
      SubjectContext subject, ContextMemory memory, Set<String> readableAnchors) {
    MemoryVisibility visibility = memory.getShareConfig().getVisibility();
    boolean anchorReadable =
        memory.getPrimaryEntity() == null
            || readableAnchors.contains(memory.getPrimaryEntity().getId().toString());
    return owns(subject, memory)
        || (subject != null && subject.isAdmin())
        || ((visibility == MemoryVisibility.ENTITY || visibility == MemoryVisibility.PUBLIC)
            && anchorReadable)
        || (visibility == MemoryVisibility.SHARED && subject != null && subject.user() == reader);
  }

  private Set<String> hits(String query) {
    JsonNode response = search.search(index, query);
    Set<String> ids = new HashSet<>();
    response.path("hits").path("hits").forEach(hit -> ids.add(hit.path("_id").asText()));
    assertEquals(
        response.path("hits").path("total").path("value").asInt(),
        ids.size(),
        "the fixture must fit in one result window");
    return ids;
  }

  private void indexMemory(
      ContextMemoryStatus status,
      ContextMemoryScope scope,
      MemoryVisibility visibility,
      User author,
      EntityReference principal) {
    indexMemory(memory(status, scope, visibility, author, principal));
  }

  private ContextMemory memory(
      ContextMemoryStatus status,
      ContextMemoryScope scope,
      MemoryVisibility visibility,
      User author,
      EntityReference principal) {
    String name = UUID.randomUUID().toString();
    MemoryShareConfig sharing = new MemoryShareConfig().withVisibility(visibility);
    if (principal != null) {
      sharing.withSharedWith(List.of(new MemorySharedPrincipal().withPrincipal(principal)));
    }
    return new ContextMemory()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(name)
        .withTitle("Memory matrix")
        .withQuestion("Who qualifies?")
        .withAnswer("Seven orders")
        .withMemoryScope(scope)
        .withMemoryType(ContextMemoryType.NOTE)
        .withEntityStatus(status)
        .withOwners(List.of(author.getEntityReference()))
        .withShareConfig(sharing);
  }

  private void indexMemory(ContextMemory memory) {
    indexMemory(memory, VECTOR);
  }

  private void indexMemory(ContextMemory memory, float[] vector) {
    Map<String, Object> document = new ContextMemoryIndex(memory).buildSearchIndexDoc();
    if (memory.getEntityStatus() == null) document.remove("entityStatus");
    document.put("embedding", vector);
    search.put("/" + index + "/_doc/" + memory.getId(), JsonUtils.pojoToJson(document));
    memories.add(memory);
  }

  private String mapping() {
    String embedding =
        openSearch
            ? "{\"type\":\"knn_vector\",\"dimension\":3,\"method\":{\"name\":\"hnsw\",\"engine\":\"lucene\",\"space_type\":\"cosinesimil\"}}"
            : "{\"type\":\"dense_vector\",\"dims\":3,\"index\":true,\"similarity\":\"cosine\"}";
    return "{\"settings\":{\"number_of_shards\":1,\"number_of_replicas\":0"
        + (openSearch ? ",\"index.knn\":true" : "")
        + "},\"aliases\":{\""
        + index
        + "_vectors\":{}},\"mappings\":{\"dynamic\":false,"
        + "\"_meta\":{\"chunkDocVersion\":"
        + VectorDocBuilder.CHUNK_DOC_VERSION
        + "},"
        + "\"properties\":{\"parentId\":{\"type\":\"keyword\"},\"docVersion\":{\"type\":\"integer\"},\"embedding\":"
        + embedding
        + ",\"deleted\":{\"type\":\"boolean\"},\"entityType\":{\"type\":\"keyword\"},\"entityStatus\":{\"type\":\"keyword\"},\"visibility\":{\"type\":\"keyword\"},"
        + "\"sourceType\":{\"type\":\"keyword\"},\"anchorId\":{\"type\":\"keyword\"},\"sharedWithIds\":{\"type\":\"keyword\"},\"owners\":{\"type\":\"nested\",\"properties\":{\"id\":{\"type\":\"keyword\"}}}}}}";
  }

  private static String serialize(OMQueryBuilder filter) {
    if (filter instanceof OpenSearchQueryBuilder query) {
      return query.build().toJsonString();
    }
    JacksonJsonpMapper mapper = new JacksonJsonpMapper();
    StringWriter writer = new StringWriter();
    try (JsonGenerator generator = mapper.jsonProvider().createGenerator(writer)) {
      ((ElasticQueryBuilder) filter).build().serialize(generator, mapper);
    }
    return writer.toString();
  }

  private List<SubjectContext> subjects() {
    List<SubjectContext> subjects = new ArrayList<>();
    for (User user : List.of(owner, reader, stranger, admin)) {
      subjects.add(new SubjectContext(user, null));
    }
    subjects.add(null);
    return subjects;
  }

  private static List<ContextMemoryStatus> statuses(String selection) {
    return switch (selection) {
      case "Approved" -> List.of(ContextMemoryStatus.APPROVED);
      case "Pending" -> List.of(ContextMemoryStatus.UNPROCESSED, ContextMemoryStatus.DRAFT);
      default -> List.of(ContextMemoryStatus.values());
    };
  }

  private static User user(String name, boolean admin) {
    return new User().withId(UUID.randomUUID()).withName(name).withIsAdmin(admin);
  }

  private static EntityReference reference(String type) {
    return new EntityReference().withId(UUID.randomUUID()).withType(type);
  }

  private static String description(SubjectContext subject, String selection) {
    return selection
        + " for "
        + (subject == null ? "unidentified caller" : subject.user().getName());
  }
}
