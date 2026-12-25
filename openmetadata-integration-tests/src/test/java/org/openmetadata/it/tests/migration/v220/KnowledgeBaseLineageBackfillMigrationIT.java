package org.openmetadata.it.tests.migration.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.JdbiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;
import org.openmetadata.service.migration.utils.v220.KnowledgeBaseLineageBackfill;

/**
 * Released versions kept an AI application's knowledge bases in its JSON alone. The 2.2.0 step draws
 * the edges the server now keeps and counts them in the domain and data product rollups.
 *
 * <p>The step runs on a scratch database holding a copy of this test's own rows, where the lineage
 * a released version left is then written, so its full walk visits this test's application alone.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class KnowledgeBaseLineageBackfillMigrationIT {

  private static final int UPSTREAM = Relationship.UPSTREAM.ordinal();
  private static final String RELATIONSHIPS = "entity_relationship";
  private static final String APPLICATIONS = "ai_application_entity";
  private static final String TABLES = "table_entity";
  private static final String CONTAINERS = "storage_container_entity";
  private static final String DATA_PRODUCTS = "data_product_entity";

  @Test
  void addsTheMissingEdgesAndCountsThemInTheRollups(TestNamespace ns) {
    Domain sources = domain(ns, "sources");
    Domain assistants = domain(ns, "assistants");
    DataProduct documents = dataProduct(ns, "documents", sources);
    DataProduct chat = dataProduct(ns, "chat", assistants);
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    Table policies = table(ns, schema, "policies", sources, documents);
    Table drawn = table(ns, schema, "drawn", sources, documents);
    Container archived = container(ns, "archived");
    EntityReference missing =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE);
    AIApplication application =
        SdkClients.adminClient()
            .aiApplications()
            .create(
                new CreateAIApplication()
                    .withName(ns.prefix("assistant"))
                    .withApplicationType(ApplicationType.Chatbot)
                    .withDomains(List.of(assistants.getFullyQualifiedName()))
                    .withDataProducts(List.of(chat.getFullyQualifiedName()))
                    .withKnowledgeBases(
                        List.of(
                            missing,
                            policies.getEntityReference(),
                            drawn.getEntityReference(),
                            archived.getEntityReference())));
    SdkClients.adminClient().containers().delete(archived.getId().toString());

    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(
              scratch, RELATIONSHIPS, APPLICATIONS, TABLES, CONTAINERS, DATA_PRODUCTS);
          copy(scratch, APPLICATIONS, "id", application);
          copy(scratch, TABLES, "id", policies, drawn);
          copy(scratch, CONTAINERS, "id", archived);
          copy(scratch, DATA_PRODUCTS, "id", documents, chat);
          copy(scratch, RELATIONSHIPS, "fromId", documents, chat);
          scratch.execute("DELETE FROM entity_relationship WHERE relation = ?", UPSTREAM);
          store(scratch, drawn, application, "{\"source\":\"Manual\",\"description\":\"drawn\"}");
          store(scratch, sources, assistants, "{\"source\":\"ChildAssets\",\"assetEdges\":1}");
          store(scratch, documents, chat, "{\"source\":\"ChildAssets\",\"assetEdges\":1}");

          assertEquals(2, KnowledgeBaseLineageBackfill.migrate(scratch, ScratchDatabase.dialect()));

          Map<String, LineageDetails> upstream = upstreamOf(scratch, application);
          assertEquals(
              Map.of(
                  policies.getId().toString(), LineageDetails.Source.KNOWLEDGE_BASE_LINEAGE,
                  drawn.getId().toString(), LineageDetails.Source.MANUAL,
                  archived.getId().toString(), LineageDetails.Source.KNOWLEDGE_BASE_LINEAGE),
              upstream.entrySet().stream()
                  .collect(
                      Collectors.toMap(Map.Entry::getKey, edge -> edge.getValue().getSource())));
          assertEquals("drawn", upstream.get(drawn.getId().toString()).getDescription());
          assertEquals(
              2,
              upstreamOf(scratch, assistants).get(sources.getId().toString()).getAssetEdges(),
              "the domain rollup counts the added edge");
          assertEquals(
              2,
              upstreamOf(scratch, chat).get(documents.getId().toString()).getAssetEdges(),
              "the data product rollup counts the added edge");
          assertEquals(
              0,
              KnowledgeBaseLineageBackfill.migrate(scratch, ScratchDatabase.dialect()),
              "a second run has nothing to add");
        });
  }

  /** A retry adds no edge that is already stored, so kept edges would never be counted. */
  @Test
  void aFailedRecountKeepsNoEdges(TestNamespace ns) {
    Domain domain = domain(ns, "sources");
    DataProduct documents = dataProduct(ns, "documents", domain);
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    Table policies = table(ns, schema, "policies", domain, documents);
    String application = UUID.randomUUID().toString();

    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, RELATIONSHIPS, APPLICATIONS, TABLES);
          copy(scratch, TABLES, "id", policies);
          storeApplication(
              scratch,
              application,
              "[{\"id\":\"%s\",\"type\":\"table\"}]".formatted(policies.getId()));

          assertThrows(
              JdbiException.class,
              () -> KnowledgeBaseLineageBackfill.migrate(scratch, ScratchDatabase.dialect()),
              "the recount has no data product table to read");
          assertEquals(0, storedRelationships(scratch));

          ScratchTables.create(scratch, DATA_PRODUCTS);
          assertEquals(1, KnowledgeBaseLineageBackfill.migrate(scratch, ScratchDatabase.dialect()));
        });
  }

  @Test
  void anEntryThatNamesNoAssetGetsNoEdge() {
    String id = UUID.randomUUID().toString();
    String knowledgeBases =
        "[{\"type\":\"table\",\"fullyQualifiedName\":\"legacy\"},{\"id\":\"%s\"},"
                .formatted(UUID.randomUUID())
            + "{\"id\":\"%s\",\"type\":\"retiredType\"},".formatted(UUID.randomUUID())
            + "{\"id\":\"%s\",\"type\":\"aiApplication\"}]".formatted(id);

    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, RELATIONSHIPS, APPLICATIONS, TABLES);
          storeApplication(scratch, id, knowledgeBases);
          storeApplication(scratch, UUID.randomUUID().toString(), "null");

          assertEquals(0, KnowledgeBaseLineageBackfill.migrate(scratch, ScratchDatabase.dialect()));

          assertEquals(0, storedRelationships(scratch));
        });
  }

  private static int storedRelationships(Handle scratch) {
    return scratch
        .createQuery("SELECT COUNT(*) FROM entity_relationship")
        .mapTo(Integer.class)
        .one();
  }

  private static void storeApplication(Handle scratch, String id, String knowledgeBases) {
    scratch
        .createUpdate(
            "INSERT INTO ai_application_entity (fqnHash, json) VALUES (:id, CAST(:json AS JSON))")
        .bind("id", id)
        .bind(
            "json",
            ("{\"id\":\"%s\",\"name\":\"%s\",\"updatedAt\":0,\"updatedBy\":\"admin\","
                    + "\"knowledgeBases\":%s}")
                .formatted(id, id, knowledgeBases))
        .execute();
  }

  private static void copy(
      Handle scratch, String table, String column, EntityInterface<?>... entities) {
    ScratchTables.copyRows(
        scratch,
        table,
        column,
        Stream.of(entities).map(entity -> entity.getId().toString()).toList());
  }

  private static void store(
      Handle scratch, EntityInterface<?> from, EntityInterface<?> to, String details) {
    scratch
        .createUpdate(
            "INSERT INTO entity_relationship"
                + " (fromId, toId, fromEntity, toEntity, relation, relationType, json)"
                + " VALUES (:from, :to, :fromType, :toType, :upstream, '', CAST(:json AS JSON))")
        .bind("from", from.getId().toString())
        .bind("to", to.getId().toString())
        .bind("fromType", from.getEntityReference().getType())
        .bind("toType", to.getEntityReference().getType())
        .bind("upstream", UPSTREAM)
        .bind("json", details)
        .execute();
  }

  /** The stored details of every lineage edge into the entity, by the ID of its upstream end. */
  private static Map<String, LineageDetails> upstreamOf(Handle scratch, EntityInterface<?> to) {
    return scratch
        .createQuery(
            "SELECT fromId, json FROM entity_relationship"
                + " WHERE toId = :to AND relation = :upstream")
        .bind("to", to.getId().toString())
        .bind("upstream", UPSTREAM)
        .map(
            (rs, ctx) ->
                Map.entry(
                    rs.getString(1), JsonUtils.readValue(rs.getString(2), LineageDetails.class)))
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static Domain domain(TestNamespace ns, String name) {
    return ns.trackRoot(
        Entity.DOMAIN,
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix(name))
                    .withDescription("Knowledge base lineage")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)));
  }

  private static DataProduct dataProduct(TestNamespace ns, String name, Domain domain) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix(name))
                .withDescription("Knowledge base lineage")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static Table table(
      TestNamespace ns, String schema, String name, Domain domain, DataProduct dataProduct) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix(name))
                .withDatabaseSchema(schema)
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDataProducts(List.of(dataProduct.getFullyQualifiedName()))
                .withColumns(List.of(new ColumnBuilder("id", "BIGINT").build())));
  }

  private static Container container(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .containers()
        .create(
            new CreateContainer()
                .withName(ns.prefix(name))
                .withService(StorageServiceTestFactory.createS3(ns).getFullyQualifiedName()));
  }
}
