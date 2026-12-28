package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.feed.CreateConversation;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Glossary term ITs: What deleting or renaming a term or glossary does to the assets tagged with
 * it, its children and the conversations that link to it.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermDeleteAndRenameIT extends GlossaryTermITSupport {
  @Test
  void hardDeletingTaggedTable_clearsGlossaryTermUsage(TestNamespace ns) {
    // Tag a Table with a GlossaryTerm, hard-delete the Table, and verify the term's
    // usageCount drops back to zero. Glossary tags on entities live in tag_usage (not
    // entity_relationship), but this exercises the cleanup branch that runs alongside
    // the entity_relationship cascade; we want to be sure neither path was disturbed
    // by the relationType PK change.
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_usage_cleanup"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term applied to a table for usage-cleanup verification");
    GlossaryTerm term = createEntity(termRequest);

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable tableRequest = new CreateTable();
    tableRequest.setName(ns.prefix("usage_cleanup_table"));
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build()));
    tableRequest.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(term.getFullyQualifiedName())
                .withSource(TagLabel.TagSource.GLOSSARY)
                .withLabelType(TagLabel.LabelType.MANUAL)));
    Table table = client.tables().create(tableRequest);
    assertNotNull(table.getTags());
    assertEquals(1, table.getTags().size());

    GlossaryTerm beforeDelete = client.glossaryTerms().get(term.getId().toString(), "usageCount");
    assertEquals(
        Integer.valueOf(1),
        beforeDelete.getUsageCount(),
        "Glossary term usageCount should be 1 while the tagged table exists");

    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(table.getId().toString(), params);

    GlossaryTerm afterDelete = client.glossaryTerms().get(term.getId().toString(), "usageCount");
    assertEquals(
        Integer.valueOf(0),
        afterDelete.getUsageCount(),
        "Glossary term usageCount should drop to 0 after the tagged table is hard-deleted");
  }

  @Test
  void test_longFqnGlossaryTermAppliesAsTagWithoutOverflow(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // entityName permits up to 256 chars; combined with the glossary prefix the resulting term FQN
    // exceeds the legacy tag_usage.tagFQN VARCHAR(256) limit (but stays within the widened 512).
    // Before the widening this applyTag INSERT failed with
    // "value too long for type character varying(256)".
    String longName = ("longterm_" + "x".repeat(256)).substring(0, 256);
    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(longName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Long-named term exercising the widened tag_usage.tagFQN column");
    GlossaryTerm term = createEntity(termRequest);
    assertTrue(
        term.getFullyQualifiedName().length() > 256,
        "Term FQN must exceed the legacy 256-char tag_usage limit to exercise the fix: "
            + term.getFullyQualifiedName().length());

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    CreateTable tableRequest = new CreateTable();
    tableRequest.setName(ns.prefix("long_fqn_tag_table"));
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build()));
    tableRequest.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(term.getFullyQualifiedName())
                .withSource(TagLabel.TagSource.GLOSSARY)
                .withLabelType(TagLabel.LabelType.MANUAL)));

    Table table = client.tables().create(tableRequest);
    assertNotNull(table.getTags());
    assertEquals(1, table.getTags().size());
    assertEquals(term.getFullyQualifiedName(), table.getTags().get(0).getTagFQN());
  }

  @Test
  void test_deleteGlossaryTermWithChildren(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_del_children"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent to delete");
    GlossaryTerm parent = createEntity(parentRequest);

    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_del"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child");
    createEntity(childRequest);

    assertThrows(
        Exception.class,
        () -> deleteEntity(parent.getId().toString()),
        "Should not be able to delete parent with children without recursive flag");
  }

  @Test
  void hardDeletingTerm_removesItsTagFromAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_tag_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term whose delete must untag its assets"));
    Table table = createTableTaggedWithTerm(ns, term, "deleted_term_asset");
    // A write evicts the asset again half a second later, which would hide a delete that missed it.
    Awaitility.await("table %s is cached with the tag".formatted(table.getId()))
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(10))
        .until(() -> tableHasTag(client, table.getId(), term.getFullyQualifiedName()));

    hardDeleteEntity(term.getId().toString());

    assertFalse(tableHasTag(client, table.getId(), term.getFullyQualifiedName()));
  }

  @Test
  void hardDeletingParentTerm_removesParentAndChildTagsFromAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm parent =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_tag_parent"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Parent whose delete must untag its and its child's assets"));
    GlossaryTerm child =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_tag_child"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent.getFullyQualifiedName())
                .withDescription("Child deleted with its parent"));
    Table parentAsset = createTableTaggedWithTerm(ns, parent, "deleted_parent_asset");
    Table childAsset = createTableTaggedWithTerm(ns, child, "deleted_child_asset");

    client
        .glossaryTerms()
        .delete(parent.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    OpenMetadataException gone =
        assertThrows(
            OpenMetadataException.class,
            () -> client.glossaryTerms().get(parent.getId().toString()),
            "the parent term is gone");
    assertEquals(404, gone.getStatusCode());
    assertFalse(tableHasTag(client, parentAsset.getId(), parent.getFullyQualifiedName()));
    assertFalse(tableHasTag(client, childAsset.getId(), child.getFullyQualifiedName()));
  }

  @Test
  void hardDeletingGlossary_removesItsTermTagsFromAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("deleted_tag_glossary"))
                    .withDescription("Glossary whose delete must untag its terms' assets"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_glossary_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term deleted with its glossary"));
    Table table = createTableTaggedWithTerm(ns, term, "deleted_glossary_asset");

    client
        .glossaries()
        .delete(glossary.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertFalse(tableHasTag(client, table.getId(), term.getFullyQualifiedName()));
  }

  // -------------------------------------------------------------------------
  // Issue #28696: renaming a glossary term so the new name keeps the original
  // name as a PREFIX (e.g. "Customer Lifetime Value" -> "Customer Lifetime
  // Value Renamed") corrupted the glossary tagFQN on every linked asset in the
  // search index. The term's asset page then showed 0 assets even though the
  // database relationship stayed intact.
  //
  // Root cause: a non-idempotent prefix replace runs twice on the same asset
  // doc. updateAssetIndexes (in-transaction) rewrites the tag old -> new, then
  // propagateToRelatedEntities (post-commit, gated on the simultaneous
  // displayName change a UI rename sends) re-runs replace(oldFqn, newFqn) on
  // the already-renamed tag, producing "<newFqn> Renamed" because the new FQN
  // still startsWith the old FQN.
  // -------------------------------------------------------------------------
  @Test
  void test_renameGlossaryTermPrefixExtension_keepsAssetGlossaryTagInSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    // Short, dot-free names: the FQN must stay unquoted so the new FQN literally
    // startsWith the old one, and stay well under the tag_usage.tagFQN(256) limit.
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("clv_g"))
                    .withDescription("Glossary for rename-prefix search regression (#28696)"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("clv"))
                .withDisplayName("Customer Lifetime Value")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term for rename-prefix search regression (#28696)"));
    String oldFqn = term.getFullyQualifiedName();

    Table table = createTableTaggedWithTerm(ns, term, "clv_asset");
    String tableId = table.getId().toString();

    awaitTableGlossaryTag(client, mapper, tableId, oldFqn);

    // UI rename shape: the new name extends the old name as a prefix AND the
    // displayName changes in the same PATCH (EntityNameModal submits both).
    GlossaryTerm toRename = client.glossaryTerms().get(term.getId().toString(), "tags");
    toRename.setName(term.getName() + " Renamed");
    toRename.setDisplayName("Customer Lifetime Value Renamed");
    GlossaryTerm renamed = patchEntity(term.getId().toString(), toRename);

    String newFqn = renamed.getFullyQualifiedName();
    assertNotEquals(oldFqn, newFqn);
    assertTrue(
        newFqn.startsWith(oldFqn),
        "Reproduction requires the new FQN to extend the old FQN as a prefix: " + newFqn);

    // The asset's glossary tag in search must equal the NEW FQN exactly. The
    // regression produced "<newFqn> Renamed", dropping the asset from the term.
    awaitTableGlossaryTag(client, mapper, tableId, newFqn);

    // ...and the term's asset listing (search backed) must still surface the table.
    awaitGlossaryTagAssetSearchable(client, mapper, newFqn, tableId);
  }

  // -------------------------------------------------------------------------
  // #32433: renaming a glossary must rewrite tags.tagFQN on the search docs of
  // every asset tagged with its terms (tables and data products), and leave a
  // sibling glossary whose name extends the old one untouched.
  // -------------------------------------------------------------------------
  @Test
  void test_renameGlossary_rewritesAssetGlossaryTagsInSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    String glossaryName = ns.shortPrefix("fin_g");
    GlossaryTerm term = createTermInNewGlossary(client, glossaryName);
    GlossaryTerm siblingTerm = createTermInNewGlossary(client, glossaryName + "rpt");

    Table table = createTableTaggedWithTerm(ns, term, "gl_rename");
    String tableId = table.getId().toString();
    Table withSibling = client.tables().get(tableId, "tags");
    withSibling.setTags(List.of(glossaryLabel(term), glossaryLabel(siblingTerm)));
    client.tables().update(tableId, withSibling);
    String productId = createDataProductTaggedWith(client, ns, term).getId().toString();

    awaitGlossaryTagsInSearch(
        client,
        mapper,
        "table_search_index",
        tableId,
        Set.of(term.getFullyQualifiedName(), siblingTerm.getFullyQualifiedName()));
    awaitGlossaryTagsInSearch(
        client,
        mapper,
        "data_product_search_index",
        productId,
        Set.of(term.getFullyQualifiedName()));

    Glossary glossary = client.glossaries().getByName(glossaryName);
    String renamedGlossary = glossaryName + "_renamed";
    glossary.setName(renamedGlossary);
    client.glossaries().update(glossary.getId().toString(), glossary);
    String renamedTermFqn = renamedGlossary + "." + term.getName();

    awaitGlossaryTagsInSearch(
        client,
        mapper,
        "table_search_index",
        tableId,
        Set.of(renamedTermFqn, siblingTerm.getFullyQualifiedName()));
    awaitGlossaryTagsInSearch(
        client, mapper, "data_product_search_index", productId, Set.of(renamedTermFqn));
  }

  private GlossaryTerm createTermInNewGlossary(OpenMetadataClient client, String glossaryName) {
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(glossaryName)
                    .withDescription("Glossary for the glossary-rename search regression"));
    return createEntity(
        new CreateGlossaryTerm()
            .withName("rev")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for the glossary-rename search regression"));
  }

  private DataProduct createDataProductTaggedWith(
      OpenMetadataClient client, TestNamespace ns, GlossaryTerm term) {
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.shortPrefix("gl_dom"))
                    .withDescription("Domain for the glossary-rename search regression")
                    .withDomainType(DomainType.AGGREGATE));
    return client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.shortPrefix("gl_dp"))
                .withDescription("Data product for the glossary-rename search regression")
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withTags(List.of(glossaryLabel(term))));
  }

  private void awaitGlossaryTagsInSearch(
      OpenMetadataClient client,
      ObjectMapper mapper,
      String index,
      String entityId,
      Set<String> expectedGlossaryFqns) {
    Awaitility.await(
            "%s doc %s carries glossary tags %s".formatted(index, entityId, expectedGlossaryFqns))
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client.search().query("id:" + entityId).index(index).size(1).execute();
              JsonNode hits = mapper.readTree(response).path("hits").path("hits");
              assertTrue(
                  hits.isArray() && !hits.isEmpty(), "%s should be indexed".formatted(entityId));
              Set<String> glossaryFqns = new HashSet<>();
              for (JsonNode tag : hits.get(0).path("_source").path("tags")) {
                if ("Glossary".equals(tag.path("source").asText())) {
                  glossaryFqns.add(tag.path("tagFQN").asText());
                }
              }
              assertEquals(expectedGlossaryFqns, glossaryFqns);
            });
  }

  @Test
  void test_renameGlossaryTermUpdatesConversationEntityLink(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("conversation_rename_glossary"))
                    .withDescription("Glossary for Conversation V2 rename coverage"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("conversation_rename_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term for Conversation V2 rename coverage"));
    String oldFqn = term.getFullyQualifiedName();
    String oldAbout = "<#E::glossaryTerm::" + oldFqn + ">";
    String createdJson =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                "/v1/conversations",
                new CreateConversation()
                    .withAbout(oldAbout)
                    .withMessage("Conversation survives glossary term rename"),
                RequestOptions.builder().build());
    Conversation created = new ObjectMapper().readValue(createdJson, Conversation.class);

    GlossaryTerm toRename = client.glossaryTerms().get(term.getId().toString(), "tags");
    toRename.setName(term.getName() + " Renamed");
    GlossaryTerm renamed = patchEntity(term.getId().toString(), toRename);
    String newFqn = renamed.getFullyQualifiedName();
    String updatedJson =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/conversations/" + created.getId(),
                null,
                RequestOptions.builder().build());
    Conversation updated = new ObjectMapper().readValue(updatedJson, Conversation.class);

    assertEquals(newFqn, updated.getEntityRef().getFullyQualifiedName());
    assertEquals("<#E::glossaryTerm::" + newFqn + ">", updated.getAbout());
    assertConversationLookup(client, oldAbout, created.getId(), false);
    assertConversationLookup(client, "<#E::glossaryTerm::" + newFqn + ">", created.getId(), true);
  }

  @Test
  void test_renameTermWithQuotesAndBackslashes_movesItsChildrenAndTheirTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("quoted_g"))
                    .withDescription("Glossary for renames of names with quotes and backslashes"));
    GlossaryTerm parent =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("o") + "\\'\\'brien 100%_off")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Parent whose name has quotes, backslashes and wildcards"));
    GlossaryTerm child =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("child"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent.getFullyQualifiedName())
                .withDescription("Child that follows the rename"));
    Table table = createTableTaggedWithTerm(ns, child, "quoted_asset");
    // The rename finds the assets whose cached tags it must drop through search, so the table has
    // to be searchable under the child's old FQN first. Reading it then caches the old label: a
    // rename that fails to evict it leaves that label for the read below.
    awaitTableGlossaryTag(
        client, new ObjectMapper(), table.getId().toString(), child.getFullyQualifiedName());
    assertTrue(tableHasTag(client, table.getId(), child.getFullyQualifiedName()));

    GlossaryTerm toRename = client.glossaryTerms().get(parent.getId().toString(), "tags");
    toRename.setName(ns.shortPrefix("renamed") + " it's fine");
    GlossaryTerm renamed = patchEntity(parent.getId().toString(), toRename);

    String childFqn = renamed.getFullyQualifiedName() + "." + child.getName();
    assertEquals(
        childFqn, client.glossaryTerms().get(child.getId().toString()).getFullyQualifiedName());
    assertEquals(child.getId(), client.glossaryTerms().getByName(childFqn).getId());
    assertTrue(
        tableHasTag(client, table.getId(), childFqn),
        "The table's label for the child term must follow the rename");
  }

  private void assertConversationLookup(
      OpenMetadataClient client, String entityLink, UUID conversationId, boolean expected)
      throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityLink", entityLink)
            .queryParam("limit", "100")
            .build();
    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, "/v1/conversations", null, options);
    JsonNode data = new ObjectMapper().readTree(response).path("data");
    boolean found = false;
    for (JsonNode item : data) {
      if (conversationId.toString().equals(item.path("id").asText())) {
        found = true;
        break;
      }
    }
    assertEquals(expected, found);
  }

  private void awaitTableGlossaryTag(
      OpenMetadataClient client, ObjectMapper mapper, String tableId, String expectedGlossaryFqn) {
    Awaitility.await("table search doc carries glossary tag " + expectedGlossaryFqn)
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("id:" + tableId)
                      .index("table_search_index")
                      .size(1)
                      .execute();
              JsonNode hits = mapper.readTree(response).path("hits").path("hits");
              assertTrue(hits.isArray() && !hits.isEmpty(), "table should be indexed");
              List<String> glossaryFqns = new ArrayList<>();
              for (JsonNode tag : hits.get(0).path("_source").path("tags")) {
                if ("Glossary".equals(tag.path("source").asText())) {
                  glossaryFqns.add(tag.path("tagFQN").asText());
                }
              }
              assertTrue(
                  glossaryFqns.contains(expectedGlossaryFqn),
                  "Expected glossary tagFQN '"
                      + expectedGlossaryFqn
                      + "' on table search doc but found "
                      + glossaryFqns);
            });
  }

  private void awaitGlossaryTagAssetSearchable(
      OpenMetadataClient client, ObjectMapper mapper, String glossaryFqn, String tableId) {
    String queryFilter =
        "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"tags.tagFQN\":\"" + glossaryFqn + "\"}}]}}}";
    Awaitility.await("asset is searchable by glossary tag " + glossaryFqn)
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("*")
                      .index("table_search_index")
                      .queryFilter(queryFilter)
                      .size(50)
                      .execute();
              JsonNode hits = mapper.readTree(response).path("hits").path("hits");
              boolean found = false;
              for (JsonNode hit : hits) {
                if (tableId.equals(hit.path("_id").asText())
                    || tableId.equals(hit.path("_source").path("id").asText())) {
                  found = true;
                  break;
                }
              }
              assertTrue(
                  found,
                  "Glossary term assets page (search by tags.tagFQN="
                      + glossaryFqn
                      + ") must still include the linked table");
            });
  }

  private static TagLabel glossaryLabel(GlossaryTerm term) {
    return new TagLabel()
        .withTagFQN(term.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.GLOSSARY)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
