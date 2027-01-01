package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration.SearchType;
import org.openmetadata.schema.service.configuration.elasticsearch.NaturalLanguageSearchConfiguration;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventHandler;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.search.vector.AbstractVectorIndexService;
import org.openmetadata.service.search.vector.ChunkIndexCleanup;
import org.openmetadata.service.search.vector.ChunkSetHealRunner;
import org.openmetadata.service.search.vector.ElasticSearchVectorService;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.RepositoryLiveEntities;
import org.openmetadata.service.search.vector.VectorEmbeddingHandler;
import org.openmetadata.service.search.vector.client.EmbeddingClient;

/**
 * A parent's owner, domain or tags reach its children's vector chunk documents, so the access filter
 * that {@code /v1/search/vector/query} applies on the chunks agrees with the per-entity permission
 * check after the parent changes: children that become viewable are returned, children that stop
 * being viewable are neither returned nor counted, and a child with a value of its own keeps it.
 * The parents are a schema (its tables), a domain (its sub-domains at every level and their data
 * products), a data product moved to another domain (its assets and the tables of a schema among
 * them), a table column (the test cases on it) and a test suite (its test cases). Renames count as
 * changes too: a domain, tag, classification or glossary-term rename reaches the chunks of the
 * assets that carry the old name. Every child has several chunks, and every chunk must carry what
 * its header records.
 *
 * <p>The server has no embedding provider here, so each test builds the vector service over the
 * server's cluster with a provider that hashes words into a small vector, puts it and its handler
 * in place of the server's, and keeps its chunks in an index of its own. It changes server-wide
 * state, so it runs alone and puts everything back after each test.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class VectorChunkParentChangeIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration WAIT = Duration.ofSeconds(90);
  private static final String CHUNK_INDEX_PREFIX = "vector_chunk_parent_change_it_";
  private static final String QUERY = "orders ledger";
  private static final String LONG_TEXT = " orders ledger entry".repeat(400);
  private static final int PAGE = 50;
  private static final int DIMENSION = 32;
  private static final Duration SETTLED = Duration.ofSeconds(8);
  private static final String DOMAINS_PATH = "/v1/domains/";
  private static final String ARTICLES_PATH = "/v1/contextCenter/pages/";
  private static final String TABLES = "tables";
  private static final String TEST_SUITES = "dataQuality/testSuites";
  private static final String REVIEWERS = "reviewers";
  private static final String HARD_DELETE = "?hardDelete=true&recursive=true";
  private static final String DELETED_TOP = "del_top";
  private static final String DELETED_SUB = "del_sub";
  private static final String DELETED_SUB_SUB = "del_subsub";
  private static final String DELETED_TERM = "del_term";
  private static final List<String> CHUNK_ACCESS_NAME_FIELDS =
      List.of("domains", "tags", "policyTags", "tier", "certification");
  private static final RequestOptions JSON_PATCH =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  private SearchRepository search;
  private HashedWordsProvider provider;
  private AbstractVectorIndexService service;
  private Object foundVectorService;
  private Object foundSearchHandler;
  private Optional<EntityLifecycleEventHandler> foundLifecycleHandler;
  private NaturalLanguageSearchConfiguration foundNaturalLanguageSearch;

  /** The schema field that changes, and what the restricted caller may view by it. */
  enum Inherited {
    OWNERS,
    DOMAINS,
    TAGS
  }

  /** The field that changes on the schema, and whether the change grants view or revokes it. */
  private record Change(Inherited field, boolean grants) {}

  private record Fixture(
      OpenMetadataClient caller,
      String schemaId,
      List<String> inheriting,
      String ownValue,
      JsonNode visibleValue,
      JsonNode hiddenValue) {
    List<String> tables() {
      return List.of(inheriting.get(0), inheriting.get(1), ownValue);
    }

    Audience audience() {
      return new Audience(caller, "tables", Entity.TABLE, tables());
    }
  }

  /** A restricted caller, and the entities of one type it is asked about. */
  private record Audience(
      OpenMetadataClient caller, String collection, String entityType, List<String> ids) {}

  /**
   * Words hashed into a small vector, so a query shares dimensions with the text it names. Text
   * that holds a refused word fails to embed, as a provider error would.
   */
  private static final class HashedWordsProvider extends EmbeddingClient {
    private volatile String refusedWord;

    void refuseTextHolding(String word) {
      refusedWord = word;
    }

    @Override
    protected float[] doEmbed(String text) {
      final String refused = refusedWord;
      if (refused != null && text.contains(refused)) {
        throw new IllegalStateException("The provider refuses text that holds " + refused);
      }
      float[] vector = new float[DIMENSION];
      vector[0] = 0.01f;
      for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
        if (!word.isEmpty()) {
          vector[Math.floorMod(word.hashCode(), DIMENSION)] += 1f;
        }
      }
      double norm = 0;
      for (float value : vector) {
        norm += value * value;
      }
      for (int i = 0; i < DIMENSION; i++) {
        vector[i] = (float) (vector[i] / Math.sqrt(norm));
      }
      return vector;
    }

    @Override
    public int getDimension() {
      return DIMENSION;
    }

    @Override
    public String getModelId() {
      return "vector-chunk-parent-change";
    }
  }

  private static final class FreeLease implements ChunkSetHealRunner.Lease {
    @Override
    public boolean tryAcquire() {
      return true;
    }

    @Override
    public void release() {
      // One server.
    }
  }

  @BeforeEach
  void putThisTestsVectorServiceOnTheServer() throws ReflectiveOperationException {
    search = Entity.getSearchRepository();
    ElasticSearchConfiguration config = search.getSearchConfiguration();
    foundNaturalLanguageSearch = config.getNaturalLanguageSearch();
    provider = new HashedWordsProvider();
    service = vectorServiceOverTheServersCluster(search, provider);
    VectorEmbeddingHandler handler = new VectorEmbeddingHandler(service);
    foundVectorService = swap("vectorIndexService", service);
    foundSearchHandler = swap("vectorEmbeddingHandler", handler);
    EntityLifecycleEventDispatcher dispatcher = EntityLifecycleEventDispatcher.getInstance();
    foundLifecycleHandler =
        dispatcher.getHandlers().stream()
            .filter(found -> handler.getHandlerName().equals(found.getHandlerName()))
            .findFirst();
    dispatcher.replaceHandler(handler);
    config.setNaturalLanguageSearch(
        new NaturalLanguageSearchConfiguration().withEnabled(true).withSemanticSearchEnabled(true));
  }

  @AfterEach
  void leaveTheServerAsItWasFound() throws ReflectiveOperationException {
    EntityLifecycleEventDispatcher dispatcher = EntityLifecycleEventDispatcher.getInstance();
    if (foundLifecycleHandler != null) {
      foundLifecycleHandler.ifPresentOrElse(
          dispatcher::replaceHandler,
          () -> dispatcher.unregisterHandler(new VectorEmbeddingHandler(service).getHandlerName()));
      foundLifecycleHandler = null;
    }
    swap("vectorIndexService", foundVectorService);
    swap("vectorEmbeddingHandler", foundSearchHandler);
    search.getSearchConfiguration().setNaturalLanguageSearch(foundNaturalLanguageSearch);
    service.executeGenericRequest(
        "DELETE", "/" + service.getChunkIndexName() + "?ignore_unavailable=true", null);
  }

  @ParameterizedTest
  @EnumSource(Inherited.class)
  void aSchemaChangeThatGrantsViewReachesTheTablesChunks(Inherited field, TestNamespace ns)
      throws Exception {
    Change change = new Change(field, true);
    Fixture fixture = fixture(ns, change);
    awaitVectorSearchAgreesWithThePermissionCheck(fixture.audience(), Set.of());

    patch("databaseSchemas", fixture.schemaId(), field, fixture.visibleValue());

    Set<String> expected =
        field == Inherited.TAGS ? Set.copyOf(fixture.tables()) : Set.copyOf(fixture.inheriting());
    awaitVectorSearchAgreesWithThePermissionCheck(fixture.audience(), expected);
  }

  @ParameterizedTest
  @EnumSource(Inherited.class)
  void aSchemaChangeThatRevokesViewReachesTheTablesChunks(Inherited field, TestNamespace ns)
      throws Exception {
    Change change = new Change(field, false);
    Fixture fixture = fixture(ns, change);
    awaitVectorSearchAgreesWithThePermissionCheck(fixture.audience(), Set.copyOf(fixture.tables()));

    patch("databaseSchemas", fixture.schemaId(), field, fixture.hiddenValue());

    awaitVectorSearchAgreesWithThePermissionCheck(fixture.audience(), Set.of(fixture.ownValue()));
  }

  /** Restoring an article restores what is under it, whose chunks are written more than once. */
  @Test
  void aSubArticleRestoredWithItsParentKeepsItsDomainInItsChunks(TestNamespace ns)
      throws Exception {
    String domainFqn = fqnOf(DOMAINS_PATH, domain(ns, "articles"));
    String parent = article(ns, "guide", domainFqn, null);
    String child = article(ns, "chapter", domainFqn, parent);
    awaitChunks(List.of(parent, child));

    delete(ARTICLES_PATH + parent + "?recursive=true&hardDelete=false");
    Awaitility.await("archived article " + child + " has no chunks")
        .atMost(WAIT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> !hasChunks(child));
    put(ARTICLES_PATH + "restore", MAPPER.createObjectNode().put("id", parent));

    Awaitility.await("restored article " + child + " still holds " + domainFqn)
        .during(SETTLED)
        .atMost(WAIT)
        .pollInterval(Duration.ofSeconds(1))
        .until(() -> hasChunks(child) && heldNames(child).contains(domainFqn));
  }

  /**
   * A sub-domain inherits its parent domain's owners. Its {@code parent.id} is not in the static
   * domain mapping, so the listing must match it the way the update-by-query does.
   */
  @Test
  void aDomainOwnerChangeReachesItsSubDomainsChunks(TestNamespace ns) throws Exception {
    String caller = user(ns, "subdomain_caller", "!isOwner()", List.of());
    String other = user(ns, "subdomain_other", null, List.of());
    String parent = domain(ns, "parent", null, refs(idOfUser(other), Entity.USER));
    String subDomain = domain(ns, "sub", fqnOf("/v1/domains/", parent), null);
    awaitChunks(List.of(subDomain));
    Audience audience = new Audience(client(caller), "domains", Entity.DOMAIN, List.of(subDomain));
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of());

    patch("domains", parent, Inherited.OWNERS, refs(idOfUser(caller), Entity.USER));

    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(subDomain));
  }

  /**
   * A caller whose domain is a parent with an upper-case name sees the chunks of its sub-domains in
   * vector search, as the permission check does: chunks store the name as written.
   */
  @Test
  void aMixedCaseParentDomainMatchesItsSubDomainsChunks(final TestNamespace ns) throws Exception {
    final String parent = domain(ns, "Parent", null, null);
    final String subDomain = domain(ns, "sub", fqnOf("/v1/domains/", parent), null);
    final String caller =
        user(ns, "mixed_case_caller", "!hasDomain()", List.of(fqnOf("/v1/domains/", parent)));
    awaitChunks(List.of(subDomain));
    final Audience audience =
        new Audience(client(caller), "domains", Entity.DOMAIN, List.of(subDomain));

    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(subDomain));
  }

  /**
   * A data product moved to another domain takes its assets with it: a table it holds, and a
   * schema whose table inherits the schema's domain. The caller of the old domain loses both
   * tables in vector search, and the caller of the new one gains them.
   */
  @Test
  void aDataProductMovedToAnotherDomainTakesItsAssetsAndTheirTablesWithIt(TestNamespace ns)
      throws Exception {
    String from = domain(ns, "dp_from", null, null);
    String to = domain(ns, "dp_to", null, null);
    String fromCaller =
        user(ns, "dp_from_caller", "!hasDomain()", List.of(fqnOf("/v1/domains/", from)));
    String toCaller = user(ns, "dp_to_caller", "!hasDomain()", List.of(fqnOf("/v1/domains/", to)));
    String schemaFqn = schema(ns, Inherited.DOMAINS, refs(from, Entity.DOMAIN));
    String schemaId = idOf("/v1/databaseSchemas/name/" + schemaFqn);
    String inheriting = table(ns, schemaFqn, "dp_inherits", null, null);
    String asset = table(ns, schemaFqn, "dp_asset", Inherited.DOMAINS, refs(from, Entity.DOMAIN));
    List<String> tables = List.of(inheriting, asset);
    awaitChunks(tables);
    String dataProduct =
        dataProduct(
            ns,
            from,
            List.of(
                refs(schemaId, Entity.DATABASE_SCHEMA).get(0), refs(asset, Entity.TABLE).get(0)));
    Audience losing = new Audience(client(fromCaller), "tables", Entity.TABLE, tables);
    Audience gaining = new Audience(client(toCaller), "tables", Entity.TABLE, tables);
    awaitVectorSearchAgreesWithThePermissionCheck(losing, Set.copyOf(tables));
    awaitVectorSearchAgreesWithThePermissionCheck(gaining, Set.of());

    patch("dataProducts", dataProduct, Inherited.DOMAINS, refs(to, Entity.DOMAIN));

    awaitVectorSearchAgreesWithThePermissionCheck(gaining, Set.copyOf(tables));
    awaitVectorSearchAgreesWithThePermissionCheck(losing, Set.of());
  }

  /**
   * A domain rename rewrites the domain names its assets carry, and the policy conditions that name
   * the domain or a sub-domain follow it. The chunks of an asset in the domain and of one in a
   * sub-domain must follow too: a caller denied the renamed domain must not find its asset, and a
   * caller allowed only the renamed sub-domain must still find its asset, and the sub-domain
   * itself, whose own name changes with its parent's.
   */
  @Test
  void aDomainRenameReachesTheChunksOfItsAssetsAndThoseOfItsSubDomains(TestNamespace ns)
      throws Exception {
    String top = domain(ns, "rn_top");
    String sub = domain(ns, "rn_sub", fqnOf("/v1/domains/", top), null);
    String denied =
        user(
            ns, "rn_dom_denied", "matchAnyDomain('" + fqnOf("/v1/domains/", top) + "')", List.of());
    String onlySub =
        user(
            ns,
            "rn_dom_only_sub",
            "!matchAnyDomain('" + fqnOf("/v1/domains/", sub) + "')",
            List.of());
    String schemaFqn = schema(ns, null, null);
    String inTop = table(ns, schemaFqn, "rn_in_top", Inherited.DOMAINS, refs(top, Entity.DOMAIN));
    String inSub = table(ns, schemaFqn, "rn_in_sub", Inherited.DOMAINS, refs(sub, Entity.DOMAIN));
    List<String> tables = List.of(inTop, inSub);
    awaitChunks(tables);
    List<Audience> audiences =
        List.of(
            new Audience(client(denied), "tables", Entity.TABLE, tables),
            new Audience(client(onlySub), "tables", Entity.TABLE, tables),
            new Audience(SdkClients.adminClient(), "tables", Entity.TABLE, tables),
            new Audience(client(onlySub), "domains", Entity.DOMAIN, List.of(sub)));
    List<Set<String>> expected =
        List.of(Set.of(inSub), Set.of(inSub), Set.copyOf(tables), Set.of(sub));
    awaitChunks(List.of(sub));
    awaitEach(audiences, expected);

    rename("domains", top, ns.shortPrefix("rn_top_renamed"));

    awaitEach(audiences, expected);
  }

  /**
   * After a domain rename the sub-domain below it has a new name of its own, which the access
   * filter reads on its chunks. When its chunks cannot be embedded again, the rename still writes
   * the new name over them, so a caller allowed only the renamed sub-domain still finds it. A
   * retry of the sub-domain, as a failed rewrite of its chunks queues, writes the new name over
   * chunks that still hold the old one.
   */
  @Test
  void aSubDomainWhoseChunksCannotBeEmbeddedAfterItsParentsRenameTakesItsNewName(TestNamespace ns)
      throws Exception {
    final String top = domain(ns, "rf_top");
    final String sub = domain(ns, "rf_sub", fqnOf(DOMAINS_PATH, top), null);
    final String oldSubFqn = fqnOf(DOMAINS_PATH, sub);
    final String onlySub =
        user(ns, "rf_dom_only_sub", "!matchAnyDomain('" + oldSubFqn + "')", List.of());
    final Audience audience = new Audience(client(onlySub), "domains", Entity.DOMAIN, List.of(sub));
    awaitChunks(List.of(sub));
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(sub));
    provider.refuseTextHolding(ns.shortPrefix("rf_sub"));
    try {
      rename("domains", top, ns.shortPrefix("rf_top_renamed"));

      final String newSubFqn = fqnOf(DOMAINS_PATH, sub);
      assertNotEquals(oldSubFqn, newSubFqn, "the sub-domain takes a new name");
      awaitEveryChunkNamed(sub, newSubFqn);
      awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(sub));

      nameEveryChunkWithAStaleHeader(sub, oldSubFqn);
      SearchIndexRetryQueue.enqueue(
          sub, newSubFqn, Entity.DOMAIN, "the rewrite of the sub-domain's chunks failed");

      awaitEveryChunkNamed(sub, newSubFqn);
      awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(sub));
    } finally {
      provider.refuseTextHolding(null);
    }
  }

  /** What a rename renames: a tag, a classification (every tag under it), or a glossary term. */
  enum Renamed {
    TAG,
    CLASSIFICATION,
    GLOSSARY_TERM
  }

  /**
   * A tag, classification or glossary-term rename rewrites the labels on the assets that carry it,
   * and the policy conditions that name it follow. The chunks of a tagged asset must follow too: a
   * caller denied the label must not find the asset after the rename, and a caller allowed only by
   * the label must still find it.
   */
  @ParameterizedTest
  @EnumSource(Renamed.class)
  void aLabelRenameReachesTheChunksOfTheAssetsThatCarryIt(Renamed renamed, TestNamespace ns)
      throws Exception {
    String label;
    JsonNode labels;
    String renamedCollection;
    String renamedId;
    if (renamed == Renamed.GLOSSARY_TERM) {
      String glossary = glossary(ns);
      String term = glossaryTerm(ns, glossary, "rn_term");
      label = fqnOf("/v1/glossaryTerms/", term);
      labels = labels(label, "Glossary");
      renamedCollection = "glossaryTerms";
      renamedId = term;
    } else {
      String classification = classification(ns);
      label = classification + ".allow";
      labels = tags(label);
      renamedCollection = renamed == Renamed.TAG ? "tags" : "classifications";
      renamedId =
          renamed == Renamed.TAG
              ? idOf("/v1/tags/name/" + label)
              : idOf("/v1/classifications/name/" + classification);
    }
    String denied = user(ns, "rn_lbl_denied", "matchAnyTag('" + label + "')", List.of());
    String onlyLabel = user(ns, "rn_lbl_only", "!matchAnyTag('" + label + "')", List.of());
    String schemaFqn = schema(ns, null, null);
    String tagged = table(ns, schemaFqn, "rn_tagged", Inherited.TAGS, labels);
    String plain = table(ns, schemaFqn, "rn_plain", null, null);
    List<String> tables = List.of(tagged, plain);
    awaitChunks(tables);
    List<Audience> audiences =
        List.of(
            new Audience(client(denied), "tables", Entity.TABLE, tables),
            new Audience(client(onlyLabel), "tables", Entity.TABLE, tables),
            new Audience(SdkClients.adminClient(), "tables", Entity.TABLE, tables));
    List<Set<String>> expected = List.of(Set.of(plain), Set.of(tagged), Set.copyOf(tables));
    awaitEach(audiences, expected);

    rename(renamedCollection, renamedId, ns.shortPrefix("rn_renamed"));

    awaitEach(audiences, expected);
  }

  /**
   * A test case on a column inherits the column's tags. A tag added to that column must reach the
   * test case's chunks: the caller allowed only by the tag finds it, and the caller denied by the
   * other tag no longer does.
   */
  @Test
  void aColumnTagChangeReachesTheChunksOfTheTestCasesOnTheColumn(TestNamespace ns)
      throws Exception {
    String classification = classification(ns);
    String onlyAllow =
        user(ns, "tc_col_only", "!matchAnyTag('" + classification + ".allow')", List.of());
    String denied =
        user(ns, "tc_col_denied", "matchAnyTag('" + classification + ".other')", List.of());
    String schemaFqn = schema(ns, null, null);
    String table = table(ns, schemaFqn, "tc_col_table", null, null);
    String testCase = testCase(ns, fqnOf("/v1/tables/", table), "id");
    awaitChunks(List.of(testCase));
    Audience gaining = testCases(client(onlyAllow), testCase);
    Audience losing = testCases(client(denied), testCase);
    Audience admin = testCases(SdkClients.adminClient(), testCase);
    awaitVectorSearchAgreesWithThePermissionCheck(gaining, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(losing, Set.of(testCase));

    ArrayNode labels = (ArrayNode) tags(classification + ".allow");
    labels.addAll((ArrayNode) tags(classification + ".other"));
    patchPath("tables", table, "/columns/0/tags", labels);

    awaitVectorSearchAgreesWithThePermissionCheck(gaining, Set.of(testCase));
    awaitVectorSearchAgreesWithThePermissionCheck(losing, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(admin, Set.of(testCase));
  }

  /**
   * A column whose type changes is recorded as deleted and added again, not as a change of its
   * tags. When the same update gives it other tags, the tags its test case inherits change, and the
   * test case's chunks must follow.
   */
  @Test
  void aColumnWhoseTypeAndTagsChangeTogetherReachesTheChunksOfItsTestCases(TestNamespace ns)
      throws Exception {
    String classification = classification(ns);
    String onlyAllow =
        user(ns, "tc_type_only", "!matchAnyTag('" + classification + ".allow')", List.of());
    String denied =
        user(ns, "tc_type_denied", "matchAnyTag('" + classification + ".other')", List.of());
    String schemaFqn = schema(ns, null, null);
    String table = table(ns, schemaFqn, "tc_type_table", null, null);
    String testCase = testCase(ns, fqnOf("/v1/tables/", table), "id");
    awaitChunks(List.of(testCase));
    patchPath("tables", table, "/columns/0/tags", tags(classification + ".other"));
    Audience gaining = testCases(client(onlyAllow), testCase);
    Audience losing = testCases(client(denied), testCase);
    awaitVectorSearchAgreesWithThePermissionCheck(gaining, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(losing, Set.of());

    ArrayNode operations = MAPPER.createArrayNode();
    operations
        .addObject()
        .put("op", "replace")
        .put("path", "/columns/0/dataType")
        .put("value", "INT");
    operations
        .addObject()
        .put("op", "replace")
        .put("path", "/columns/0/tags")
        .set("value", tags(classification + ".allow"));
    applyPatch("tables", table, operations);

    awaitVectorSearchAgreesWithThePermissionCheck(gaining, Set.of(testCase));
    awaitVectorSearchAgreesWithThePermissionCheck(losing, Set.of(testCase));
  }

  /**
   * A test case inherits the reviewers of its test suites, and vector search checks each test-case
   * hit against the test case. Adding the caller as a reviewer of the suite must let a caller
   * allowed only as a reviewer find the test case, and removing them must hide it again, total
   * included.
   */
  @Test
  void aTestSuiteReviewerChangeReachesTheChunksOfItsTestCases(TestNamespace ns) throws Exception {
    String reviewer = user(ns, "tc_reviewer", "!isReviewer()", List.of());
    String schemaFqn = schema(ns, null, null);
    String table = table(ns, schemaFqn, "tc_rev_table", null, null);
    String testCase = testCase(ns, fqnOf("/v1/tables/", table), null);
    awaitChunks(List.of(testCase));
    String suite =
        get("/v1/tables/" + table + "?fields=testSuite").path("testSuite").path("id").asText();
    Audience audience = testCases(client(reviewer), testCase);
    Audience admin = testCases(SdkClients.adminClient(), testCase);
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of());

    patchPath("dataQuality/testSuites", suite, "/reviewers", refs(idOfUser(reviewer), Entity.USER));

    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(testCase));

    patchPath("dataQuality/testSuites", suite, "/reviewers", MAPPER.createArrayNode());

    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(admin, Set.of(testCase));
  }

  /**
   * A glossary term's chunks carry the reviewers it inherits from its glossary and parent terms. A
   * change of only the glossary's reviewers must reach the terms at every level, and a change of
   * only a term's reviewers the terms below it.
   */
  @Test
  void aGlossaryOrTermReviewerChangeReachesTheChunksOfTheTermsBelowIt(final TestNamespace ns)
      throws Exception {
    final String glossaryReviewer = user(ns, "gl_reviewer", null, List.of());
    final String termReviewer = user(ns, "term_reviewer", null, List.of());
    final String glossaryFqn = glossary(ns);
    final String glossary = get("/v1/glossaries/name/" + glossaryFqn).path("id").asText();
    final String term = glossaryTerm(ns, glossaryFqn, "rev_term");
    final String child = childGlossaryTerm(ns, glossaryFqn, fqnOf("/v1/glossaryTerms/", term));
    awaitChunks(List.of(term, child));

    patchPath("glossaries", glossary, "/reviewers", reviewersIncludingEditor(glossaryReviewer));

    awaitChunksHoldReviewer(term, idOfUser(glossaryReviewer), true);
    awaitChunksHoldReviewer(child, idOfUser(glossaryReviewer), true);

    patchPath("glossaryTerms", term, "/reviewers", reviewersIncludingEditor(termReviewer));

    awaitChunksHoldReviewer(child, idOfUser(termReviewer), true);

    patchPath("glossaryTerms", term, "/reviewers", MAPPER.createArrayNode());

    awaitChunksHoldReviewer(child, idOfUser(termReviewer), false);
    awaitChunksHoldReviewer(child, idOfUser(glossaryReviewer), true);

    patchPath("glossaries", glossary, "/reviewers", MAPPER.createArrayNode());

    awaitChunksHoldReviewer(term, idOfUser(glossaryReviewer), false);
    awaitChunksHoldReviewer(child, idOfUser(glossaryReviewer), false);
  }

  /**
   * A domain's owners reach every level of its sub-domains that has none of its own, and the data
   * products of those sub-domains. An owner change on the top domain must reach the chunks of a
   * sub-domain two levels down and of a data product in it, in both directions.
   */
  @Test
  void aDomainOwnerChangeReachesEveryLevelOfSubDomainsAndTheirDataProducts(TestNamespace ns)
      throws Exception {
    String caller = user(ns, "nested_caller", "!isOwner()", List.of());
    String other = user(ns, "nested_other", null, List.of());
    String top = domain(ns, "nested_top", null, refs(idOfUser(other), Entity.USER));
    String sub = domain(ns, "nested_sub", fqnOf("/v1/domains/", top), null);
    String subSub = domain(ns, "nested_subsub", fqnOf("/v1/domains/", sub), null);
    String dataProduct = dataProduct(ns, subSub);
    awaitChunks(List.of(sub, subSub, dataProduct));
    Audience domains = new Audience(client(caller), "domains", Entity.DOMAIN, List.of(sub, subSub));
    Audience products =
        new Audience(client(caller), "dataProducts", Entity.DATA_PRODUCT, List.of(dataProduct));
    awaitVectorSearchAgreesWithThePermissionCheck(domains, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(products, Set.of());

    patch("domains", top, Inherited.OWNERS, refs(idOfUser(caller), Entity.USER));

    awaitVectorSearchAgreesWithThePermissionCheck(domains, Set.of(sub, subSub));
    awaitVectorSearchAgreesWithThePermissionCheck(products, Set.of(dataProduct));

    patch("domains", top, Inherited.OWNERS, refs(idOfUser(other), Entity.USER));

    awaitVectorSearchAgreesWithThePermissionCheck(domains, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(products, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(
        new Audience(SdkClients.adminClient(), "domains", Entity.DOMAIN, List.of(sub, subSub)),
        Set.of(sub, subSub));
  }

  /**
   * Deleting a domain removes it from the assets that carry it, and deletes its sub-domains with
   * it. The chunks of an asset in a deleted nested domain lose that domain while an asset of the
   * surviving parent keeps the parent; deleting the parent then clears its asset too. Domains
   * created again under the same names hold none of those assets, so a caller denied the
   * recreated names finds both assets.
   */
  @Test
  void aDeletedDomainLeavesNoNameInTheChunksAndOneCreatedAgainHoldsNothing(TestNamespace ns)
      throws Exception {
    String top = domain(ns, DELETED_TOP);
    String topFqn = fqnOf(DOMAINS_PATH, top);
    String sub = domain(ns, DELETED_SUB, topFqn, null);
    String subFqn = fqnOf(DOMAINS_PATH, sub);
    String subSub = domain(ns, DELETED_SUB_SUB, subFqn, null);
    String subSubFqn = fqnOf(DOMAINS_PATH, subSub);
    String schemaFqn = schema(ns, null, null);
    String inTop = table(ns, schemaFqn, "del_in_top", Inherited.DOMAINS, refs(top, Entity.DOMAIN));
    String inSubSub =
        table(ns, schemaFqn, "del_in_subsub", Inherited.DOMAINS, refs(subSub, Entity.DOMAIN));
    awaitChunks(List.of(inTop, inSubSub));

    delete(DOMAINS_PATH + sub);

    awaitNoChunkHolds(inSubSub, subSubFqn);
    assertTrue(heldNames(inTop).contains(topFqn), "the surviving parent keeps its asset");

    delete(DOMAINS_PATH + top);

    awaitNoChunkHolds(inTop, topFqn);
    String recreatedTop = domain(ns, DELETED_TOP);
    String recreatedSub = domain(ns, DELETED_SUB, fqnOf(DOMAINS_PATH, recreatedTop), null);
    domain(ns, DELETED_SUB_SUB, fqnOf(DOMAINS_PATH, recreatedSub), null);
    String denied =
        user(
            ns,
            "del_dom_denied",
            "matchAnyDomain('" + topFqn + "', '" + subSubFqn + "')",
            List.of());
    List<String> tables = List.of(inTop, inSubSub);
    awaitVectorSearchAgreesWithThePermissionCheck(
        new Audience(client(denied), TABLES, Entity.TABLE, tables), Set.copyOf(tables));
  }

  /** What a delete removes from the assets: a tag, the same soft-deleted, or a glossary term. */
  enum Deleted {
    TAG,
    SOFT_DELETED_TAG,
    GLOSSARY_TERM
  }

  /**
   * Deleting a tag or a glossary term removes its label from the assets that carry it, on the asset
   * and on its columns. No chunk of a tagged asset may keep the label; after a hard delete, a label
   * created again under the same name is on no asset, so a caller denied it finds the asset.
   */
  @ParameterizedTest
  @EnumSource(Deleted.class)
  void aDeletedLabelLeavesNoNameInTheChunksAndOneCreatedAgainHoldsNothing(
      Deleted deleted, TestNamespace ns) throws Exception {
    String label;
    String deletePath;
    Runnable recreate;
    JsonNode labels;
    if (deleted == Deleted.GLOSSARY_TERM) {
      String glossary = glossary(ns);
      String term = glossaryTerm(ns, glossary, DELETED_TERM);
      label = fqnOf("/v1/glossaryTerms/", term);
      labels = labels(label, "Glossary");
      deletePath = "/v1/glossaryTerms/" + term + HARD_DELETE;
      recreate = () -> createOrFail(() -> glossaryTerm(ns, glossary, DELETED_TERM));
    } else {
      String classification = classification(ns);
      label = classification + ".allow";
      labels = tags(label);
      String tag = idOf("/v1/tags/name/" + label);
      deletePath = "/v1/tags/" + tag + (deleted == Deleted.TAG ? HARD_DELETE : "");
      recreate = () -> createOrFail(() -> tag(classification, "allow"));
    }
    String schemaFqn = schema(ns, null, null);
    String tagged = table(ns, schemaFqn, "del_tagged", Inherited.TAGS, labels);
    patchPath(TABLES, tagged, "/columns/0/tags", labels);
    awaitChunks(List.of(tagged));
    Awaitility.await("the chunks hold the label")
        .atMost(WAIT)
        .until(() -> heldNames(tagged).contains(label));

    delete(deletePath);

    awaitNoChunkHolds(tagged, label);
    if (deleted != Deleted.SOFT_DELETED_TAG) {
      recreate.run();
      String denied = user(ns, "del_lbl_denied", "matchAnyTag('" + label + "')", List.of());
      awaitVectorSearchAgreesWithThePermissionCheck(
          new Audience(client(denied), TABLES, Entity.TABLE, List.of(tagged)), Set.of(tagged));
    }
  }

  /**
   * A test case inherits the reviewers of every test suite it belongs to, logical ones included.
   * Adding it to a logical suite with a reviewer, removing it, and deleting the suite must each
   * reach its chunks: a caller allowed only as a reviewer finds it exactly while it is in the
   * suite.
   */
  @Test
  void aLogicalSuiteMembershipChangeReachesTheChunksOfTheTestCase(TestNamespace ns)
      throws Exception {
    String reviewer = user(ns, "ls_reviewer", "!isReviewer()", List.of());
    String schemaFqn = schema(ns, null, null);
    String table = table(ns, schemaFqn, "ls_table", null, null);
    String testCase = testCase(ns, fqnOf("/v1/tables/", table), null);
    awaitChunks(List.of(testCase));
    String suite = logicalSuite(ns);
    patchPath(TEST_SUITES, suite, "/reviewers", refs(idOfUser(reviewer), Entity.USER));
    Audience audience = testCases(client(reviewer), testCase);
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of());

    final String reviewerId = idOfUser(reviewer);
    addToLogicalSuite(suite, testCase);

    awaitChunksHoldReviewer(testCase, reviewerId, true);
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(testCase));

    delete("/v1/dataQuality/testCases/logicalTestCases/" + suite + "/" + testCase);

    awaitChunksHoldReviewer(testCase, reviewerId, false);
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of());

    addToLogicalSuite(suite, testCase);
    awaitChunksHoldReviewer(testCase, reviewerId, true);
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(testCase));
    delete("/v1/" + TEST_SUITES + "/" + suite + HARD_DELETE);

    awaitChunksHoldReviewer(testCase, reviewerId, false);
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of());
    awaitVectorSearchAgreesWithThePermissionCheck(
        testCases(SdkClients.adminClient(), testCase), Set.of(testCase));
  }

  private void awaitEach(List<Audience> audiences, List<Set<String>> expected) {
    for (int i = 0; i < audiences.size(); i++) {
      awaitVectorSearchAgreesWithThePermissionCheck(audiences.get(i), expected.get(i));
    }
  }

  /**
   * A test case's item endpoint checks ViewTests on its table, while vector search checks each hit
   * against the test case, with what it inherits from its column and suites; the audience is asked
   * about the test case itself.
   */
  private static Audience testCases(OpenMetadataClient caller, String testCase) {
    return new Audience(caller, null, Entity.TEST_CASE, List.of(testCase));
  }

  /**
   * The entities the caller may view by the permission check are {@code expected}, and vector
   * search returns exactly those, with a total that counts only their chunks, also on a page of
   * one. Every chunk of every entity carries the access fields its header records, so no chunk of a
   * set whose header was rewritten keeps older values.
   */
  private void awaitVectorSearchAgreesWithThePermissionCheck(
      Audience audience, Set<String> expected) {
    Awaitility.await("the permission check settles")
        .atMost(WAIT)
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(() -> assertEquals(expected, viewable(audience)));
    awaitVectorSearchReturns(audience, expected);
  }

  /**
   * Vector search returns exactly {@code expected}, with a total that counts only their chunks, and
   * every chunk carries its header's access fields.
   */
  private void awaitVectorSearchReturns(Audience audience, Set<String> expected) {
    Awaitility.await("vector search agrees with the permission check")
        .atMost(WAIT)
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              assertEquals(expected, vectorHits(audience, PAGE).parents(), "returned entities");
              assertEquals(
                  chunkCount(expected), vectorHits(audience, 1).total(), "total on a page of 1");
              audience.ids().forEach(this::assertEveryChunkCarriesItsHeadersAccessFields);
            });
  }

  private record VectorPage(Set<String> parents, long total) {}

  private VectorPage vectorHits(Audience audience, int size) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("query", QUERY);
    body.put("size", size);
    body.put("k", 100);
    body.put("threshold", 0.0);
    ObjectNode filters = body.putObject("filters");
    filters.putArray("entityType").add(audience.entityType());
    ArrayNode parents = filters.putArray("parentId");
    audience.ids().forEach(parents::add);
    JsonNode response =
        MAPPER.readTree(
            audience
                .caller()
                .getHttpClient()
                .executeForString(HttpMethod.POST, "/v1/search/vector/query", body.toString()));
    Set<String> returned = new LinkedHashSet<>();
    response.path("hits").forEach(hit -> returned.add(hit.path("parentId").asText()));
    return new VectorPage(returned, response.path("totalHits").asLong());
  }

  /**
   * By the entity's item endpoint, or, for an audience without a collection, by the caller's
   * ViewBasic permission on the entity itself, which is what vector search checks per hit.
   */
  private static Set<String> viewable(Audience audience) {
    return audience.ids().stream()
        .filter(
            id ->
                audience.collection() == null
                    ? mayViewBasic(audience.caller(), audience.entityType(), id)
                    : canView(audience.caller(), "/v1/" + audience.collection() + "/" + id))
        .collect(Collectors.toSet());
  }

  private static boolean mayViewBasic(OpenMetadataClient caller, String entityType, String id) {
    boolean allowed = false;
    try {
      JsonNode permission =
          MAPPER.readTree(
              caller
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET, "/v1/permissions/" + entityType + "/" + id, null));
      for (JsonNode operation : permission.path("permissions")) {
        if ("ViewBasic".equals(operation.path("operation").asText())) {
          allowed = "allow".equalsIgnoreCase(operation.path("access").asText());
        }
      }
    } catch (Exception refused) {
      allowed = false;
    }
    return allowed;
  }

  private static boolean canView(OpenMetadataClient caller, String path) {
    boolean viewable;
    try {
      caller.getHttpClient().executeForString(HttpMethod.GET, path, null);
      viewable = true;
    } catch (Exception refused) {
      viewable = false;
    }
    return viewable;
  }

  private long chunkCount(Set<String> parentIds) {
    return parentIds.stream().mapToLong(id -> chunk(id, 0).path("chunkCount").asLong()).sum();
  }

  private void assertEveryChunkCarriesItsHeadersAccessFields(String parentId) {
    JsonNode header = chunk(parentId, 0);
    int count = header.path("chunkCount").asInt();
    assertTrue(count >= 3, parentId + " has several chunks, so the other chunks are updated");
    for (int i = 1; i < count; i++) {
      JsonNode other = chunk(parentId, i);
      for (String field : List.of("owners", "domains", "tags", "policyTags")) {
        assertEquals(
            valueOf(header, field), valueOf(other, field), parentId + "_" + i + " " + field);
      }
    }
  }

  /** Every chunk of the entity is there and carries {@code fqn} as the entity's own name. */
  private void awaitEveryChunkNamed(String parentId, String fqn) {
    Awaitility.await(parentId + " has every chunk named " + fqn)
        .atMost(WAIT)
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              final int count = chunk(parentId, 0).path("chunkCount").asInt();
              assertTrue(count >= 3, parentId + " has several chunks");
              for (int i = 0; i < count; i++) {
                assertEquals(
                    fqn,
                    chunk(parentId, i).path("fullyQualifiedName").asText(),
                    parentId + "_" + i);
              }
            });
  }

  /**
   * Puts {@code fqn} back on every chunk of the entity and clears the access fingerprint of its
   * header, as a rewrite that failed part way leaves them.
   */
  private void nameEveryChunkWithAStaleHeader(String parentId, String fqn) throws Exception {
    final ObjectNode body = MAPPER.createObjectNode();
    body.putObject("query").putObject("term").put("parentId", parentId);
    final ObjectNode script = body.putObject("script");
    script.put("lang", "painless");
    script.put(
        "source",
        "ctx._source.fullyQualifiedName = params.fqn; ctx._source.accessFingerprint = null;");
    script.putObject("params").put("fqn", fqn);
    service.executeGenericRequest(
        "POST",
        "/" + service.getChunkIndexName() + "/_update_by_query?refresh=true&conflicts=proceed",
        body.toString());
    awaitEveryChunkNamed(parentId, fqn);
  }

  /** Every chunk of the entity is there and none holds {@code name} in an access field. */
  private void awaitNoChunkHolds(String parentId, String name) {
    Awaitility.await(parentId + " has no chunk that holds " + name)
        .atMost(WAIT)
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              int count = chunk(parentId, 0).path("chunkCount").asInt();
              assertTrue(count >= 3, parentId + " has several chunks");
              for (int i = 0; i < count; i++) {
                assertFalse(
                    namesIn(chunk(parentId, i)).contains(name), parentId + "_" + i + " " + name);
              }
            });
  }

  /** Every chunk of the entity holds, or none holds, the reviewer among its reviewers. */
  private void awaitChunksHoldReviewer(String parentId, String reviewerId, boolean held) {
    Awaitility.await(parentId + (held ? " holds reviewer " : " holds no reviewer ") + reviewerId)
        .atMost(WAIT)
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              final int count = chunk(parentId, 0).path("chunkCount").asInt();
              assertTrue(count >= 1, parentId + " has chunks");
              for (int i = 0; i < count; i++) {
                final Set<String> reviewers = new LinkedHashSet<>();
                chunk(parentId, i)
                    .path(REVIEWERS)
                    .forEach(r -> reviewers.add(r.path("id").asText()));
                assertEquals(held, reviewers.contains(reviewerId), parentId + "_" + i);
              }
            });
  }

  /** The names the access fields of the entity's header hold. */
  private Set<String> heldNames(String parentId) {
    return namesIn(chunk(parentId, 0));
  }

  private static Set<String> namesIn(JsonNode chunk) {
    Set<String> names = new LinkedHashSet<>();
    CHUNK_ACCESS_NAME_FIELDS.forEach(field -> collectText(chunk.path(field), names));
    return names;
  }

  private static void collectText(JsonNode node, Set<String> names) {
    if (node.isTextual()) {
      names.add(node.asText());
    } else {
      node.forEach(child -> collectText(child, names));
    }
  }

  private static JsonNode valueOf(JsonNode chunk, String field) {
    JsonNode value = chunk.path(field);
    return value.isMissingNode() || value.isNull() || value.isEmpty() ? null : value;
  }

  private JsonNode chunk(String parentId, int index) {
    try {
      return MAPPER
          .readTree(
              service.executeGenericRequest(
                  "GET",
                  "/" + service.getChunkIndexName() + "/_doc/" + parentId + "_" + index,
                  null))
          .path("_source");
    } catch (Exception e) {
      throw new IllegalStateException("Could not read chunk " + index + " of " + parentId, e);
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Fixtures: a restricted caller, a schema with two tables that inherit the field and one with a
  // value of its own.
  // ---------------------------------------------------------------------------------------------

  private Fixture fixture(TestNamespace ns, Change change) throws Exception {
    Values values = values(ns, change.field());
    JsonNode schemaValue = change.grants() ? values.hidden() : values.visible();
    JsonNode ownValue = change.grants() ? values.hiddenOwn() : values.visible();
    String schemaFqn = schema(ns, change.field(), schemaValue);
    String schemaId = idOf("/v1/databaseSchemas/name/" + schemaFqn);
    List<String> inheriting =
        List.of(
            table(ns, schemaFqn, "inherits_a", null, null),
            table(ns, schemaFqn, "inherits_b", null, null));
    String own = table(ns, schemaFqn, "own_value", change.field(), ownValue);
    awaitChunks(List.of(inheriting.get(0), inheriting.get(1), own));
    return new Fixture(
        values.caller(), schemaId, inheriting, own, values.visible(), values.hidden());
  }

  /** The caller, and the values of the field it may view, may not view, and a child's own. */
  private record Values(
      OpenMetadataClient caller, JsonNode visible, JsonNode hidden, JsonNode hiddenOwn) {}

  private Values values(TestNamespace ns, Inherited field) throws Exception {
    return switch (field) {
      case OWNERS -> {
        String caller = user(ns, "owner_caller", "!isOwner()", List.of());
        String other = user(ns, "other_owner", null, List.of());
        JsonNode hidden = refs(idOfUser(other), Entity.USER);
        yield new Values(client(caller), refs(idOfUser(caller), Entity.USER), hidden, hidden);
      }
      case DOMAINS -> {
        String visible = domain(ns, "visible");
        String hidden = domain(ns, "hidden");
        String caller =
            user(ns, "domain_caller", "!hasDomain()", List.of(fqnOf("/v1/domains/", visible)));
        JsonNode hiddenRefs = refs(hidden, Entity.DOMAIN);
        yield new Values(client(caller), refs(visible, Entity.DOMAIN), hiddenRefs, hiddenRefs);
      }
      case TAGS -> {
        String classification = classification(ns);
        String caller =
            user(ns, "tag_caller", "!matchAnyTag('" + classification + ".allow')", List.of());
        yield new Values(
            client(caller),
            tags(classification + ".allow"),
            MAPPER.createArrayNode(),
            tags(classification + ".other"));
      }
    };
  }

  private static String schema(TestNamespace ns, Inherited field, JsonNode value) throws Exception {
    // Short names: a table's test suite is named after the table's full name, which must fit.
    DatabaseService databaseService =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("svc"), ns);
    Database database =
        DatabaseTestFactory.createWithName(
            databaseService.getFullyQualifiedName(), ns.shortPrefix("db"));
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix("schema"));
    body.put("database", database.getFullyQualifiedName());
    if (field != null) {
      body.set(fieldName(field), createValue(field, value));
    }
    return post("/v1/databaseSchemas", body).path("fullyQualifiedName").asText();
  }

  private static String table(
      TestNamespace ns, String schemaFqn, String name, Inherited field, JsonNode value)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix(name));
    body.put("databaseSchema", schemaFqn);
    body.put("description", "orders ledger table " + name + LONG_TEXT);
    ObjectNode column = body.putArray("columns").addObject();
    column.put("name", "id");
    column.put("dataType", "BIGINT");
    if (field != null) {
      body.set(fieldName(field), createValue(field, value));
    }
    return post("/v1/tables", body).path("id").asText();
  }

  /** Create requests take domains by FQN; patches take references. */
  private static JsonNode createValue(Inherited field, JsonNode value) {
    JsonNode created = value;
    if (field == Inherited.DOMAINS) {
      ArrayNode fqns = MAPPER.createArrayNode();
      value.forEach(ref -> fqns.add(fqnOf("/v1/domains/", ref.path("id").asText())));
      created = fqns;
    }
    return created;
  }

  private static String fieldName(Inherited field) {
    return field.name().toLowerCase(Locale.ROOT);
  }

  private static void patch(String collection, String id, Inherited field, JsonNode value)
      throws Exception {
    patchPath(collection, id, "/" + fieldName(field), value);
  }

  private static void patchPath(String collection, String id, String path, JsonNode value)
      throws Exception {
    ArrayNode operations = MAPPER.createArrayNode();
    operations.addObject().put("op", "add").put("path", path).set("value", value);
    applyPatch(collection, id, operations);
  }

  private static void applyPatch(String collection, String id, ArrayNode operations)
      throws Exception {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/" + collection + "/" + id, operations.toString(), JSON_PATCH);
  }

  private static void rename(String collection, String id, String name) throws Exception {
    ArrayNode operations = MAPPER.createArrayNode();
    operations.addObject().put("op", "replace").put("path", "/name").put("value", name);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/" + collection + "/" + id, operations.toString(), JSON_PATCH);
  }

  /** A glossary, by its fully qualified name. */
  private static String glossary(TestNamespace ns) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix("glossary"));
    body.put("description", "vector chunk parent change");
    return post("/v1/glossaries", body).path("fullyQualifiedName").asText();
  }

  /** A glossary term, by its id. */
  private static String glossaryTerm(TestNamespace ns, String glossaryFqn, String name)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix(name));
    body.put("glossary", glossaryFqn);
    body.put("description", "vector chunk parent change");
    return post("/v1/glossaryTerms", body).path("id").asText();
  }

  private static String childGlossaryTerm(
      final TestNamespace ns, final String glossaryFqn, final String parentFqn) throws Exception {
    final ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix("rev_child"));
    body.put("glossary", glossaryFqn);
    body.put("parent", parentFqn);
    body.put("description", "vector chunk parent change");
    return post("/v1/glossaryTerms", body).path("id").asText();
  }

  /**
   * A test case with a long description, on a column of the table when {@code column} is given, on
   * the table otherwise; by its id. Creating it puts it in the table's test suite.
   */
  private static String testCase(TestNamespace ns, String tableFqn, String column)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix(column == null ? "table_test" : "column_test"));
    body.put("description", "orders ledger test" + LONG_TEXT);
    ArrayNode parameters = body.putArray("parameterValues");
    if (column == null) {
      body.put("entityLink", "<#E::table::" + tableFqn + ">");
      body.put("testDefinition", "tableRowCountToEqual");
      parameters.addObject().put("name", "value").put("value", "100");
    } else {
      body.put("entityLink", "<#E::table::" + tableFqn + "::columns::" + column + ">");
      body.put("testDefinition", "columnValuesToBeNotNull");
    }
    return post("/v1/dataQuality/testCases", body).path("id").asText();
  }

  /** A data product of the domain with a long description, by its id. */
  private static String dataProduct(TestNamespace ns, String domainId) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix("nested_dp"));
    body.put("description", "orders ledger data product" + LONG_TEXT);
    body.putArray("domains").add(fqnOf("/v1/domains/", domainId));
    return post("/v1/dataProducts", body).path("id").asText();
  }

  private static String article(TestNamespace ns, String name, String domainFqn, String parentId)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix(name));
    body.put("pageType", "Article");
    body.put("description", "orders ledger article " + name + LONG_TEXT);
    body.putObject("page");
    body.putArray("domains").add(domainFqn);
    if (parentId != null) {
      body.putObject("parent").put("id", parentId).put("type", Entity.PAGE);
    }
    return post("/v1/contextCenter/pages", body).path("id").asText();
  }

  private static String user(
      TestNamespace ns, String name, String denyCondition, List<String> domainFqns)
      throws Exception {
    String userName = ns.shortPrefix(name).toLowerCase(Locale.ROOT);
    ObjectNode user = MAPPER.createObjectNode();
    user.put("name", userName);
    user.put("email", userName + "@open-metadata.org");
    if (denyCondition != null) {
      user.putArray("roles").add(role(ns, name, denyCondition));
    }
    ArrayNode domains = user.putArray("domains");
    domainFqns.forEach(domains::add);
    post("/v1/users", user);
    return userName;
  }

  /** Allows viewing everything, then denies it where {@code denyCondition} holds. */
  private static String role(TestNamespace ns, String name, String denyCondition) throws Exception {
    ObjectNode policy = MAPPER.createObjectNode();
    policy.put("name", ns.shortPrefix(name + "_policy"));
    ArrayNode rules = policy.putArray("rules");
    ObjectNode allow = rules.addObject();
    allow.put("name", "allowView");
    allow.putArray("resources").add("All");
    allow.putArray("operations").add("ViewAll");
    allow.put("effect", "allow");
    ObjectNode deny = rules.addObject();
    deny.put("name", "denyView");
    deny.putArray("resources").add("All");
    deny.putArray("operations").add("ViewAll");
    deny.put("effect", "deny");
    deny.put("condition", denyCondition);
    String policyFqn = post("/v1/policies", policy).path("fullyQualifiedName").asText();
    ObjectNode role = MAPPER.createObjectNode();
    role.put("name", ns.shortPrefix(name + "_role"));
    role.putArray("policies").add(policyFqn);
    return post("/v1/roles", role).path("id").asText();
  }

  private static String domain(TestNamespace ns, String name) throws Exception {
    return domain(ns, name, null, null);
  }

  private static String domain(TestNamespace ns, String name, String parentFqn, JsonNode owners)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix(name));
    body.put("domainType", "Aggregate");
    body.put("description", "orders ledger domain " + name + LONG_TEXT);
    if (parentFqn != null) {
      body.put("parent", parentFqn);
    }
    if (owners != null) {
      body.set("owners", owners);
    }
    return post("/v1/domains", body).path("id").asText();
  }

  private static String dataProduct(TestNamespace ns, String domainId, List<JsonNode> assets)
      throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix("dp"));
    body.put("description", "vector chunk parent change");
    body.putArray("domains").add(fqnOf("/v1/domains/", domainId));
    JsonNode created = post("/v1/dataProducts", body);
    ObjectNode bulk = MAPPER.createObjectNode();
    ArrayNode refs = bulk.putArray("assets");
    assets.forEach(refs::add);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/dataProducts/" + created.path("fullyQualifiedName").asText() + "/assets/add",
            bulk.toString());
    return created.path("id").asText();
  }

  private static String classification(TestNamespace ns) throws Exception {
    String name = ns.shortPrefix("cls");
    ObjectNode classification = MAPPER.createObjectNode();
    classification.put("name", name);
    classification.put("description", "vector chunk parent change");
    post("/v1/classifications", classification);
    for (String tag : List.of("allow", "other")) {
      tag(name, tag);
    }
    return name;
  }

  private static String tag(String classification, String name) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", name);
    body.put("classification", classification);
    body.put("description", "vector chunk parent change");
    return post("/v1/tags", body).path("id").asText();
  }

  /** A logical test suite, by its id. */
  private static String logicalSuite(TestNamespace ns) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix("logical_suite"));
    body.put("description", "vector chunk parent change");
    return post("/v1/" + TEST_SUITES, body).path("id").asText();
  }

  private static void addToLogicalSuite(String suite, String testCase) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("testSuiteId", suite);
    body.putArray("testCaseIds").add(testCase);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT, "/v1/dataQuality/testCases/logicalTestCases", body.toString());
  }

  private static void delete(String path) throws Exception {
    SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.DELETE, path, null);
  }

  /** A creation the test cannot go on without; a refused one fails the test. */
  @FunctionalInterface
  private interface Creation {
    String create() throws Exception;
  }

  private static void createOrFail(Creation creation) {
    try {
      creation.create();
    } catch (Exception e) {
      throw new IllegalStateException("Could not create the entity again", e);
    }
  }

  // The approval workflow can reindex a term with stale reviewers during the next patch.
  // Including the editor lets it auto-approve without moving the term into review.
  private static ArrayNode reviewersIncludingEditor(final String reviewer) throws Exception {
    final ArrayNode reviewers = refs(idOfUser(reviewer), Entity.USER);
    reviewers.addObject().put("id", idOfUser("admin")).put("type", Entity.USER);
    return reviewers;
  }

  private static ArrayNode refs(String id, String type) {
    ArrayNode refs = MAPPER.createArrayNode();
    refs.addObject().put("id", id).put("type", type);
    return refs;
  }

  private static JsonNode tags(String tagFqn) {
    return labels(tagFqn, "Classification");
  }

  private static JsonNode labels(String tagFqn, String source) {
    ArrayNode tags = MAPPER.createArrayNode();
    tags.addObject()
        .put("tagFQN", tagFqn)
        .put("source", source)
        .put("labelType", "Manual")
        .put("state", "Confirmed");
    return tags;
  }

  private static OpenMetadataClient client(String userName) {
    return SdkClients.createClient(userName, userName + "@open-metadata.org", new String[] {});
  }

  private static String idOfUser(String userName) throws Exception {
    return idOf("/v1/users/name/" + userName);
  }

  private static String idOf(String path) throws Exception {
    return get(path).path("id").asText();
  }

  private static String fqnOf(String collection, String id) {
    try {
      return get(collection + id).path("fullyQualifiedName").asText();
    } catch (Exception e) {
      throw new IllegalStateException("Could not read " + collection + id, e);
    }
  }

  private static JsonNode get(String path) throws Exception {
    return MAPPER.readTree(
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, path, null));
  }

  private static void put(String path, ObjectNode body) throws Exception {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, path, body.toString());
  }

  private static JsonNode post(String path, ObjectNode body) throws Exception {
    return MAPPER.readTree(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.POST, path, body.toString()));
  }

  // ---------------------------------------------------------------------------------------------
  // The test's vector service.
  // ---------------------------------------------------------------------------------------------

  private void awaitChunks(List<String> tables) {
    Awaitility.await("every table has its chunks")
        .atMost(WAIT)
        .pollInterval(Duration.ofMillis(500))
        .until(() -> tables.stream().allMatch(this::hasChunks));
  }

  private boolean hasChunks(String tableId) {
    boolean stored;
    try {
      JsonNode doc =
          MAPPER.readTree(
              service.executeGenericRequest(
                  "GET", "/" + service.getChunkIndexName() + "/_doc/" + tableId + "_0", null));
      stored = doc.path("found").asBoolean();
    } catch (Exception notYet) {
      stored = false;
    }
    return stored;
  }

  private Object swap(String fieldName, Object value) throws ReflectiveOperationException {
    Field field = SearchRepository.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    Object previous = field.get(search);
    field.set(search, value);
    return previous;
  }

  private static AbstractVectorIndexService vectorServiceOverTheServersCluster(
      SearchRepository search, HashedWordsProvider provider) {
    String chunkIndex = CHUNK_INDEX_PREFIX + UUID.randomUUID().toString().substring(0, 8);
    ChunkIndexCleanup cleanup =
        new ChunkIndexCleanup(
            new RepositoryLiveEntities(), FreeLease::new, pass -> {}, (period, check) -> {});
    return search.getSearchConfiguration().getSearchType() == SearchType.OPENSEARCH
        ? new OpenSearchVectorService(
            ((OpenSearchClient) search.getSearchClient()).getNewClient(), provider, cleanup) {
          @Override
          public String getChunkIndexName() {
            return chunkIndex;
          }

          @Override
          public String getIndexAlias() {
            return chunkIndex + "_alias";
          }
        }
        : new ElasticSearchVectorService(
            ((ElasticSearchClient) search.getSearchClient()).getNewClient(), provider, cleanup) {
          @Override
          public String getChunkIndexName() {
            return chunkIndex;
          }

          @Override
          public String getIndexAlias() {
            return chunkIndex + "_alias";
          }
        };
  }
}
