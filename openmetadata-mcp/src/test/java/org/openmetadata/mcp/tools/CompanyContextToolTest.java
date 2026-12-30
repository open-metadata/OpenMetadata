package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.mcp.util.PageCursor;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemorySharedPrincipal;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ContextMemoryRepository;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorSearchParameters;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.CompiledRule;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext.PolicyContext;

@ExtendWith(MockitoExtension.class)
class CompanyContextToolTest {

  private final CompanyContextTool tool = new CompanyContextTool();
  private MockedStatic<Entity> entityMock;

  @BeforeEach
  void setUp() {
    entityMock = mockStatic(Entity.class);
    entityMock
        .when(() -> Entity.getEntityRepository(Entity.CONTEXT_MEMORY))
        .thenReturn(mock(ContextMemoryRepository.class));
  }

  @AfterEach
  void tearDown() {
    entityMock.close();
  }

  @Test
  void missingQueryAndFqnReturnsError() throws Exception {
    Map<String, Object> result =
        tool.execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), new HashMap<>());

    assertTrue(
        result.get("error").toString().contains("not both and not neither"),
        result.get("error").toString());
    assertEquals(0, result.get("returnedCount"));
    assertEquals(400, result.get("statusCode"));
  }

  @Test
  void blankQueryReturnsError() throws Exception {
    Map<String, Object> params = new HashMap<>();
    params.put("query", "   ");

    Map<String, Object> result =
        tool.execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), params);

    assertTrue(
        result.get("error").toString().contains("not both and not neither"),
        result.get("error").toString());
  }

  @Test
  void searchReportsSemanticSearchNotEnabledWhenNoVectorServiceWasCreated() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    when(searchRepository.getVectorIndexService()).thenReturn(null);
    entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);

    Map<String, Object> params = new HashMap<>();
    params.put("query", "refund policy");
    Map<String, Object> result =
        tool.execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), params);

    assertTrue(
        result.get("error").toString().contains("Semantic search is not enabled"),
        result.toString());
  }

  @Test
  void cursorThreadsOffsetIntoVectorSearchClosingThePagingGap() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);

    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    VectorSearchResponse response = new VectorSearchResponse(5L, Collections.emptyList());

    try (MockedStatic<DefaultAuthorizer> authorizerMock = mockStatic(DefaultAuthorizer.class)) {
      authorizerMock
          .when(() -> DefaultAuthorizer.getSubjectContext(any()))
          .thenReturn(mock(SubjectContext.class));
      when(vectorService.searchFileMemories(any())).thenReturn(response);

      Map<String, Object> params = new HashMap<>();
      params.put("query", "refund policy");
      params.put("cursor", PageCursor.encodeOffset(40));

      tool.execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), params);

      ArgumentCaptor<VectorSearchParameters> search =
          ArgumentCaptor.forClass(VectorSearchParameters.class);
      verify(vectorService).searchFileMemories(search.capture());
      assertEquals(40, search.getValue().from());
    }
  }

  @Test
  void aFieldThePillDoesNotHaveIsOmittedByBothLookups() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);

    Map<String, Object> hit = new HashMap<>();
    hit.put("name", "refunds");
    hit.put("fullyQualifiedName", "refunds");
    hit.put("answer", "Within 30 days.");
    hit.put("summary", null);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);

    SubjectContext admin = mock(SubjectContext.class);
    when(admin.isAdmin()).thenReturn(true);
    try (MockedStatic<DefaultAuthorizer> authorizerMock = mockStatic(DefaultAuthorizer.class)) {
      authorizerMock
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(admin);
      when(vectorService.searchFileMemories(any()))
          .thenReturn(new VectorSearchResponse(1L, List.of(hit)));

      Map<String, Object> params = new HashMap<>();
      params.put("query", "refund policy");
      Map<String, Object> result = tool.execute(mock(Authorizer.class), securityContext, params);

      @SuppressWarnings("unchecked")
      List<Map<String, Object>> pills = (List<Map<String, Object>>) result.get("results");
      // The by-name half already skipped absent fields; the search half emitted them as explicit
      // nulls, so one pill looked different depending on how it was fetched. One tool, one rule.
      assertTrue(
          !pills.get(0).containsKey("summary"),
          "a null field must be left out, not returned as null: " + pills.get(0));
      assertEquals("Within 30 days.", pills.get(0).get("answer"));
      ToolOutputSchemas.assertMatchesOutputSchema("company_context", result);
    }
  }

  @Test
  void searchIsScopedToPillsAndCarriesTheCallersIdentity() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);

    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    VectorSearchResponse response = new VectorSearchResponse(0L, Collections.emptyList());
    SubjectContext subjectContext = mock(SubjectContext.class);
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);

    try (MockedStatic<DefaultAuthorizer> authorizerMock = mockStatic(DefaultAuthorizer.class)) {
      authorizerMock
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(subjectContext);
      when(vectorService.searchFileMemories(any())).thenReturn(response);

      Map<String, Object> params = new HashMap<>();
      params.put("query", "refund policy");

      tool.execute(mock(Authorizer.class), securityContext, params);

      ArgumentCaptor<VectorSearchParameters> search =
          ArgumentCaptor.forClass(VectorSearchParameters.class);
      verify(vectorService).searchFileMemories(search.capture());
      Map<String, List<String>> filters = search.getValue().filters();

      assertEquals(subjectContext, search.getValue().subjectContext());
      assertEquals(List.of(Entity.CONTEXT_MEMORY), filters.get("entityType"));
      assertEquals(
          List.of(ContextMemorySourceType.FILE_EXTRACTION.value()), filters.get("sourceType"));
      assertEquals(
          List.of(MemoryVisibility.ENTITY.value(), MemoryVisibility.SHARED.value()),
          filters.get("visibility"));
      assertEquals(List.of(ContextMemoryStatus.APPROVED.value()), filters.get("entityStatus"));
    }
  }

  @Test
  void deniedAuthorizationPropagates() {
    Authorizer authorizer = mock(Authorizer.class);
    doThrow(new AuthorizationException("denied")).when(authorizer).authorize(any(), any(), any());

    try (MockedStatic<DefaultAuthorizer> authorizerMock = subjectWith()) {
      assertThrows(
          AuthorizationException.class,
          () ->
              tool.execute(
                  authorizer,
                  mock(CatalogSecurityContext.class),
                  Map.of("query", "refund policy")));
    }
  }

  @Test
  void aSearchAdmitsACallerWhoseViewIsConditionedOnThePill() throws Exception {
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    entityMock.when(Entity::getSearchRepository).thenReturn(searchRepository);
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);
    when(vectorService.searchFileMemories(any()))
        .thenReturn(new VectorSearchResponse(0L, Collections.emptyList()));
    Authorizer authorizer = mock(Authorizer.class);
    doThrow(new AuthorizationException("not allowed"))
        .when(authorizer)
        .authorize(any(), any(), any());

    try (MockedStatic<DefaultAuthorizer> authorizerMock = subjectWith(ownerView())) {
      Map<String, Object> result =
          tool.execute(
              authorizer, mock(CatalogSecurityContext.class), Map.of("query", "refund policy"));

      assertEquals(0, result.get("returnedCount"), result.toString());
    }
  }

  @Test
  void anUnconditionalDenyRefusesASearchWhateverTheOwnerRule() {
    Authorizer authorizer = mock(Authorizer.class);
    doThrow(new PolicyDeniedException("denied")).when(authorizer).authorize(any(), any(), any());

    try (MockedStatic<DefaultAuthorizer> authorizerMock = subjectWith(ownerView())) {
      assertThrows(
          PolicyDeniedException.class,
          () ->
              tool.execute(
                  authorizer,
                  mock(CatalogSecurityContext.class),
                  Map.of("query", "refund policy")));
    }
  }

  private static CompiledRule ownerView() {
    return new CompiledRule(
        new Rule()
            .withName("ownerCanView")
            .withEffect(Rule.Effect.ALLOW)
            .withResources(List.of("All"))
            .withOperations(List.of(MetadataOperation.VIEW_ALL))
            .withCondition("isOwner()"));
  }

  private static MockedStatic<DefaultAuthorizer> subjectWith(CompiledRule... rules) {
    SubjectContext subject = mock(SubjectContext.class);
    PolicyContext policy = mock(PolicyContext.class);
    lenient().when(policy.getRules()).thenReturn(List.of(rules));
    lenient().when(subject.getPolicies(any())).thenAnswer(ignored -> List.of(policy).iterator());
    MockedStatic<DefaultAuthorizer> subjects = mockStatic(DefaultAuthorizer.class);
    subjects.when(() -> DefaultAuthorizer.getSubjectContext(any())).thenReturn(subject);
    return subjects;
  }

  @Test
  void neitherQueryNorFqnIsRejected() throws Exception {
    Map<String, Object> result =
        tool.execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), new HashMap<>());

    assertTrue(
        result.get("error").toString().contains("not both and not neither"),
        result.get("error").toString());
  }

  @Test
  void aBlankFqnIsRejected() throws Exception {
    Map<String, Object> params = new HashMap<>();
    params.put("fqn", "   ");

    Map<String, Object> result =
        tool.execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), params);

    assertTrue(
        result.get("error").toString().contains("not both and not neither"),
        result.get("error").toString());
  }

  @Test
  void deniedAuthorizationPropagatesOnLookup() {
    Authorizer authorizer = mock(Authorizer.class);
    doThrow(new AuthorizationException("denied")).when(authorizer).authorize(any(), any(), any());

    assertThrows(
        AuthorizationException.class,
        () -> tool.execute(authorizer, mock(CatalogSecurityContext.class), Map.of("fqn", "x")));
  }

  @Test
  void sharedFilePillIsProjectedToAPrincipalItIsSharedWith() throws Exception {
    stubMemory(
        "pill-fqn",
        sharedWith(
            memory("pill-fqn", ContextMemorySourceType.FILE_EXTRACTION, MemoryVisibility.SHARED),
            "bob"));
    CatalogSecurityContext securityContext = securityContextFor("bob");

    Map<String, Object> result =
        withSubject(
            securityContext,
            "bob",
            () -> tool.execute(mock(Authorizer.class), securityContext, Map.of("fqn", "pill-fqn")));

    assertEquals("Q", result.get("question"));
    assertEquals("A", result.get("answer"));
  }

  @Test
  void supersededFilePillIsNotReturnedByName() throws Exception {
    stubMemory(
        "pill-fqn",
        sharedWith(
            memory("pill-fqn", ContextMemorySourceType.FILE_EXTRACTION, MemoryVisibility.SHARED)
                .withEntityStatus(ContextMemoryStatus.DEPRECATED),
            "bob"));
    CatalogSecurityContext securityContext = securityContextFor("bob");

    Map<String, Object> result =
        withSubject(
            securityContext,
            "bob",
            () -> tool.execute(mock(Authorizer.class), securityContext, Map.of("fqn", "pill-fqn")));

    assertEquals(
        "Requested entity is not a shared Company Context knowledge pill", result.get("error"));
    assertFalse(result.containsKey("answer"));
  }

  @Test
  void readingAPillDoesNotRevealItsUnreadableSourceFile() throws Exception {
    EntityReference source =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.CONTEXT_FILE)
            .withFullyQualifiedName("private-handbook");
    ContextMemory memory =
        sharedWith(
                memory(
                    "pill-fqn", ContextMemorySourceType.FILE_EXTRACTION, MemoryVisibility.SHARED),
                "bob")
            .withSourceFile(source);
    stubMemory("pill-fqn", memory);
    CatalogSecurityContext securityContext = securityContextFor("bob");

    Map<String, Object> result =
        withSubject(
            securityContext,
            "bob",
            () -> tool.execute(mock(Authorizer.class), securityContext, Map.of("fqn", "pill-fqn")));

    assertEquals("Q", result.get("question"));
    assertFalse(result.toString().contains("private-handbook"));
    assertEquals("private-handbook", memory.getSourceFile().getFullyQualifiedName());
  }

  /**
   * Shared means shared with someone: the pill's own shareConfig names the principals, and the
   * search half of this tool already filters on them. Reading by name must answer the same
   * question, or one lookup exposes what the other hides.
   */
  @Test
  void sharedFilePillIsWithheldFromAPrincipalItIsNotSharedWith() throws Exception {
    stubMemory(
        "pill-fqn",
        sharedWith(
            memory("pill-fqn", ContextMemorySourceType.FILE_EXTRACTION, MemoryVisibility.SHARED),
            "alice"));
    CatalogSecurityContext securityContext = securityContextFor("bob");

    Map<String, Object> result =
        withSubject(
            securityContext,
            "bob",
            () -> tool.execute(mock(Authorizer.class), securityContext, Map.of("fqn", "pill-fqn")));

    assertEquals(
        "Requested entity is not a shared Company Context knowledge pill", result.get("error"));
    assertFalse(result.containsKey("answer"), "the pill body must not be returned: " + result);
  }

  @Test
  void unquotedDottedFqnResolvesToQuotedPill() throws Exception {
    stubMemory(
        "\"report.md_hash\"",
        sharedWith(
            memory(
                "report.md_hash", ContextMemorySourceType.FILE_EXTRACTION, MemoryVisibility.SHARED),
            "bob"));

    CatalogSecurityContext securityContext = securityContextFor("bob");
    Map<String, Object> result =
        withSubject(
            securityContext,
            "bob",
            () ->
                tool.execute(
                    mock(Authorizer.class), securityContext, Map.of("fqn", "report.md_hash")));

    assertEquals("Q", result.get("question"));
    assertEquals("A", result.get("answer"));
  }

  @Test
  void missingPillReturnsErrorInsteadOfThrowing() throws Exception {
    entityMock
        .when(
            () ->
                Entity.getEntityByName(
                    eq(Entity.CONTEXT_MEMORY), anyString(), anyString(), isNull()))
        .thenThrow(new EntityNotFoundException("contextMemory instance for ghost not found"));

    Map<String, Object> result =
        tool.execute(
            mock(Authorizer.class), mock(CatalogSecurityContext.class), Map.of("fqn", "ghost"));

    assertEquals("No Company Context knowledge pill found for 'ghost'", result.get("error"));
  }

  @Test
  void nonFileMemoryReturnsError() throws Exception {
    stubMemory(
        "chat-fqn",
        memory("chat-fqn", ContextMemorySourceType.CHAT_PROMOTION, MemoryVisibility.SHARED));

    Map<String, Object> result =
        tool.execute(
            mock(Authorizer.class), mock(CatalogSecurityContext.class), Map.of("fqn", "chat-fqn"));

    assertEquals(
        "Requested entity is not a shared Company Context knowledge pill", result.get("error"));
  }

  @Test
  void privateFilePillReturnsError() throws Exception {
    stubMemory(
        "private-fqn",
        memory("private-fqn", ContextMemorySourceType.FILE_EXTRACTION, MemoryVisibility.PRIVATE));

    Map<String, Object> result =
        tool.execute(
            mock(Authorizer.class),
            mock(CatalogSecurityContext.class),
            Map.of("fqn", "private-fqn"));

    assertEquals(
        "Requested entity is not a shared Company Context knowledge pill", result.get("error"));
  }

  private void stubMemory(String fqn, ContextMemory memory) {
    entityMock
        .when(
            () -> Entity.getEntityByName(eq(Entity.CONTEXT_MEMORY), eq(fqn), anyString(), isNull()))
        .thenReturn(memory);
  }

  private ContextMemory sharedWith(ContextMemory memory, String userName) {
    memory
        .getShareConfig()
        .withSharedWith(
            List.of(
                new MemorySharedPrincipal()
                    .withPrincipal(
                        new EntityReference()
                            .withId(userId(userName))
                            .withType(Entity.USER)
                            .withName(userName)
                            .withFullyQualifiedName(userName))));
    return memory;
  }

  // Lenient: a pill rejected before the visibility check never reads the caller.
  private CatalogSecurityContext securityContextFor(String userName) {
    Principal principal = mock(Principal.class);
    lenient().when(principal.getName()).thenReturn(userName);
    CatalogSecurityContext securityContext = mock(CatalogSecurityContext.class);
    lenient().when(securityContext.getUserPrincipal()).thenReturn(principal);
    return securityContext;
  }

  private <T> T withSubject(
      CatalogSecurityContext securityContext, String userName, Callable<T> body) throws Exception {
    entityMock
        .when(() -> Entity.getEntityByName(eq(Entity.USER), eq(userName), anyString(), any()))
        .thenReturn(new User().withId(userId(userName)).withName(userName));
    try (MockedStatic<DefaultAuthorizer> subjects = mockStatic(DefaultAuthorizer.class)) {
      subjects
          .when(() -> DefaultAuthorizer.getSubjectContext(securityContext))
          .thenReturn(new SubjectContext(new User().withName(userName), null, null));
      return body.call();
    }
  }

  private static UUID userId(String userName) {
    return UUID.nameUUIDFromBytes(userName.getBytes(StandardCharsets.UTF_8));
  }

  private ContextMemory memory(
      String fqn, ContextMemorySourceType sourceType, MemoryVisibility visibility) {
    return new ContextMemory()
        .withName(fqn)
        .withFullyQualifiedName(fqn)
        .withQuestion("Q")
        .withAnswer("A")
        .withEntityStatus(ContextMemoryStatus.APPROVED)
        .withSourceType(sourceType)
        .withShareConfig(new MemoryShareConfig().withVisibility(visibility));
  }

  @Test
  void passingBothKeysIsRejectedRatherThanGuessed() throws Exception {
    Map<String, Object> params = new HashMap<>();
    params.put("query", "what is churn");
    params.put("fqn", "some_pill");

    Map<String, Object> result =
        tool.execute(mock(Authorizer.class), mock(CatalogSecurityContext.class), params);

    // The two tools this replaced took one key each. Silently preferring one would make the other
    // argument vanish with no way for the caller to tell which lookup actually ran.
    assertEquals(0, result.get("returnedCount"));
    assertTrue(result.get("error").toString().contains("not both"), result.get("error").toString());
  }
}
