/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.openmetadata.it.util.SearchDocs.awaitDocAsserted;

import es.co.elastic.clients.transport.rest5_client.low_level.Request;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DriveServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateAIFrameworkControl;
import org.openmetadata.schema.api.ai.CreateAIGovernanceFramework;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateDirectory;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.CreateOntology;
import org.openmetadata.schema.api.data.CreateOntologyChangeSet;
import org.openmetadata.schema.api.data.CreateOntologyConcept;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.ai.AIFrameworkControl;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Children keep a copy of their parent's reference in their stored JSON (#38939). Renaming the
 * parent must show the new display name on the child in GET and in list, the bulk path search
 * reindex reads. The child is never written after the rename: writing it re-stores the parent
 * reference from the current parent and would hide a stale read.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class StoredParentReferenceIT {
  private static final String ONTOLOGY_NAMESPACE = "https://example.org/ontology/";
  private static final String PAGE_LIMIT = "1000";
  private static final String TABLE_INDEX = "table_search_index";
  // NamespaceCleanup has no route for these types, so the tests delete them themselves.
  private static final String ONTOLOGIES = "/v1/ontologies";
  private static final String AI_FRAMEWORK_CONTROLS = "/v1/aiFrameworkControls";
  private static final String AI_GOVERNANCE_FRAMEWORKS = "/v1/aiGovernanceFrameworks";

  @Test
  void tableSearchDocShowsRenamedParentsAfterReindex(TestNamespace ns) throws IOException {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String schemaDisplayName = ns.prefix("reindexedSchema");
    String databaseDisplayName = ns.prefix("reindexedDatabase");
    renameParents(client, table, schemaDisplayName, databaseDisplayName);

    // Renames are propagated to the existing doc, so the doc is deleted first: what comes back is
    // built from the table read by the reindex.
    deleteSearchDoc(TABLE_INDEX, table.getId());
    client
        .getHttpClient()
        .executeForString(
            HttpMethod.POST, "/v1/search/reindexEntities", List.of(table.getEntityReference()));

    awaitDocAsserted(
        TABLE_INDEX,
        table.getId(),
        doc -> {
          assertEquals(databaseDisplayName, doc.path("database").path("displayName").asText());
          assertEquals(schemaDisplayName, doc.path("databaseSchema").path("displayName").asText());
        });
  }

  @Test
  void tableUpdateWithoutChangesAfterParentRenameKeepsItsVersion(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    renameParents(client, table, ns.prefix("renamedSchema"), ns.prefix("renamedDatabase"));

    Table fetched = client.tables().get(table.getId().toString());
    Table updated = client.tables().update(table.getId(), fetched);

    assertEquals(table.getVersion(), updated.getVersion());
  }

  @Test
  void softDeletedParentIsReportedOnTheChildReference(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);

    client
        .databaseSchemas()
        .delete(
            table.getDatabaseSchema().getId().toString(),
            Map.of("recursive", "true", "hardDelete", "false"));

    Table deleted = client.tables().get(table.getId().toString(), null, "deleted");
    assertEquals(Boolean.TRUE, deleted.getDatabaseSchema().getDeleted());
  }

  @Test
  void fileShowsRenamedDirectoryAndService(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DriveService service =
        ns.trackRoot(Entity.DRIVE_SERVICE, DriveServiceTestFactory.createGoogleDrive(ns));
    Directory directory =
        client
            .directories()
            .create(
                new CreateDirectory()
                    .withName(ns.prefix("directory"))
                    .withService(service.getFullyQualifiedName()));
    File file =
        client
            .files()
            .create(
                new CreateFile()
                    .withName(ns.prefix("file"))
                    .withService(service.getFullyQualifiedName())
                    .withDirectory(directory.getFullyQualifiedName()));

    String serviceDisplayName = ns.prefix("renamedDriveService");
    String directoryDisplayName = ns.prefix("renamedDirectory");
    client.driveServices().update(service.getId(), service.withDisplayName(serviceDisplayName));
    client.directories().update(directory.getId(), directory.withDisplayName(directoryDisplayName));

    File fetched = client.files().get(file.getId().toString());
    assertEquals(directoryDisplayName, fetched.getDirectory().getDisplayName());
    assertEquals(serviceDisplayName, fetched.getService().getDisplayName());

    File listed =
        client
            .files()
            .list(new ListParams().setDirectory(directory.getFullyQualifiedName()))
            .getData()
            .getFirst();
    assertEquals(file.getId(), listed.getId());
    assertEquals(directoryDisplayName, listed.getDirectory().getDisplayName());
    assertEquals(serviceDisplayName, listed.getService().getDisplayName());
  }

  @Test
  void queryShowsRenamedService(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.create(ns, "Postgres");
    Query query =
        client
            .queries()
            .create(
                new CreateQuery()
                    .withName(ns.prefix("query"))
                    .withQuery("SELECT * FROM %s".formatted(ns.shortPrefix("source")))
                    .withService(service.getFullyQualifiedName())
                    .withDuration(0.0)
                    .withQueryDate(System.currentTimeMillis()));

    String serviceDisplayName = ns.prefix("renamedDatabaseService");
    client.databaseServices().update(service.getId(), service.withDisplayName(serviceDisplayName));

    assertEquals(
        serviceDisplayName,
        client.queries().get(query.getId().toString()).getService().getDisplayName());
    Query listed =
        client
            .queries()
            .list(new ListParams().setService(service.getFullyQualifiedName()))
            .getData()
            .getFirst();
    assertEquals(query.getId(), listed.getId());
    assertEquals(serviceDisplayName, listed.getService().getDisplayName());
  }

  @Test
  void dataContractShowsRenamedEntity(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createTable(ns);
    String contractName = ns.prefix("contract");
    DataContract contract =
        client
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(contractName)
                    .withEntity(table.getEntityReference())
                    .withEntityStatus(EntityStatus.APPROVED));

    String tableDisplayName = ns.prefix("renamedTable");
    client.tables().update(table.getId(), table.withDisplayName(tableDisplayName));

    assertEquals(
        tableDisplayName,
        client.dataContracts().get(contract.getId().toString()).getEntity().getDisplayName());
    assertEquals(
        tableDisplayName,
        searchedContract(contractName, contract.getId()).getEntity().getDisplayName());
  }

  @Test
  void ontologyConceptShowsRenamedOntology(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Ontology ontology = createOntology(ns);
    try {
      OntologyConcept concept =
          client
              .ontologyConcepts()
              .create(
                  new CreateOntologyConcept()
                      .withName(ns.prefix("concept"))
                      .withDescription("Concept whose ontology is renamed")
                      .withIri(
                          URI.create(
                              "%s%s/concept".formatted(ONTOLOGY_NAMESPACE, ns.shortPrefix())))
                      .withOntology(ontology.getFullyQualifiedName())
                      .withConceptType(OntologyConceptType.OWL_CLASS));

      String ontologyDisplayName = renameOntology(ns, ontology);

      assertEquals(
          ontologyDisplayName,
          client.ontologyConcepts().get(concept.getId().toString()).getOntology().getDisplayName());
      OntologyConcept listed =
          client
              .ontologyConcepts()
              .list(new ListParams().addFilter("ontology", ontology.getFullyQualifiedName()))
              .getData()
              .getFirst();
      assertEquals(concept.getId(), listed.getId());
      assertEquals(ontologyDisplayName, listed.getOntology().getDisplayName());
    } finally {
      hardDelete(ONTOLOGIES, ontology.getId());
    }
  }

  @Test
  void ontologyChangeSetShowsRenamedOntology(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Ontology ontology = createOntology(ns);
    try {
      OntologyChangeSet changeSet =
          ns.trackRoot(
              Entity.ONTOLOGY_CHANGE_SET,
              client
                  .ontologyChangeSets()
                  .create(
                      new CreateOntologyChangeSet()
                          .withName(ns.prefix("changeSet"))
                          .withDisplayName("Native draft")
                          .withDescription("Change set whose ontology is renamed")
                          .withOntology(ontology.getFullyQualifiedName())
                          .withBaseWorkingRevision(
                              client.ontologies().state(ontology.getId()).getWorkingRevision())
                          .withOperations(List.of())));

      String ontologyDisplayName = renameOntology(ns, ontology);

      assertEquals(
          ontologyDisplayName,
          client
              .ontologyChangeSets()
              .get(changeSet.getId().toString())
              .getOntology()
              .getDisplayName());
      OntologyChangeSet listed =
          client
              .ontologyChangeSets()
              .list(new ListParams().addFilter("ontology", ontology.getFullyQualifiedName()))
              .getData()
              .getFirst();
      assertEquals(changeSet.getId(), listed.getId());
      assertEquals(ontologyDisplayName, listed.getOntology().getDisplayName());
    } finally {
      hardDelete(ONTOLOGIES, ontology.getId());
    }
  }

  @Test
  void aiFrameworkControlShowsRenamedFramework(TestNamespace ns) {
    String frameworkName = ns.prefix("framework");
    AIGovernanceFramework framework =
        writeFramework(HttpMethod.POST, new CreateAIGovernanceFramework().withName(frameworkName));
    AIFrameworkControl control =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                "/v1/aiFrameworkControls",
                new CreateAIFrameworkControl()
                    .withName(ns.prefix("control"))
                    .withFramework(framework.getFullyQualifiedName()),
                AIFrameworkControl.class);
    try {
      String frameworkDisplayName = ns.prefix("renamedFramework");
      writeFramework(
          HttpMethod.PUT,
          new CreateAIGovernanceFramework()
              .withName(frameworkName)
              .withDisplayName(frameworkDisplayName));

      AIFrameworkControl fetched =
          SdkClients.adminClient()
              .getHttpClient()
              .execute(
                  HttpMethod.GET,
                  "/v1/aiFrameworkControls/%s".formatted(control.getId()),
                  null,
                  AIFrameworkControl.class);
      assertEquals(frameworkDisplayName, fetched.getFramework().getDisplayName());
      assertEquals(
          frameworkDisplayName, listedControl(control.getId()).getFramework().getDisplayName());
    } finally {
      // No containment relationship cascades a framework delete to its controls.
      hardDelete(AI_FRAMEWORK_CONTROLS, control.getId());
      hardDelete(AI_GOVERNANCE_FRAMEWORKS, framework.getId());
    }
  }

  private static Table createTable(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String shortId = ns.uniqueShortId();
    final DatabaseService service =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            DatabaseServices.builder()
                .name("spr_svc_" + shortId)
                .connection(
                    DatabaseServices.postgresConnection()
                        .hostPort("localhost:5432")
                        .username("test")
                        .build())
                .create());
    final Database database =
        client
            .databases()
            .create(
                new CreateDatabase()
                    .withName("spr_db_" + shortId)
                    .withService(service.getFullyQualifiedName()));
    final DatabaseSchema schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("spr_schema_" + shortId)
                    .withDatabase(database.getFullyQualifiedName()));
    return client
        .tables()
        .create(
            new CreateTable()
                .withName("spr_table_" + shortId)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));
  }

  /**
   * The list endpoint ignores its {@code entity} filter, so an unfiltered page may not hold this
   * contract; the search endpoint narrows by name and reads through the same bulk path.
   */
  private static DataContract searchedContract(String contractName, UUID contractId) {
    RequestOptions options =
        RequestOptions.builder().queryParam("q", contractName).queryParam("limit", "50").build();
    DataContractList page =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET, "/v1/dataContracts/search", null, DataContractList.class, options);
    return page.getData().stream()
        .filter(contract -> contractId.equals(contract.getId()))
        .findFirst()
        .orElseThrow();
  }

  private static Ontology createOntology(TestNamespace ns) {
    Ontology ontology =
        SdkClients.adminClient()
            .ontologies()
            .upsert(
                new CreateOntology()
                    .withName(ns.prefix("ontology"))
                    .withIri(URI.create("%s%s".formatted(ONTOLOGY_NAMESPACE, ns.shortPrefix())))
                    .withNamespace(URI.create(ONTOLOGY_NAMESPACE)));
    return ontology;
  }

  private static void renameParents(
      OpenMetadataClient client,
      Table table,
      String schemaDisplayName,
      String databaseDisplayName) {
    DatabaseSchema schema =
        client.databaseSchemas().get(table.getDatabaseSchema().getId().toString());
    client.databaseSchemas().update(schema.getId(), schema.withDisplayName(schemaDisplayName));
    Database database = client.databases().get(table.getDatabase().getId().toString());
    client.databases().update(database.getId(), database.withDisplayName(databaseDisplayName));
  }

  private static void deleteSearchDoc(String index, UUID id) throws IOException {
    try (Rest5Client searchClient = TestSuiteBootstrap.createSearchClient()) {
      Request request =
          new Request(
              "DELETE",
              "/%s/_doc/%s".formatted(Entity.getSearchRepository().getIndexOrAliasName(index), id));
      request.addParameter("refresh", "true");
      searchClient.performRequest(request);
    }
  }

  private static void hardDelete(String collectionPath, UUID id) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE,
            "%s/%s".formatted(collectionPath, id),
            null,
            RequestOptions.builder()
                .queryParam("hardDelete", "true")
                .queryParam("recursive", "true")
                .build());
  }

  private static String renameOntology(TestNamespace ns, Ontology ontology) {
    String displayName = ns.prefix("renamedOntology");
    SdkClients.adminClient()
        .ontologies()
        .update(ontology.getId(), ontology.withDisplayName(displayName));
    return displayName;
  }

  private static AIGovernanceFramework writeFramework(
      HttpMethod method, CreateAIGovernanceFramework request) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(method, "/v1/aiGovernanceFrameworks", request, AIGovernanceFramework.class);
  }

  /**
   * The list endpoint ignores its {@code framework} filter and the built-in frameworks seed their
   * own controls, so the control can sit on any page.
   */
  private static AIFrameworkControl listedControl(UUID controlId) {
    AIFrameworkControl found = null;
    String after = null;
    do {
      AIFrameworkControlList page = controlPage(after);
      found =
          page.getData().stream()
              .filter(control -> controlId.equals(control.getId()))
              .findFirst()
              .orElse(null);
      after = page.getPaging().getAfter();
    } while (found == null && after != null);
    assertNotNull(found, "The control must be listed");
    return found;
  }

  private static AIFrameworkControlList controlPage(String after) {
    RequestOptions.Builder options = RequestOptions.builder().queryParam("limit", PAGE_LIMIT);
    if (after != null) {
      options.queryParam("after", after);
    }
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/aiFrameworkControls",
            null,
            AIFrameworkControlList.class,
            options.build());
  }

  private static class DataContractList extends ResultList<DataContract> {}

  private static class AIFrameworkControlList extends ResultList<AIFrameworkControl> {}
}
