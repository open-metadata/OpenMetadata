package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.StorageServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIApplication;
import org.openmetadata.schema.api.data.CreateContainer;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;

/**
 * The server keeps one lineage edge from every knowledge base an AI application lists into the
 * application, whichever client writes the application.
 * ADR:2026-12-09-the-server-draws-lineage-from-an-ai-applications-knowledge-bases
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AIApplicationKnowledgeBaseLineageIT {

  private static final LineageDetails.Source SERVER_SOURCE =
      LineageDetails.Source.KNOWLEDGE_BASE_LINEAGE;
  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void creatingAnApplicationDrawsAnEdgeFromEachKnowledgeBase(TestNamespace ns) {
    String schema = schema(ns);
    Table policies = table(ns, schema, "policies");
    Container documents = container(ns, "documents");

    AIApplication application =
        application(ns, "assistant", policies.getEntityReference(), documents.getEntityReference());

    assertEquals(
        Map.of(policies.getId(), SERVER_SOURCE, documents.getId(), SERVER_SOURCE),
        edgeSources(application));
  }

  @Test
  void edgesFollowKnowledgeBasesAddedAndRemovedByPatch(TestNamespace ns) {
    String schema = schema(ns);
    Table kept = table(ns, schema, "kept");
    Table removed = table(ns, schema, "removed");
    Table added = table(ns, schema, "added");
    AIApplication application =
        application(ns, "assistant", kept.getEntityReference(), removed.getEntityReference());

    setKnowledgeBases(application, kept, added);

    assertEquals(
        Map.of(kept.getId(), SERVER_SOURCE, added.getId(), SERVER_SOURCE),
        edgeSources(application));
  }

  @Test
  void edgesFollowKnowledgeBasesReplacedByPut(TestNamespace ns) throws Exception {
    String schema = schema(ns);
    Table before = table(ns, schema, "before");
    Table after = table(ns, schema, "after");
    AIApplication application = application(ns, "assistant", before.getEntityReference());

    CreateAIApplication replaced =
        create(application.getName()).withKnowledgeBases(List.of(after.getEntityReference()));
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, "/v1/aiApplications", replaced, null);

    assertEquals(Map.of(after.getId(), SERVER_SOURCE), edgeSources(application));
  }

  @Test
  void anEdgeAnotherWriterDrewIsNeitherReplacedNorRemoved(TestNamespace ns) {
    String schema = schema(ns);
    Table listed = table(ns, schema, "listed");
    Table drawn = table(ns, schema, "drawn");
    AIApplication application = application(ns, "assistant", listed.getEntityReference());
    addLineage(drawn, application, new LineageDetails().withDescription("drawn by hand"));

    setKnowledgeBases(application, listed, drawn);
    LineageDetails whileListed = details(application, drawn);
    setKnowledgeBases(application, listed);

    assertEquals(LineageDetails.Source.MANUAL, whileListed.getSource());
    assertEquals("drawn by hand", whileListed.getDescription());
    assertEquals(LineageDetails.Source.MANUAL, details(application, drawn).getSource());
  }

  @Test
  void aKnowledgeBaseThatDoesNotExistLeavesTheOthersTheirEdges(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    EntityReference missing = new EntityReference().withId(UUID.randomUUID()).withType("table");

    AIApplication application =
        application(ns, "assistant", missing, policies.getEntityReference());

    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  @Test
  void anApplicationMissingItsEdgeGetsItAtItsNextSave(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "policies");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    Entity.getCollectionDAO()
        .relationshipDAO()
        .delete(
            policies.getId(),
            Entity.TABLE,
            application.getId(),
            Entity.AI_APPLICATION,
            Relationship.UPSTREAM.ordinal());

    AIApplication fetched =
        SdkClients.adminClient().aiApplications().get(application.getId().toString());
    fetched.setDescription("saved again with the same knowledge bases");
    SdkClients.adminClient().aiApplications().update(application.getId(), fetched);

    assertEquals(Map.of(policies.getId(), SERVER_SOURCE), edgeSources(application));
  }

  @Test
  void theApplicationsSearchLineageShowsItsKnowledgeBase(TestNamespace ns) {
    Table policies = table(ns, schema(ns), "searched");
    AIApplication application = application(ns, "assistant", policies.getEntityReference());
    OpenMetadataClient client = SdkClients.adminClient();
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("fqn", application.getFullyQualifiedName())
            .queryParam("type", Entity.AI_APPLICATION)
            .queryParam("upstreamDepth", "1")
            .queryParam("downstreamDepth", "0")
            .build();

    Awaitility.await("the application's upstream search lineage holds its knowledge base")
        .atMost(Duration.ofSeconds(60))
        .ignoreExceptions()
        .until(() -> searchLineageNodes(client, options).has(policies.getFullyQualifiedName()));
  }

  private static JsonNode searchLineageNodes(OpenMetadataClient client, RequestOptions options)
      throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/lineage/getLineage", null, options);
    return MAPPER.readTree(response).path("nodes");
  }

  private static void setKnowledgeBases(AIApplication application, Table... knowledgeBases) {
    AIApplication fetched =
        SdkClients.adminClient().aiApplications().get(application.getId().toString());
    fetched.setKnowledgeBases(
        List.of(knowledgeBases).stream().map(Table::getEntityReference).toList());
    SdkClients.adminClient().aiApplications().update(application.getId(), fetched);
  }

  private static void addLineage(Table from, AIApplication to, LineageDetails details) {
    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())
                        .withLineageDetails(details)));
  }

  private static Map<UUID, LineageDetails.Source> edgeSources(AIApplication application) {
    return edges(application).stream()
        .collect(
            Collectors.toMap(
                EntityRelationshipRecord::getId,
                edge -> JsonUtils.readValue(edge.getJson(), LineageDetails.class).getSource()));
  }

  private static LineageDetails details(AIApplication application, Table knowledgeBase) {
    EntityRelationshipRecord edge =
        edges(application).stream()
            .filter(record -> record.getId().equals(knowledgeBase.getId()))
            .findFirst()
            .orElse(null);
    assertNotNull(edge, "an edge from the knowledge base to the application is expected");
    return JsonUtils.readValue(edge.getJson(), LineageDetails.class);
  }

  private static List<EntityRelationshipRecord> edges(AIApplication application) {
    return Entity.getCollectionDAO()
        .relationshipDAO()
        .findFrom(application.getId(), Entity.AI_APPLICATION, Relationship.UPSTREAM.ordinal());
  }

  private static String schema(TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
  }

  private static Table table(TestNamespace ns, String schema, String name) {
    return TableTestFactory.createSimpleWithName(ns.prefix(name), ns, schema);
  }

  private static Container container(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .containers()
        .create(
            new CreateContainer()
                .withName(ns.prefix(name))
                .withService(StorageServiceTestFactory.createS3(ns).getFullyQualifiedName()));
  }

  private static CreateAIApplication create(String name) {
    return new CreateAIApplication().withName(name).withApplicationType(ApplicationType.Chatbot);
  }

  private static AIApplication application(
      TestNamespace ns, String name, EntityReference... knowledgeBases) {
    return SdkClients.adminClient()
        .aiApplications()
        .create(create(ns.prefix(name)).withKnowledgeBases(List.of(knowledgeBases)));
  }
}
