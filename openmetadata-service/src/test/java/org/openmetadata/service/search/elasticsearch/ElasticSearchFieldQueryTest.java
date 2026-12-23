package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.transport.ElasticsearchTransport;
import java.io.StringWriter;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.ReadOperation.FieldLookup;
import org.openmetadata.service.search.ReadOperation.FieldOptions;
import org.openmetadata.service.search.ReadOperation.OffsetPage;
import org.openmetadata.service.search.ReadOperation.OffsetSpec;
import org.openmetadata.service.search.ReadOperation.Page;
import org.openmetadata.service.search.ReadOperation.TermsLookup;
import org.openmetadata.service.search.ReadPolicy;
import org.openmetadata.service.search.ReadPolicyFactory;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.search.security.RBACConditionEvaluator.CompiledPredicate;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.RowPredicate;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

class ElasticSearchFieldQueryTest {
  private final AtomicReference<SearchRequest> request = new AtomicReference<>();
  private final JacksonJsonpMapper mapper = new JacksonJsonpMapper();
  private MockedStatic<Entity> entity;
  private ElasticSearchSearchManager manager;
  private ElasticsearchClient client;

  @BeforeEach
  void setUp() throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(Entity.TABLE)).thenReturn("table_search_index");
    entity = mockStatic(Entity.class);
    entity.when(Entity::getSearchRepository).thenReturn(repository);
    ElasticsearchTransport transport = mock(ElasticsearchTransport.class);
    when(transport.jsonpMapper()).thenReturn(mapper);
    client = mock(ElasticsearchClient.class);
    when(client._transport()).thenReturn(transport);
    when(client.search(any(SearchRequest.class), eq(JsonData.class)))
        .thenAnswer(
            invocation -> {
              request.set(invocation.getArgument(0));
              return SearchResponse.of(
                  response ->
                      response
                          .took(1)
                          .timedOut(false)
                          .shards(shards -> shards.total(1).successful(1).failed(0))
                          .hits(hits -> hits.hits(List.of())));
            });
    manager = new ElasticSearchSearchManager(client, null, "", null);
  }

  @AfterEach
  void tearDown() {
    entity.close();
  }

  private static final FieldVisibility VISIBILITY =
      new FieldVisibility(FieldVisibility.DEFAULT_RULES, entityType -> null);

  private static FieldOptions simple(Boolean deleted) {
    return FieldOptions.simple(deleted);
  }

  private static ReadPolicy userPolicy(
      SubjectContext subject, String index, boolean accessControlEnabled, UUID owner) {
    RBACConditionEvaluator evaluator = mock(RBACConditionEvaluator.class);
    when(evaluator.compileCachedPredicate(subject))
        .thenReturn(new CompiledPredicate(RowPredicate.ownedBy(Set.of(owner)), true));
    return new ReadPolicyFactory(evaluator, VISIBILITY, () -> accessControlEnabled)
        .forRead(AccessScope.forUser(subject), index);
  }

  @Test
  void legacyFieldQueriesKeepEngineDefaultsAndCaseSensitiveMatching() throws Exception {
    manager
        .executeSearchByField(
            new FieldLookup("name", "Orders*", Entity.TABLE, new Page(10, 5), simple(false)),
            ReadPolicy.UNRESTRICTED)
        .close();

    assertEquals(List.of("table_search_index"), request.get().index());
    assertEquals(10, request.get().from());
    assertEquals(5, request.get().size());
    assertNull(request.get().trackTotalHits());
    assertTrue(request.get().sort().isEmpty());
    assertNull(requestJson().findValue("case_insensitive"));
    assertTrue(requestJson().toString().contains(Entity.CONTEXT_MEMORY));
  }

  @Test
  void sceneFieldQueriesApplyProjectionExistsAndDisabledHitCounting() throws Exception {
    manager
        .executeSearchByField(
            new FieldLookup(
                "name",
                "Orders*",
                Entity.TABLE,
                new Page(0, 5),
                new FieldOptions(false, List.of("id"), "lineage", false)),
            ReadPolicy.UNRESTRICTED)
        .close();

    assertFalse(request.get().trackTotalHits().enabled());
    assertEquals(List.of("id"), request.get().source().filter().includes());
    // The visibility filter carries an exists clause of its own, so the projection's is found
    // by its field rather than by position.
    assertTrue(
        requestJson().findValues("exists").stream()
            .anyMatch(node -> "lineage".equals(node.path("field").asText())));
    assertTrue(requestJson().findValue("case_insensitive").asBoolean());
    assertEquals(1, request.get().sort().size());
    assertTrue(requestJson().toString().contains(Entity.CONTEXT_MEMORY));
    assertTrue(requestJson().toString().contains("\"Entity\""));
  }

  @Test
  void sceneTermQueriesPreserveLiteralValuesAndCanCountHits() throws Exception {
    manager
        .executeSearchByTerms(
            new TermsLookup(
                "id",
                List.of("literal*", "literal?"),
                Entity.TABLE,
                new Page(0, 5),
                new FieldOptions(true, List.of(), null, true)),
            ReadPolicy.UNRESTRICTED)
        .close();

    assertTrue(request.get().trackTotalHits().enabled());
    assertNull(request.get().source());
    assertTrue(requestJson().toString().contains(Entity.CONTEXT_MEMORY));
    assertTrue(requestJson().toString().contains("\"Entity\""));
    // The visibility filter also uses a terms clause, so the caller's is found by its field.
    JsonNode idTerms =
        requestJson().findValues("terms").stream()
            .filter(node -> node.has("id"))
            .findFirst()
            .orElseThrow();
    assertEquals(
        List.of("literal*", "literal?"), JsonUtils.convertValue(idTerms.path("id"), List.class));
  }

  @Test
  void offsetPageWithADenyingPolicyMatchesNothing() throws Exception {
    ReadPolicy denyAll = new ReadPolicy(RowPredicate.FALSE, Set.of(), true);

    manager.executeListWithOffset(
        new OffsetPage(
            Entity.TABLE,
            null,
            null,
            null,
            new OffsetSpec(10, 0, new SearchSortFilter(null, null, null, null), List.of())),
        denyAll);

    assertTrue(requestJson().path("query").toString().contains("must_not"));
  }

  @Test
  void fieldQueriesCarryTheCallersAccessPolicies() throws Exception {
    UUID owner = UUID.randomUUID();
    SubjectContext caller =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("alice").withIsAdmin(false), null);

    manager
        .executeSearchByField(
            new FieldLookup("name", "Orders*", Entity.TABLE, new Page(0, 5), simple(false)),
            userPolicy(caller, Entity.TABLE, true, owner))
        .close();

    assertTrue(requestJson().toString().contains(owner.toString()));
  }

  @Test
  void anyCallerMatchesUserEmailButNonAdminsNeverReadItBack() throws Exception {
    UUID owner = UUID.randomUUID();
    UUID callerId = UUID.randomUUID();
    SubjectContext nonAdmin =
        new SubjectContext(new User().withId(callerId).withName("alice").withIsAdmin(false), null);

    manager
        .executeSearchByField(
            new FieldLookup(
                "email.keyword",
                "a*",
                Entity.USER,
                new Page(0, 5),
                new FieldOptions(false, List.of("id"), null, true)),
            userPolicy(nonAdmin, Entity.USER, true, owner))
        .close();

    String json = requestJson().toString();
    assertTrue(json.contains("email.keyword"));
    assertTrue(json.contains(owner.toString()));
    assertTrue(json.contains(callerId.toString()));
    assertEquals(List.of("email"), request.get().source().filter().excludes());
  }

  @Test
  void scopedSceneFieldAndTermsQueriesEnforceRbacHiddenFieldsMemoryAndAuditReportVisibility()
      throws Exception {
    UUID owner = UUID.randomUUID();
    UUID callerId = UUID.randomUUID();
    SubjectContext nonAdmin =
        new SubjectContext(new User().withId(callerId).withName("alice").withIsAdmin(false), null);
    SubjectContext admin =
        new SubjectContext(
            new User().withId(UUID.randomUUID()).withName("admin").withIsAdmin(true), null);
    FieldOptions options = new FieldOptions(false, List.of("id"), null, true);

    // Non-admin: policy injected, email excluded, requester audit-report visibility preserved
    manager
        .executeSearchByTerms(
            new TermsLookup("id", List.of("u1"), Entity.USER, new Page(0, 5), options),
            userPolicy(nonAdmin, Entity.USER, true, owner))
        .close();
    String nonAdminJson = requestJson().toString();
    assertTrue(nonAdminJson.contains(owner.toString()));
    assertTrue(nonAdminJson.contains(Entity.CONTEXT_MEMORY));
    assertTrue(nonAdminJson.contains(callerId.toString()));
    assertEquals(List.of("email"), request.get().source().filter().excludes());

    // Admin: no policy clause, no exclusion, audit reports not hidden
    manager
        .executeSearchByTerms(
            new TermsLookup("id", List.of("r1"), Entity.TABLE, new Page(0, 5), options),
            userPolicy(admin, Entity.TABLE, true, owner))
        .close();
    String adminJson = requestJson().toString();
    assertFalse(adminJson.contains(owner.toString()));
    assertFalse(adminJson.contains(Entity.AUDIT_REPORT));

    // System scope has no caller policy
    manager
        .executeSearchByTerms(
            new TermsLookup("id", List.of("t1"), Entity.TABLE, new Page(0, 5), options),
            ReadPolicy.UNRESTRICTED)
        .close();
    assertFalse(requestJson().toString().contains(owner.toString()));

    // Access control off skips only the RBAC clause; hiding and visibility still apply
    manager
        .executeSearchByTerms(
            new TermsLookup("id", List.of("u1"), Entity.USER, new Page(0, 5), options),
            userPolicy(nonAdmin, Entity.USER, false, owner))
        .close();
    String aclOffJson = requestJson().toString();
    assertFalse(aclOffJson.contains(owner.toString()));
    assertTrue(aclOffJson.contains(callerId.toString()));
    assertEquals(List.of("email"), request.get().source().filter().excludes());
  }

  private JsonNode requestJson() throws Exception {
    StringWriter writer = new StringWriter();
    try (var generator = mapper.jsonProvider().createGenerator(writer)) {
      request.get().serialize(generator, mapper);
    }
    return JsonUtils.readTree(writer.toString());
  }
}
