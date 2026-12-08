package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration.SearchType;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.fluent.Tables;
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
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.VectorEmbeddingHandler;
import org.openmetadata.service.search.vector.VectorIndexService.DeletedEntityChunksRemoved;
import org.openmetadata.service.search.vector.client.EmbeddingClient;

/**
 * The deletes of a real server against the chunk index of its own cluster and the entities of its
 * own database. A recursive delete sends its descendants no delete event, so only a server shows
 * that their chunks still go: the vector handler is registered on the server's lifecycle
 * dispatcher, the service tree is deleted through the API, and the sweep reads the database.
 *
 * <p>The server has no embedding provider here, so this test builds the vector service over the
 * server's cluster with one that returns a fixed vector, and puts its handler in place of whatever
 * vector handler the server has, as a server does. Other tests in the same JVM may have left one
 * registered, or created the server's chunk index with another dimension, so the service keeps its
 * chunks in an index of its own, and each test puts back the handler it found and deletes that
 * index. The handler is the server's, so the classes that replace it share a lock.
 */
@ResourceLock(
    value = SharedResourceLocks.VECTOR_LIFECYCLE_HANDLER,
    mode = ResourceAccessMode.READ_WRITE)
@ExtendWith(TestNamespaceExtension.class)
class VectorChunkServerDeleteIT {
  private static final String CHUNK_INDEX_PREFIX = "vector_chunk_server_delete_it_";
  private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(30);
  private static final String LONG_TEXT = "word ".repeat(940);

  private AbstractVectorIndexService service;
  private VectorEmbeddingHandler handler;
  private Optional<EntityLifecycleEventHandler> handlerFound;

  /** Returns one vector for any text. */
  private static final class FixedProvider extends EmbeddingClient {
    @Override
    protected float[] doEmbed(String text) {
      return new float[] {0.5f, 0.25f, 0.125f};
    }

    @Override
    public int getDimension() {
      return 3;
    }

    @Override
    public String getModelId() {
      return "vector-chunk-server-delete";
    }
  }

  /** The lease of a cluster with one server. */
  private static final class FreeLease implements ChunkSetHealRunner.Lease {
    @Override
    public boolean tryAcquire() {
      return true;
    }

    @Override
    public void release() {
      // Nothing else waits for it.
    }
  }

  private record Tree(DatabaseService service, List<Table> tables) {}

  @BeforeEach
  void putThisTestsVectorHandlerOnTheServer() {
    EntityLifecycleEventDispatcher dispatcher = EntityLifecycleEventDispatcher.getInstance();
    service = vectorServiceOverTheServersCluster(Entity.getSearchRepository());
    handler = new VectorEmbeddingHandler(service);
    handlerFound =
        dispatcher.getHandlers().stream()
            .filter(h -> handler.getHandlerName().equals(h.getHandlerName()))
            .findFirst();
    dispatcher.replaceHandler(handler);
  }

  @AfterEach
  void leaveTheServerAsItWasFound() {
    EntityLifecycleEventDispatcher dispatcher = EntityLifecycleEventDispatcher.getInstance();
    if (handlerFound != null) {
      handlerFound.ifPresentOrElse(
          dispatcher::replaceHandler, () -> dispatcher.unregisterHandler(handler.getHandlerName()));
      handlerFound = null;
    }
    if (service != null) {
      service.executeGenericRequest(
          "DELETE", "/" + service.getChunkIndexName() + "?ignore_unavailable=true", null);
      service = null;
    }
  }

  @Test
  void aRecursiveHardDeleteOfAServiceDeletesItsTablesChunks(TestNamespace ns) {
    Tree tree = serviceWithTables(ns);
    tree.tables().forEach(this::writeChunks);
    assertEquals(3, storedChunkIds(tree.tables().getLast()).size(), "the long table has 3 chunks");

    SdkClients.adminClient()
        .databaseServices()
        .delete(id(tree.service()), Map.of("recursive", "true", "hardDelete", "true"));

    awaitChunks("the hard-deleted tables lose their chunks", tree.tables(), false);
  }

  @Test
  void aRecursiveSoftDeleteDeletesTheTablesChunksAndARestoreBringsThemBack(TestNamespace ns) {
    Tree tree = serviceWithTables(ns);
    tree.tables().forEach(this::writeChunks);

    SdkClients.adminClient()
        .databaseServices()
        .delete(id(tree.service()), Map.of("recursive", "true"));
    awaitChunks("the soft-deleted tables lose their chunks", tree.tables(), false);

    SdkClients.adminClient().databaseServices().restore(id(tree.service()));
    awaitChunks("the restored tables get their chunks back", tree.tables(), true);
    // A restore writes chunk 0 before the others, so the long table can briefly hold one chunk.
    Awaitility.await("the long table gets its 3 chunks back")
        .atMost(CLEANUP_TIMEOUT)
        .pollInterval(Duration.ofMillis(200))
        .until(() -> storedChunkIds(tree.tables().getLast()).size() == 3);
  }

