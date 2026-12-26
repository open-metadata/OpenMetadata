package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.BulkApi;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DataModel;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * A deny on {@code matchAnyClassification('<classification>')} refuses a write that adds or removes a
 * label of that classification, on every way of writing an entity, and leaves every other label
 * editable. The condition reads the labels the write changes, not the ones the entity carries. See
 * ADR:2026-12-21-tag-conditions-on-a-write-see-the-labels-it-changes.
 *
 * <p>Every user inherits the data consumer role (anyone may edit tags) and the organization policy
 * (an owner may do anything to what they own). The user here owns the schema, so its tables inherit
 * them as owner and a PUT or a CSV import of them is theirs to make.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class TagEditAuthorizationIT {

  private static final String TAGS = "tags";

  /** A guarded classification with two tags, a free tag, and a user denied the guarded one. */
  private record Guard(
      Classification guarded,
      Tag confidential,
      Tag free,
      Tag other,
      User user,
      OpenMetadataClient client,
      DatabaseSchema schema) {}

  @Test
  void test_patchCannotAddATagOfTheGuardedClassification(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "untagged");

    assertThrows(
        ForbiddenException.class,
        () -> guard.client().tables().patch(table.getId(), add("/tags/-", guard.confidential())));

    assertEquals(List.of(), tagsOf(table));
  }

  @Test
  void test_patchCannotAddAGuardedTagSpelledWithNeedlessQuotes(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "quotedTag");
    TagLabel quoted =
        label(guard.confidential())
            .withTagFQN("\"" + guard.guarded().getName() + "\"." + guard.confidential().getName());

    assertThrows(
        ForbiddenException.class,
        () -> guard.client().tables().patch(table.getId(), add("/tags/-", quoted)));

    assertEquals(List.of(), tagsOf(table));
  }

  @Test
  void test_patchCanAddAnotherTagToAnAssetCarryingAGuardedTag(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "classified", guard.confidential());

    guard.client().tables().patch(table.getId(), add("/tags/-", guard.free()));

    assertEquals(
        List.of(guard.confidential().getFullyQualifiedName(), guard.free().getFullyQualifiedName())
            .stream()
            .sorted()
            .toList(),
        tagsOf(table).stream().sorted().toList());
  }

  /**
   * The UI offers tag editing from the asset's permissions, which a read computes with no changed
   * labels, so the deny does not take tag editing away from an asset carrying a guarded tag.
   */
  @Test
  void test_permissionsStillOfferTagEditingOnAnAssetCarryingAGuardedTag(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "permissions", guard.confidential());

    ResourcePermission permission =
        guard
            .client()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/permissions/table/" + table.getId(),
                null,
                ResourcePermission.class);

    assertEquals(
        Permission.Access.ALLOW,
        permission.getPermissions().stream()
            .filter(p -> p.getOperation() == MetadataOperation.EDIT_TAGS)
            .map(Permission::getAccess)
            .findFirst()
            .orElseThrow());
  }

  @Test
  void test_patchCannotRemoveAGuardedTag(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "classified", guard.confidential());

    assertThrows(
        ForbiddenException.class,
        () -> guard.client().tables().patch(table.getId(), remove("/tags/0")));

    assertEquals(List.of(guard.confidential().getFullyQualifiedName()), tagsOf(table));
  }

  @Test
  void test_patchCannotAddAGuardedTagToAColumn(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "columnTagged");

    assertThrows(
        ForbiddenException.class,
        () ->
            guard
                .client()
                .tables()
                .patch(
                    table.getId(), add("/columns/0/tags", List.of(label(guard.confidential())))));

    assertTrue(columnTagsOf(table).isEmpty());
  }

  /** The condition names the classification, so a tag created in it later is guarded too. */
  @Test
  void test_patchCannotAddANestedTagCreatedAfterThePolicy(TestNamespace ns) {
    Guard guard = guard(ns);
    Tag restricted =
        SdkClients.adminClient()
            .tags()
            .create(
                new CreateTag()
                    .withName("Restricted")
                    .withParent(guard.confidential().getFullyQualifiedName())
                    .withClassification(guard.guarded().getFullyQualifiedName())
                    .withDescription("Created after the policy"));
    Table table = table(ns, guard, "nested");

    assertThrows(
        ForbiddenException.class,
        () -> guard.client().tables().patch(table.getId(), add("/tags/-", restricted)));
  }

  /**
   * A table reads its schema's tags back as DERIVED; the write never stores them, so editing the
   * table's own tags does not count as removing the inherited guarded one.
   */
  @Test
  void test_editingOtherTagsUnderASchemaCarryingAGuardedTagIsAllowed(TestNamespace ns) {
    Guard guard = guard(ns);
    DatabaseSchema classifiedSchema =
        schemaOwnedBy(ns, guard.user(), "classified", guard.confidential());
    Table table = tableIn(classifiedSchema, ns.shortPrefix("inherits"));

    guard.client().tables().patch(table.getId(), add("/tags/-", guard.free()));

    assertTrue(tagsOf(table).contains(guard.free().getFullyQualifiedName()));
  }

  /**
   * A glossary term's classification tags reach its assets as DERIVED labels, which are not checked
   * (ADR:2026-12-21-tag-conditions-on-a-write-see-the-labels-it-changes).
   */
  @Test
  void test_addingAGlossaryTermThatImpliesAGuardedTagIsAllowed(TestNamespace ns) {
    Guard guard = guard(ns);
    OpenMetadataClient admin = SdkClients.adminClient();
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            admin
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("implies"))
                        .withDescription("Glossary whose term implies a guarded tag")));
    GlossaryTerm term =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("Implying")
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term that carries a guarded tag")
                    .withTags(List.of(label(guard.confidential()))));
    Table table = table(ns, guard, "glossaryTagged");

    guard.client().tables().patch(table.getId(), add("/tags/-", glossaryLabel(term)));

    assertTrue(tagsOf(table).contains(term.getFullyQualifiedName()));
  }

  @Test
  void test_aStewardExemptByRoleMayAddAGuardedTag(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Role steward =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.prefix("steward"))
                        .withPolicies(List.of("DataStewardPolicy"))));
    Guard guard = guard(ns, "&& !hasAnyRole('" + steward.getName() + "')", steward);
    Table table = table(ns, guard, "stewarded");

    guard.client().tables().patch(table.getId(), add("/tags/-", guard.confidential()));

    assertEquals(List.of(guard.confidential().getFullyQualifiedName()), tagsOf(table));
  }

  @Test
  void test_putCannotAddAGuardedTag(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "putUntagged");

    assertThrows(ForbiddenException.class, () -> put(guard, table, guard.confidential()));

    assertEquals(List.of(), tagsOf(table));
  }

  /** A PUT merges the stored tags into its own, so leaving the guarded tag out removes nothing. */
  @Test
  void test_putCanAddAnotherTagToAnAssetCarryingAGuardedTag(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = table(ns, guard, "putClassified", guard.confidential());

    put(guard, table, guard.free());

    assertTrue(tagsOf(table).contains(guard.confidential().getFullyQualifiedName()));
    assertTrue(tagsOf(table).contains(guard.free().getFullyQualifiedName()));
  }

  @Test
  void test_bulkPutRefusesOnlyTheAssetGivenAGuardedTag(TestNamespace ns) throws Exception {
    Guard guard = guard(ns);
    Table freed = table(ns, guard, "bulkFree");
    Table guarded = table(ns, guard, "bulkGuarded");

    BulkOperationResult result =
        BulkApi.upsert(
            Entity.TABLE + "s",
            List.of(update(freed, guard.free()), update(guarded, guard.confidential())),
            false,
            JwtAuthProvider.tokenFor(
                guard.user().getEmail(), guard.user().getEmail(), new String[] {}, 3600));

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), JsonUtils.pojoToJson(result));
    assertEquals(List.of(guard.free().getFullyQualifiedName()), tagsOf(freed));
    assertEquals(List.of(), tagsOf(guarded));
  }

  /**
   * Rows that add a free tag, add a guarded tag, and edit an asset that keeps its guarded tag: only
   * the second is refused, so a re-imported guarded tag is not mistaken for a change.
   */
  @Test
  void test_csvImportRefusesOnlyTheRowChangingAGuardedTag(TestNamespace ns) {
    Guard guard = guard(ns);
    String free = guard.free().getFullyQualifiedName();
    Table freed = table(ns, guard, "csvFree", guard.free());
    Table guarded = table(ns, guard, "csvGuarded", guard.free());
    Table kept = table(ns, guard, "csvKept", guard.free(), guard.confidential());
    String exported =
        SdkClients.adminClient()
            .databaseSchemas()
            .exportCsv(guard.schema().getFullyQualifiedName());
    String csv =
        editRow(
            editRow(
                editRow(exported, freed, free, free + ";" + guard.other().getFullyQualifiedName()),
                guarded,
                free,
                free + ";" + guard.confidential().getFullyQualifiedName()),
            kept,
            "before",
            "after");

    CsvImportResult result =
        JsonUtils.readValue(
            guard
                .client()
                .databaseSchemas()
                .importCsv(guard.schema().getFullyQualifiedName(), csv, false),
            CsvImportResult.class);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertTrue(tagsOf(freed).contains(guard.other().getFullyQualifiedName()));
    assertFalse(tagsOf(guarded).contains(guard.confidential().getFullyQualifiedName()));
    assertEquals(
        "after", SdkClients.adminClient().tables().get(kept.getId().toString()).getDescription());
  }

  /** Columns are matched by name, so moving a guarded tag to another column changes it. */
  @Test
  void test_patchCannotMoveAGuardedTagToAnotherColumn(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "patchMove");

    assertThrows(
        ForbiddenException.class,
        () ->
            guard
                .client()
                .tables()
                .patch(
                    table.getId(),
                    replace(
                        "/columns",
                        List.of(
                            column("b", ColumnDataType.INT, guard.confidential()),
                            column("a", ColumnDataType.INT)))));

    assertEquals(
        Map.of("a", List.of(guard.confidential().getFullyQualifiedName()), "b", List.of()),
        columnTagsByName(table));
  }

  @Test
  void test_putCannotMoveAGuardedTagToAnotherColumn(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "putMove");

    assertThrows(
        ForbiddenException.class,
        () ->
            putColumns(
                guard,
                table,
                column("b", ColumnDataType.INT, guard.confidential()),
                column("a", ColumnDataType.INT)));

    assertEquals(List.of(), columnTagsByName(table).get("b"));
  }

  /** A client that sends the columns in another order, each with its tags, changes no label. */
  @Test
  void test_putReorderingColumnsWithTheirTagsIsAllowed(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "putReorder");

    putColumns(
        guard,
        table,
        column("b", ColumnDataType.INT, guard.free()),
        column("a", ColumnDataType.INT, guard.confidential()));

    assertEquals(
        Map.of(
            "a", List.of(guard.confidential().getFullyQualifiedName()),
            "b", List.of(guard.free().getFullyQualifiedName())),
        columnTagsByName(table));
  }

  /** A column whose type changes is dropped and re-added, which removes the tags it carried. */
  @Test
  void test_putCannotDropAGuardedColumnTagByChangingTheColumnType(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "putRetype");

    assertThrows(
        ForbiddenException.class,
        () ->
            putColumns(
                guard,
                table,
                column("a", ColumnDataType.BIGINT, guard.free()),
                column("b", ColumnDataType.INT)));

    assertEquals(
        List.of(guard.confidential().getFullyQualifiedName()), columnTagsByName(table).get("a"));
  }

  /** A re-typed column sent without tags keeps the ones it had, so changing its type is allowed. */
  @Test
  void test_putRetypingAGuardedColumnWithoutItsTagsKeepsThem(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "putRetypeKeep");

    putColumns(guard, table, column("a", ColumnDataType.BIGINT), column("b", ColumnDataType.INT));

    assertEquals(
        List.of(guard.confidential().getFullyQualifiedName()), columnTagsByName(table).get("a"));
  }

  @Test
  void test_dataModelCannotAddAGuardedTag(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "dataModel");

    assertThrows(
        ForbiddenException.class,
        () ->
            guard
                .client()
                .tables()
                .updateDataModel(
                    table.getId(),
                    new DataModel()
                        .withModelType(DataModel.ModelType.DBT)
                        .withColumns(
                            List.of(column("b", ColumnDataType.INT, guard.confidential())))));

    assertEquals(List.of(), columnTagsByName(table).get("b"));
  }

  /** A PUT that sends no data model keeps the stored one, so its guarded tags are not removed. */
  @Test
  void test_putWithoutTheDataModelKeepsItsGuardedTags(TestNamespace ns) {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "keepsModel");
    SdkClients.adminClient()
        .tables()
        .updateDataModel(
            table.getId(),
            new DataModel()
                .withModelType(DataModel.ModelType.DBT)
                .withColumns(List.of(column("b", ColumnDataType.INT, guard.confidential()))));

    put(guard, table, guard.free());

    assertTrue(tagsOf(table).contains(guard.free().getFullyQualifiedName()));
    assertEquals(
        List.of(guard.confidential().getFullyQualifiedName()), columnTagsByName(table).get("b"));
  }

  /**
   * A recursive import writes a changed table and its column rows in one batch, which replaces the
   * columns' tags, so emptying a column's guarded tag there is refused.
   */
  @Test
  void test_recursiveImportCannotRemoveAGuardedColumnTag(TestNamespace ns) throws IOException {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "csvColumn");

    CsvImportResult result =
        importRecursive(guard, table, Map.of("description", "after"), Map.of("tags", ""), false);

    // The schema holds only this table: its row and both column rows, written with it, all fail.
    assertEquals(ApiStatus.FAILURE, result.getStatus(), result.getImportResultsCsv());
    assertEquals(3, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertEquals(
        List.of(guard.confidential().getFullyQualifiedName()), columnTagsByName(table).get("a"));
    assertEquals(
        "before", SdkClients.adminClient().tables().get(table.getId().toString()).getDescription());
  }

  /** A dry run of a column row reports the refusal the import would make. */
  @Test
  void test_dryRunReportsARefusedColumnTagChange(TestNamespace ns) throws IOException {
    Guard guard = guard(ns);
    Table table = twoColumnTable(ns, guard, "csvDryRun");

    CsvImportResult result = importRecursive(guard, table, Map.of(), Map.of("tags", ""), true);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), result.getImportResultsCsv());
    // A table's column rows are one patch, so both fail with it.
    assertEquals(2, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
  }

  // ---------------------------------------------------------------------------------------------
  // Fixtures
  // ---------------------------------------------------------------------------------------------

  private static Guard guard(TestNamespace ns) {
    return guard(ns, "", null);
  }

  private static Guard guard(TestNamespace ns, String conditionSuffix, Role extraRole) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Classification guarded = classification(ns, "guarded");
    Classification open = classification(ns, "open");
    Tag confidential = tag(guarded, "Confidential");
    Tag free = tag(open, "Free");
    Tag other = tag(open, "Other");
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.prefix("guardClassification"))
                        .withDescription("Deny changing the guarded classification's tags")
                        .withRules(
                            List.of(
                                new Rule()
                                    .withName("guardClassification")
                                    .withResources(List.of(Entity.ALL_RESOURCES))
                                    .withOperations(List.of(MetadataOperation.EDIT_TAGS))
                                    .withEffect(Rule.Effect.DENY)
                                    .withCondition(
                                        ("matchAnyClassification('"
                                                + guarded.getFullyQualifiedName()
                                                + "') "
                                                + conditionSuffix)
                                            .trim())))));
    Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.prefix("guardClassification"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    List<UUID> roles = new ArrayList<>(List.of(role.getId()));
    if (extraRole != null) {
      roles.add(extraRole.getId());
    }
    String name = ns.shortPrefix("tagger").toLowerCase();
    User user =
        ns.trackRoot(
            Entity.USER,
            admin
                .users()
                .create(
                    new CreateUser()
                        .withName(name)
                        .withEmail(name + "@test.openmetadata.org")
                        .withRoles(roles)));
    return new Guard(
        guarded,
        confidential,
        free,
        other,
        user,
        SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {}),
        schemaOwnedBy(ns, user, "owned"));
  }

  private static Classification classification(TestNamespace ns, String name) {
    return ns.trackRoot(
        Entity.CLASSIFICATION,
        SdkClients.adminClient()
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix(name))
                    .withDescription("Tag edit authorization")));
  }

  private static Tag tag(Classification classification, String name) {
    return SdkClients.adminClient()
        .tags()
        .create(
            new CreateTag()
                .withName(name)
                .withClassification(classification.getFullyQualifiedName())
                .withDescription("Tag edit authorization"));
  }

  private static DatabaseSchema schemaOwnedBy(
      TestNamespace ns, User owner, String name, Tag... tags) {
    DatabaseService service =
        DatabaseServiceTestFactory.createPostgresWithName("svc_" + ns.uniqueShortId(), ns);
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimpleWithName(
            ns.shortPrefix(name) + "_" + ns.uniqueShortId(), ns, service);
    CreateDatabaseSchema update =
        new CreateDatabaseSchema()
            .withName(schema.getName())
            .withDatabase(schema.getDatabase().getFullyQualifiedName())
            .withOwners(List.of(owner.getEntityReference()))
            .withTags(labels(tags));
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/databaseSchemas", update, DatabaseSchema.class);
  }

  private static Table table(TestNamespace ns, Guard guard, String name, Tag... tags) {
    return SdkClients.adminClient()
        .tables()
        .create(create(guard.schema(), ns.shortPrefix(name)).withTags(labels(tags)));
  }

  private static Table tableIn(DatabaseSchema schema, String name) {
    return SdkClients.adminClient().tables().create(create(schema, name));
  }

  /** A table with column {@code a} carrying the guarded tag and an untagged column {@code b}. */
  private static Table twoColumnTable(TestNamespace ns, Guard guard, String name) {
    return SdkClients.adminClient()
        .tables()
        .create(
            create(guard.schema(), ns.shortPrefix(name))
                .withColumns(
                    List.of(
                        column("a", ColumnDataType.INT, guard.confidential()),
                        column("b", ColumnDataType.INT))));
  }

  private static Column column(String name, ColumnDataType type, Tag... tags) {
    return new Column().withName(name).withDataType(type).withTags(labels(tags));
  }

  private static void putColumns(Guard guard, Table table, Column... columns) {
    CreateTable update = update(table).withColumns(List.of(columns));
    guard.client().getHttpClient().execute(HttpMethod.PUT, "/v1/tables", update, Table.class);
  }

  private static Map<String, List<String>> columnTagsByName(Table table) {
    Map<String, List<String>> tags = new HashMap<>();
    for (Column column :
        SdkClients.adminClient()
            .tables()
            .get(table.getId().toString(), "columns,tags")
            .getColumns()) {
      tags.put(
          column.getName(),
          column.getTags() == null
              ? List.of()
              : column.getTags().stream().map(TagLabel::getTagFQN).toList());
    }
    return tags;
  }

  /**
   * Imports the recursive export of the guard's schema, with the table's row and its column
   * {@code a}'s row edited.
   */
  private static CsvImportResult importRecursive(
      Guard guard,
      Table table,
      Map<String, String> tableEdits,
      Map<String, String> columnEdits,
      boolean dryRun)
      throws IOException {
    String parent = guard.schema().getFullyQualifiedName();
    String exported = SdkClients.adminClient().databaseSchemas().exportCsv(parent, true);
    String columnFqn = table.getFullyQualifiedName() + ".a";
    StringWriter out = new StringWriter();
    try (CSVParser parser =
            CSVFormat.DEFAULT.builder().setHeader().get().parse(new StringReader(exported));
        CSVPrinter printer =
            new CSVPrinter(out, CSVFormat.DEFAULT.builder().setRecordSeparator('\n').get())) {
      List<String> header = parser.getHeaderNames();
      printer.printRecord(header);
      for (CSVRecord record : parser) {
        List<String> cells = new ArrayList<>(record.toList());
        String fqn = record.get("fullyQualifiedName");
        Map<String, String> edits =
            fqn.equals(table.getFullyQualifiedName())
                ? tableEdits
                : fqn.equals(columnFqn) ? columnEdits : Map.of();
        edits.forEach((column, value) -> cells.set(header.indexOf(column), value));
        printer.printRecord(cells);
      }
    }
    return JsonUtils.readValue(
        guard.client().databaseSchemas().importCsv(parent, out.toString(), dryRun, true),
        CsvImportResult.class);
  }

  private static JsonNode replace(String path, Object value) {
    return JsonUtils.valueToTree(
        List.of(Map.of("op", "replace", "path", path, "value", JsonUtils.valueToTree(value))));
  }

  private static CreateTable create(DatabaseSchema schema, String name) {
    return new CreateTable()
        .withName(name)
        .withDescription("before")
        .withDatabaseSchema(schema.getFullyQualifiedName())
        .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)));
  }

  private static CreateTable update(Table table, Tag... tags) {
    return new CreateTable()
        .withName(table.getName())
        .withDescription(table.getDescription())
        .withDatabaseSchema(table.getDatabaseSchema().getFullyQualifiedName())
        .withColumns(table.getColumns())
        .withTags(labels(tags));
  }

  private static void put(Guard guard, Table table, Tag... tags) {
    guard
        .client()
        .getHttpClient()
        .execute(HttpMethod.PUT, "/v1/tables", update(table, tags), Table.class);
  }

  private static List<TagLabel> labels(Tag... tags) {
    List<TagLabel> labels = new ArrayList<>();
    for (Tag tag : tags) {
      labels.add(label(tag));
    }
    return labels;
  }

  private static TagLabel label(Tag tag) {
    return new TagLabel()
        .withTagFQN(tag.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static TagLabel glossaryLabel(GlossaryTerm term) {
    return new TagLabel()
        .withTagFQN(term.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.GLOSSARY)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static JsonNode add(String path, Object value) {
    Object labelValue = value instanceof Tag tag ? label(tag) : value;
    return JsonUtils.valueToTree(
        List.of(Map.of("op", "add", "path", path, "value", JsonUtils.valueToTree(labelValue))));
  }

  private static JsonNode remove(String path) {
    return JsonUtils.valueToTree(List.of(Map.of("op", "remove", "path", path)));
  }

  /** The labels a table carries itself; the inherited ones are DERIVED and left out. */
  private static List<String> tagsOf(Table table) {
    return SdkClients.adminClient().tables().get(table.getId().toString(), TAGS).getTags().stream()
        .filter(label -> label.getLabelType() != TagLabel.LabelType.DERIVED)
        .map(TagLabel::getTagFQN)
        .toList();
  }

  private static List<TagLabel> columnTagsOf(Table table) {
    List<TagLabel> tags =
        SdkClients.adminClient()
            .tables()
            .get(table.getId().toString(), "columns,tags")
            .getColumns()
            .getFirst()
            .getTags();
    return tags == null ? List.of() : tags;
  }

  /** The exported CSV with {@code from} replaced by {@code to} in {@code table}'s row only. */
  private static String editRow(String csv, Table table, String from, String to) {
    List<String> lines = new ArrayList<>();
    for (String line : csv.split("\n")) {
      lines.add(line.startsWith(table.getName() + ",") ? line.replace(from, to) : line);
    }
    return String.join("\n", lines) + "\n";
  }
}
