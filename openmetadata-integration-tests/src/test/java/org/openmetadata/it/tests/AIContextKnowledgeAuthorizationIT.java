/*
 *  Copyright 2026 Collate.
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryScope;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.ContextMemoryType;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.data.ProcessingStatus;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.jdbi3.ContextMemoryRepository;

/**
 * AI Context returns only what the caller may view. A user holding the seeded {@code
 * DomainOnlyAccessRole} who can view a table must not receive the articles and metrics of another
 * domain attached to it, nor the names of its lineage neighbours in another domain, while the items
 * and neighbours of their own domain still come back.
 */
@Slf4j
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class AIContextKnowledgeAuthorizationIT {

  private record CleanupStep(String description, Runnable action) {}

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String ATTACHED_KNOWLEDGE = "/v1/ai/context/attachedKnowledge";

  @Test
  void attachedKnowledge_omitsItemsFromDomainsTheCallerCannotView(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<CleanupStep> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_own", cleanup);
      Domain other = createDomain(admin, p + "_other", cleanup);
      Table table = createTable(admin, p + "_t", createSchema(ns, cleanup), own);

      String ownArticle = createArticle(admin, p + "_own_article", table, own, cleanup);
      String otherArticle = createArticle(admin, p + "_other_article", table, other, cleanup);
      Metric otherMetric = createMetric(admin, p + "_other_metric", table, other, cleanup);

      OpenMetadataClient user = createDomainOnlyUser(admin, p + "_member", own, cleanup);

      assertEquals(table.getId(), user.tables().get(table.getId().toString()).getId());
      assertThrows(
          ForbiddenException.class, () -> user.metrics().get(otherMetric.getId().toString()));

      assertEquals(
          new TreeSet<>(Set.of(ownArticle, otherArticle, otherMetric.getFullyQualifiedName())),
          attachedKnowledgeFqns(admin, table));
      assertEquals(new TreeSet<>(Set.of(ownArticle)), attachedKnowledgeFqns(user, table));
    } finally {
      drain(cleanup);
    }
  }

  /** A folder only holds pages and has no body, so an agent is never handed one as knowledge. */
  @Test
  void attachedKnowledge_leavesOutFolders(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<CleanupStep> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_own", cleanup);
      Table table = createTable(admin, p + "_t", createSchema(ns, cleanup), own);
      String article = createArticle(admin, p + "_article", table, own, cleanup);
      createPage(admin, new PageSeed(p + "_folder", PageType.FOLDER, table, own), cleanup);

      assertEquals(new TreeSet<>(Set.of(article)), attachedKnowledgeFqns(admin, table));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void assetContext_omitsLineageNeighboursFromDomainsTheCallerCannotView(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<CleanupStep> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_own", cleanup);
      Domain other = createDomain(admin, p + "_other", cleanup);
      DatabaseSchema schema = createSchema(ns, cleanup);
      Table table = createTable(admin, p + "_t", schema, own);
      Table otherUpstream = createTable(admin, p + "_up", schema, other);
      Table ownDownstream = createTable(admin, p + "_down", schema, own);
      addLineage(admin, otherUpstream, table);
      addLineage(admin, table, ownDownstream);

      OpenMetadataClient user = createDomainOnlyUser(admin, p + "_member", own, cleanup);

      assertThrows(
          ForbiddenException.class, () -> user.tables().get(otherUpstream.getId().toString()));

      JsonNode adminContext = assetContext(admin, table);
      assertEquals(
          Set.of(otherUpstream.getFullyQualifiedName()), fqns(adminContext.path("upstream")));
      assertEquals(
          Set.of(ownDownstream.getFullyQualifiedName()), fqns(adminContext.path("downstream")));

      JsonNode userContext = assetContext(user, table);
      assertEquals(Set.of(), fqns(userContext.path("upstream")));
      assertEquals(0, userContext.path("upstreamEdges").size());
      assertEquals(
          Set.of(ownDownstream.getFullyQualifiedName()), fqns(userContext.path("downstream")));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void assetContext_carriesApprovedPillsOfLinkedDocumentsTheCallerMayOpen(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<CleanupStep> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_own", cleanup);
      Table table = createTable(admin, p + "_t", createSchema(ns, cleanup), own);
      User owner = createUser(admin, p + "_owner", cleanup);
      EntityReference ownerRef = owner.getEntityReference();

      EntityReference open = linkedDocument(ns, "open-doc", null, table);
      EntityReference closed =
          linkedDocument(
              ns,
              "private-doc",
              new MemoryShareConfig().withVisibility(MemoryVisibility.PRIVATE),
              table,
              ownerRef);
      ContextMemory approved = extractedPill(ns, open, ContextMemoryStatus.APPROVED);
      ContextMemory unapproved = extractedPill(ns, open, ContextMemoryStatus.UNPROCESSED);
      ContextMemory hidden = extractedPill(ns, closed, ContextMemoryStatus.APPROVED);

      User readerUser = createUser(admin, p + "_reader", cleanup);
      OpenMetadataClient reader =
          SdkClients.createClient(readerUser.getEmail(), readerUser.getEmail(), new String[] {});
      Set<String> readerPills = articleFqns(assetContext(reader, table));
      assertTrue(readerPills.contains(approved.getFullyQualifiedName()));
      assertFalse(readerPills.contains(unapproved.getFullyQualifiedName()));
      assertFalse(readerPills.contains(hidden.getFullyQualifiedName()));

      Set<String> adminPills = articleFqns(assetContext(admin, table));
      assertTrue(adminPills.contains(hidden.getFullyQualifiedName()));
      assertFalse(adminPills.contains(unapproved.getFullyQualifiedName()));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void assetContext_findsAnApprovedPillAmongManyUnapprovedOnesOfALinkedDocument(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<CleanupStep> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Table table =
          createTable(
              admin, p + "_t", createSchema(ns, cleanup), createDomain(admin, p + "_d", cleanup));
      EntityReference document = linkedDocument(ns, "large-doc", null, table);
      for (int i = 0; i < 101; i++) {
        extractedPill(ns, document, ContextMemoryStatus.UNPROCESSED);
      }
      // Sorts after every other id, so a cap applied before the status filter would cut it.
      UUID lastId = UUID.fromString("ffffffff" + UUID.randomUUID().toString().substring(8));
      ContextMemory approved = extractedPill(ns, document, ContextMemoryStatus.APPROVED, lastId);

      assertTrue(
          articleFqns(assetContext(admin, table)).contains(approved.getFullyQualifiedName()));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void assetContext_keepsTheNewestPillsOfALinkedDocument(final TestNamespace ns) throws Exception {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<CleanupStep> cleanup = new ArrayDeque<>();
    try {
      final String p = ns.shortPrefix();
      final Table table =
          createTable(
              admin, p + "_t", createSchema(ns, cleanup), createDomain(admin, p + "_d", cleanup));
      final EntityReference document = linkedDocument(ns, "many-pills", null, table);
      for (int i = 0; i < 20; i++) {
        extractedPill(ns, document, ContextMemoryStatus.APPROVED);
      }
      // Written last and with the highest id, so a read in id or insertion order returns it last.
      final UUID lastId = UUID.fromString("ffffffff" + UUID.randomUUID().toString().substring(8));
      final ContextMemory newest =
          extractedPill(ns, document, ContextMemoryStatus.APPROVED, lastId);

      final Set<String> pills = articleFqns(assetContext(admin, table));
      assertEquals(20, pills.size());
      assertTrue(pills.contains(newest.getFullyQualifiedName()));
    } finally {
      drain(cleanup);
    }
  }

  private static Set<String> articleFqns(JsonNode context) {
    Set<String> fqns = new TreeSet<>();
    context.path("articles").forEach(item -> fqns.add(item.path("fullyQualifiedName").asText()));
    return fqns;
  }

  private static EntityReference linkedDocument(
      TestNamespace ns,
      String label,
      MemoryShareConfig sharing,
      Table table,
      EntityReference... owners) {
    ContextFile file =
        ((ContextFileRepository) Entity.getEntityRepository(Entity.CONTEXT_FILE))
            .create(
                null,
                new ContextFile()
                    .withId(UUID.randomUUID())
                    .withName(ns.prefix(label))
                    .withHeadContentId(UUID.randomUUID().toString())
                    .withProcessingStatus(ProcessingStatus.Processed)
                    .withOwners(owners.length == 0 ? null : List.of(owners))
                    .withShareConfig(sharing)
                    .withUpdatedBy(Entity.ADMIN_USER_NAME)
                    .withUpdatedAt(System.currentTimeMillis()));
    ns.trackRoot(Entity.CONTEXT_FILE, file);
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/contextCenter/drive/files/" + file.getId() + "/relatedEntities",
            List.of(table.getEntityReference()),
            ContextFile.class);
    return file.getEntityReference();
  }

  private static ContextMemory extractedPill(
      TestNamespace ns, EntityReference source, ContextMemoryStatus status) {
    return extractedPill(ns, source, status, UUID.randomUUID());
  }

  private static ContextMemory extractedPill(
      TestNamespace ns, EntityReference source, ContextMemoryStatus status, UUID id) {
    String name = ns.prefix("pill-" + UUID.randomUUID());
    ContextMemory memory =
        new ContextMemory()
            .withId(id)
            .withName(name)
            .withFullyQualifiedName(name)
            .withTitle("What is the refund window?")
            .withQuestion("What is the refund window?")
            .withAnswer("30 days")
            .withMemoryType(ContextMemoryType.NOTE)
            .withMemoryScope(ContextMemoryScope.ENTITY_SCOPED)
            .withEntityStatus(status)
            .withSourceType(ContextMemorySourceType.FILE_EXTRACTION)
            .withSourceEntity(source)
            .withPrimaryEntity(source)
            .withShareConfig(new MemoryShareConfig().withVisibility(MemoryVisibility.ENTITY))
            .withUpdatedBy(Entity.ADMIN_USER_NAME)
            .withUpdatedAt(System.currentTimeMillis());
    ((ContextMemoryRepository) Entity.getEntityRepository(Entity.CONTEXT_MEMORY))
        .create(null, memory);
    ns.trackRoot(Entity.CONTEXT_MEMORY, memory.getId());
    return memory;
  }

  private User createUser(OpenMetadataClient admin, String name, Deque<CleanupStep> cleanup) {
    User user =
        admin
            .users()
            .create(new CreateUser().withName(name).withEmail(name + "@test.openmetadata.org"));
    cleanup.push(new CleanupStep("user " + name, () -> admin.users().delete(user.getId())));
    return user;
  }

  private JsonNode assetContext(OpenMetadataClient client, Table table) throws Exception {
    return MAPPER.readTree(
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/tables/name/" + table.getFullyQualifiedName() + "/context?format=json",
                null,
                RequestOptions.builder().build()));
  }

  private static Set<String> fqns(JsonNode array) {
    Set<String> fqns = new TreeSet<>();
    array.forEach(node -> fqns.add(node.asText()));
    return fqns;
  }

  private void addLineage(OpenMetadataClient admin, Table from, Table to) {
    admin
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from.getEntityReference())
                        .withToEntity(to.getEntityReference())));
  }

  private Set<String> attachedKnowledgeFqns(OpenMetadataClient client, Table table)
      throws Exception {
    String body =
        MAPPER.writeValueAsString(
            List.of(
                Map.of(
                    "fullyQualifiedName", table.getFullyQualifiedName(), "entityType", "table")));
    JsonNode response =
        MAPPER.readTree(
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST, ATTACHED_KNOWLEDGE, body, RequestOptions.builder().build()));
    assertEquals(1, response.size(), "the viewable table resolves to one entry");
    Set<String> fqns = new TreeSet<>();
    for (JsonNode item : response.get(0).path("items")) {
      fqns.add(item.path("fullyQualifiedName").asText());
    }
    return fqns;
  }

  private OpenMetadataClient createDomainOnlyUser(
      OpenMetadataClient admin, String name, Domain domain, Deque<CleanupStep> cleanup) {
    Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
    String email = name + "@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(email)
                    .withRoles(List.of(domainOnlyRole.getId()))
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    cleanup.push(new CleanupStep("user " + name, () -> admin.users().delete(user.getId())));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private String createArticle(
      OpenMetadataClient admin, String name, Table table, Domain domain, Deque<CleanupStep> cleanup)
      throws Exception {
    return createPage(admin, new PageSeed(name, PageType.ARTICLE, table, domain), cleanup);
  }

  private record PageSeed(String name, PageType pageType, Table table, Domain domain) {}

  private String createPage(OpenMetadataClient admin, PageSeed seed, Deque<CleanupStep> cleanup)
      throws Exception {
    String name = seed.name();
    Table table = seed.table();
    Domain domain = seed.domain();
    Map<String, Object> create =
        Map.of(
            "name",
            name,
            "description",
            "Page for domain " + domain.getName(),
            "pageType",
            seed.pageType().value(),
            "page",
            Map.of(),
            "domains",
            List.of(domain.getFullyQualifiedName()),
            "relatedEntities",
            List.of(Map.of("id", table.getId().toString(), "type", "table")));
    JsonNode page =
        MAPPER.readTree(
            admin
                .getHttpClient()
                .executeForString(
                    HttpMethod.POST,
                    "/v1/contextCenter/pages",
                    MAPPER.writeValueAsString(create),
                    RequestOptions.builder().build()));
    String id = page.get("id").asText();
    cleanup.push(
        new CleanupStep(
            "article " + name,
            () ->
                admin
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.DELETE,
                        "/v1/contextCenter/pages/" + id + "?hardDelete=true",
                        null,
                        RequestOptions.builder().build())));
    return page.get("fullyQualifiedName").asText();
  }

  private Metric createMetric(
      OpenMetadataClient admin, String name, Table table, Domain domain, Deque<CleanupStep> cleanup)
      throws Exception {
    Metric metric =
        admin
            .metrics()
            .create(
                new CreateMetric()
                    .withName(name)
                    .withDescription("Metric for domain " + domain.getName())
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    cleanup.push(
        new CleanupStep("metric " + name, () -> admin.metrics().delete(metric.getId().toString())));
    BulkAssets assets =
        new BulkAssets()
            .withAssets(List.of(new EntityReference().withId(table.getId()).withType("table")));
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/metrics/" + metric.getName() + "/assets/add",
            MAPPER.writeValueAsString(assets),
            RequestOptions.builder().build());
    return metric;
  }

  private Domain createDomain(OpenMetadataClient admin, String name, Deque<CleanupStep> cleanup) {
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("AI context authorization test domain"));
    cleanup.push(
        new CleanupStep("domain " + name, () -> admin.domains().delete(domain.getId().toString())));
    return domain;
  }

  private DatabaseSchema createSchema(TestNamespace ns, Deque<CleanupStep> cleanup) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    cleanup.push(
        new CleanupStep(
            "database service " + service.getName(),
            () ->
                SdkClients.adminClient()
                    .databaseServices()
                    .delete(
                        service.getId().toString(),
                        Map.of("recursive", "true", "hardDelete", "true"))));
    return DatabaseSchemaTestFactory.createSimple(ns, service);
  }

  private Table createTable(
      OpenMetadataClient admin, String name, DatabaseSchema schema, Domain domain) {
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private void drain(Deque<CleanupStep> cleanup) {
    while (!cleanup.isEmpty()) {
      CleanupStep step = cleanup.pop();
      try {
        step.action().run();
      } catch (OpenMetadataException e) {
        log.warn("Cleanup of {} failed: {}", step.description(), e.getMessage());
      }
    }
  }
}
