package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.SdkClients;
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
 * The parents are a schema (its tables), a domain (its sub-domains) and a data product moved to
 * another domain (its assets and the tables of a schema among them). Every child has several
 * chunks, and every chunk must carry what its header records.
 *
 * <p>A folder is a parent too: its domain reaches the documents in its sub-folders.
 *
 * <p>The server has no embedding provider here, so each test builds the vector service over the
 * server's cluster with a provider that hashes words into a small vector, puts it and its handler
 * in place of the server's, and keeps its chunks in an index of its own. It changes server-wide
 * state, so it runs alone and puts everything back after each test.
 */
@Isolated
@ExtendWith(TestNamespaceExtension.class)
class VectorChunkParentChangeIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Duration WAIT = Duration.ofSeconds(90);
  private static final String CHUNK_INDEX_PREFIX = "vector_chunk_parent_change_it_";
  private static final String QUERY = "orders ledger";
  private static final String LONG_TEXT = " orders ledger entry".repeat(400);
  private static final String DRIVE = "contextCenter/drive/";
  private static final int PAGE = 50;
  private static final int DIMENSION = 32;
  private static final RequestOptions JSON_PATCH =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  private SearchRepository search;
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

  /** Words hashed into a small vector, so a query shares dimensions with the text it names. */
  private static final class HashedWordsProvider extends EmbeddingClient {
    @Override
    protected float[] doEmbed(String text) {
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
    service = vectorServiceOverTheServersCluster(search);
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
   * A top folder's domain reaches the documents in its sub-folders, two levels below the change; a
   * document with a domain of its own keeps it.
   */
  @Test
  void aTopFoldersDomainChangeReachesTheChunksOfDocumentsInItsSubFolders(TestNamespace ns)
      throws Exception {
    String from = domain(ns, "folder_from");
    String to = domain(ns, "folder_to");
    String caller = user(ns, "folder_caller", "!hasDomain()", List.of(fqnOf("/v1/domains/", to)));
    JsonNode top = folder(ns, "top", null, refs(from, Entity.DOMAIN));
    JsonNode sub = folder(ns, "sub", top.path("fullyQualifiedName").asText(), null);
    String inTop = document(ns, "in_top", top, null);
    String inSub = document(ns, "in_sub", sub, null);
    String ownDomain = document(ns, "own_domain", sub, refs(from, Entity.DOMAIN));
    List<String> documents = List.of(inTop, inSub, ownDomain);
    awaitChunks(documents);
    Audience audience =
        new Audience(client(caller), DRIVE + "files", Entity.CONTEXT_FILE, documents);
    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of());

    patch(DRIVE + "folders", top.path("id").asText(), Inherited.DOMAINS, refs(to, Entity.DOMAIN));

    awaitVectorSearchAgreesWithThePermissionCheck(audience, Set.of(inTop, inSub));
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

  private static Set<String> viewable(Audience audience) {
    return audience.ids().stream()
        .filter(id -> canView(audience.caller(), "/v1/" + audience.collection() + "/" + id))
        .collect(Collectors.toSet());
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
    DatabaseService databaseService = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = DatabaseTestFactory.create(ns, databaseService.getFullyQualifiedName());
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix("schema"));
    body.put("database", database.getFullyQualifiedName());
    body.set(fieldName(field), createValue(field, value));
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

  private static JsonNode folder(
      TestNamespace ns, String name, String parentFqn, JsonNode domainRefs) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix(name));
    if (parentFqn != null) {
      body.put("parent", parentFqn);
    }
    if (domainRefs != null) {
      body.set("domains", createValue(Inherited.DOMAINS, domainRefs));
    }
    return post("/v1/" + DRIVE + "folders", body);
  }

  /** A document's chunks come from its file's text, so the text is set as extraction would. */
  private static String document(
      TestNamespace ns, String name, JsonNode folder, JsonNode domainRefs) throws Exception {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("name", ns.shortPrefix(name));
    body.put("folder", folder.path("fullyQualifiedName").asText());
    body.put("processingStatus", "Uploaded");
    if (domainRefs != null) {
      body.set("domains", createValue(Inherited.DOMAINS, domainRefs));
    }
    String id = post("/v1/" + DRIVE + "files", body).path("id").asText();
    ArrayNode text = MAPPER.createArrayNode();
    text.addObject()
        .put("op", "add")
        .put("path", "/extractedText")
        .put("value", "orders ledger document " + name + LONG_TEXT);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/" + DRIVE + "files/" + id, text.toString(), JSON_PATCH);
    return id;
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
    ArrayNode operations = MAPPER.createArrayNode();
    operations.addObject().put("op", "add").put("path", "/" + fieldName(field)).set("value", value);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/" + collection + "/" + id, operations.toString(), JSON_PATCH);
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
      ObjectNode body = MAPPER.createObjectNode();
      body.put("name", tag);
      body.put("classification", name);
      body.put("description", "vector chunk parent change");
      post("/v1/tags", body);
    }
    return name;
  }

  private static JsonNode refs(String id, String type) {
    ArrayNode refs = MAPPER.createArrayNode();
    refs.addObject().put("id", id).put("type", type);
    return refs;
  }

  private static JsonNode tags(String tagFqn) {
    ArrayNode tags = MAPPER.createArrayNode();
    tags.addObject()
        .put("tagFQN", tagFqn)
        .put("source", "Classification")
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
      SearchRepository search) {
    String chunkIndex = CHUNK_INDEX_PREFIX + UUID.randomUUID().toString().substring(0, 8);
    ChunkIndexCleanup cleanup =
        new ChunkIndexCleanup(
            new RepositoryLiveEntities(), FreeLease::new, pass -> {}, (period, check) -> {});
    return search.getSearchConfiguration().getSearchType() == SearchType.OPENSEARCH
        ? new OpenSearchVectorService(
            ((OpenSearchClient) search.getSearchClient()).getNewClient(),
            new HashedWordsProvider(),
            cleanup) {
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
            ((ElasticSearchClient) search.getSearchClient()).getNewClient(),
            new HashedWordsProvider(),
            cleanup) {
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