  /**
   * Deletes made while no handler removed chunks, by an earlier release or a server that missed
   * them, leave chunks behind. The sweep asks the database which of their entities are still live:
   * a hard-deleted table is gone, a soft-deleted one does not count as live, a live one keeps its
   * chunks.
   */
  @Test
  void theSweepRemovesTheChunksOfTablesTheDatabaseHoldsDeletedOrNotAtAll(TestNamespace ns)
      throws IOException {
    Tree tree = serviceWithTables(ns);
    Table hardDeleted = tree.tables().get(0);
    Table softDeleted = tree.tables().get(1);
    Table live = table(ns, schemaFqn(hardDeleted), "refunds", "Refunds issued");
    List.of(hardDeleted, softDeleted, live).forEach(this::writeChunks);
    EntityLifecycleEventDispatcher.getInstance().unregisterHandler(handler.getHandlerName());

    SdkClients.adminClient()
        .tables()
        .delete(id(hardDeleted), Map.of("hardDelete", "true", "recursive", "true"));
    SdkClients.adminClient().tables().delete(id(softDeleted));
    assertFalse(storedChunkIds(hardDeleted).isEmpty(), "no handler removed the chunks");
    refresh();
    forgetThatTheIndexWasSwept();

    Optional<DeletedEntityChunksRemoved> removed =
        service.removeChunksOfDeletedEntities(new RepositoryLiveEntities());

    assertTrue(removed.isPresent(), "the sweep finished and recorded its pass");
    assertEquals(Set.of(), storedChunkIds(hardDeleted));
    assertEquals(Set.of(), storedChunkIds(softDeleted));
    assertEquals(1, storedChunkIds(live).size());
  }

  /** A vector service over the server's cluster whose chunk index and alias are its own. */
  private static AbstractVectorIndexService vectorServiceOverTheServersCluster(
      SearchRepository search) {
    String chunkIndex = CHUNK_INDEX_PREFIX + UUID.randomUUID().toString().substring(0, 8);
    ChunkIndexCleanup cleanup =
        new ChunkIndexCleanup(
            new RepositoryLiveEntities(), FreeLease::new, pass -> {}, (period, check) -> {});
    return search.getSearchConfiguration().getSearchType() == SearchType.OPENSEARCH
        ? new OpenSearchVectorService(
            ((OpenSearchClient) search.getSearchClient()).getNewClient(),
            new FixedProvider(),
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
            new FixedProvider(),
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

  private static Tree serviceWithTables(TestNamespace ns) {
    DatabaseService databaseService = DatabaseServiceTestFactory.createPostgres(ns);
    Database database = DatabaseTestFactory.create(ns, databaseService.getFullyQualifiedName());
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    Table orders = table(ns, schema.getFullyQualifiedName(), "orders", "Orders placed online");
    Table ledger = table(ns, schema.getFullyQualifiedName(), "ledger", LONG_TEXT);
    return new Tree(databaseService, List.of(orders, ledger));
  }

  private static Table table(TestNamespace ns, String schemaFqn, String name, String description) {
    return Tables.create()
        .name(ns.prefix(name))
        .inSchema(schemaFqn)
        .withDescription(description)
        .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))
        .execute();
  }

  private void writeChunks(Table table) {
    assertTrue(
        service.writeEntityChunks(
            id(table), VectorDocBuilder.fromEntity(table, service.getEmbeddingClient()), null),
        "the chunks of " + table.getName() + " are written");
  }

  private void awaitChunks(String description, List<Table> tables, boolean present) {
    Awaitility.await(description)
        .atMost(CLEANUP_TIMEOUT)
        .pollInterval(Duration.ofMillis(200))
        .until(() -> tables.stream().allMatch(t -> storedChunkIds(t).isEmpty() != present));
  }

  private Set<String> storedChunkIds(Table table) {
    List<String> ids = IntStream.range(0, 5).mapToObj(i -> id(table) + "_" + i).toList();
    JsonNode docs =
        JsonUtils.readTree(
                service.executeGenericRequest(
                    "POST",
                    "/" + service.getChunkIndexName() + "/_mget?_source=false",
                    JsonUtils.pojoToJson(Map.of("ids", ids))))
            .path("docs");
    Set<String> stored = new HashSet<>();
    docs.forEach(
        doc -> {
          if (doc.path("found").asBoolean(false)) {
            stored.add(doc.path("_id").asText());
          }
        });
    return stored;
  }

  private void refresh() {
    service.executeGenericRequest("POST", "/" + service.getChunkIndexName() + "/_refresh", null);
  }

  /**
   * A chunk index created empty records the sweep from the start. A mapping update replaces the
   * metadata whole, which clears the record here to stand for an index an earlier release wrote.
   */
  private void forgetThatTheIndexWasSwept() {
    String target =
        JsonUtils.readTree(
                service.executeGenericRequest(
                    "GET", "/" + service.getChunkIndexName() + "/_alias", null))
            .fieldNames()
            .next();
    int docVersion =
        JsonUtils.readTree(service.executeGenericRequest("GET", "/" + target + "/_mapping", null))
            .path(target)
            .path("mappings")
            .path("_meta")
            .path("chunkDocVersion")
            .asInt();
    service.executeGenericRequest(
        "PUT", "/" + target + "/_mapping", "{\"_meta\":{\"chunkDocVersion\":" + docVersion + "}}");
  }

  private static String schemaFqn(Table table) {
    return table.getDatabaseSchema().getFullyQualifiedName();
  }

  private static String id(Table table) {
    return table.getId().toString();
  }

  private static String id(DatabaseService databaseService) {
    return databaseService.getId().toString();
  }
}
