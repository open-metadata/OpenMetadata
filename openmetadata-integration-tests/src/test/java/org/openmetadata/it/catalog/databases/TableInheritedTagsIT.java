package org.openmetadata.it.catalog.databases;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.ServerCaches;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateStoredProcedure;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.service.Entity;

/** When a read of a table or a stored procedure loads the tags of its ancestors. */
@ExtendWith(TestNamespaceExtension.class)
class TableInheritedTagsIT {

  private static final String PII_SENSITIVE = "PII.Sensitive";
  private static final String ANCESTOR_RELATIONS =
      "from entity_relationship where toid = :entityid and toentity = :entitytype";

  private static final String ENTITY_TAGS = "from tag_usage where targetfqnhash in (";

  @Test
  void tagsRead_underUntaggedAncestors_loadsNoAncestor(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "untagged");
    String schemaId = schema.getId().toString();

    try (SqlQueryCounter schemaLoads =
        SqlQueryCounter.forRequests(
            ANCESTOR_RELATIONS,
            statement -> statement.getBinding().toString().contains(schemaId))) {
      Table read = readWithTags(table);

      assertEquals(List.of(), read.getTags());
      assertEquals(0, schemaLoads.count(), "loads of the untagged schema");
    }
  }

  @Test
  void ownersList_readsNoTags(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "listed");
    ListParams owners =
        new ListParams().setFields("owners").setDatabaseSchema(schema.getFullyQualifiedName());

    try (SqlQueryCounter tagReads = SqlQueryCounter.forRequests(ENTITY_TAGS)) {
      List<Table> listed = SdkClients.adminClient().tables().list(owners).getData();

      assertEquals(List.of(table.getId()), listed.stream().map(Table::getId).toList());
      assertEquals(0, tagReads.count(), "tag reads by a list that asks for owners");
    }
  }

  @Test
  void storedProcedureOwnersRead_readsNoTags(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    StoredProcedure procedure =
        SdkClients.adminClient()
            .storedProcedures()
            .create(
                new CreateStoredProcedure()
                    .withName(ns.prefix("procedure"))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withStoredProcedureCode(
                        new StoredProcedureCode()
                            .withCode("select 1")
                            .withLanguage(StoredProcedureLanguage.SQL)));

    try (SqlQueryCounter tagReads = SqlQueryCounter.forRequests(ENTITY_TAGS)) {
      SdkClients.adminClient().storedProcedures().get(procedure.getId().toString(), "owners");

      assertEquals(0, tagReads.count(), "tag reads by a read that asks for owners");
    }
  }

  /** The ancestors are looked up by name, so a name that has to be quoted must still be found. */
  @Test
  void tagsRead_inheritsFromADatabaseWithADottedName(TestNamespace ns) {
    DatabaseSchema plain = DatabaseSchemaTestFactory.createSimple(ns);
    Database database =
        SdkClients.adminClient()
            .databases()
            .create(
                new CreateDatabase()
                    .withName(ns.prefix("dotted.db"))
                    .withService(plain.getService().getFullyQualifiedName())
                    .withTags(List.of(piiSensitive())));
    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("schema"))
                    .withDatabase(database.getFullyQualifiedName()));
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "inherits");

    List<TagLabel> tags = readWithTags(table).getTags();

    assertEquals(List.of(PII_SENSITIVE), tags.stream().map(TagLabel::getTagFQN).toList());
    assertEquals(TagLabel.LabelType.DERIVED, tags.getFirst().getLabelType());
  }

  /**
   * The ancestors' tags are looked up by the names in the table's parent references. Those are kept
   * in its stored row, so a row with out-of-date names must still inherit and still be denied.
   */
  @Test
  void tagsRead_inheritsWhenTheStoredParentNamesAreStale(TestNamespace ns) {
    DatabaseSchema plain = DatabaseSchemaTestFactory.createSimple(ns);
    DatabaseSchema schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("tagged"))
                    .withDatabase(plain.getDatabase().getFullyQualifiedName())
                    .withTags(List.of(piiSensitive())));
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "stale");
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns, Entity.TABLE, MetadataOperation.VIEW_BASIC, "matchAnyTag('" + PII_SENSITIVE + "')");
    storeStaleParentNames(table);

    List<TagLabel> tags = readWithTags(table).getTags();

    assertEquals(List.of(PII_SENSITIVE), tags.stream().map(TagLabel::getTagFQN).toList());
    assertThrows(ForbiddenException.class, () -> denied.tables().get(table.getId().toString(), ""));
  }

  /**
   * No API renames a schema or a database, so only SQL can leave a table with their old names, as a
   * migration that rewrites the parents alone would. The row is legacy for as long as a table keeps
   * its parent references in its stored JSON
   * (ADR:2026-11-27-stored-parent-references-are-resolved-on-read).
   */
  private static void storeStaleParentNames(Table table) {
    String update =
        "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
            ? "UPDATE table_entity SET json = JSON_SET(json,"
                + " '$.databaseSchema.fullyQualifiedName', 'old.db.schema',"
                + " '$.database.fullyQualifiedName', 'old.db') WHERE id = :id"
            : "UPDATE table_entity SET json = jsonb_set(jsonb_set(json,"
                + " '{databaseSchema,fullyQualifiedName}', '\"old.db.schema\"'),"
                + " '{database,fullyQualifiedName}', '\"old.db\"') WHERE id = :id";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                assertEquals(
                    1, handle.createUpdate(update).bind("id", table.getId().toString()).execute()));
    ServerCaches.evict(Entity.TABLE, table.getId(), table.getFullyQualifiedName());
  }

  private static Table readWithTags(Table table) {
    return SdkClients.adminClient().tables().get(table.getId().toString(), "tags");
  }

  private static TagLabel piiSensitive() {
    return new TagLabel()
        .withTagFQN(PII_SENSITIVE)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL);
  }
}
