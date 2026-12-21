package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOf;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonPatch;
import jakarta.json.JsonReader;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.SearchIndex;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.FieldDataType;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.type.MessageSchema;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.SearchIndexDataType;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class JsonPatchUtilsTest {
  private Table originalTable;
  @Mock private ResourceContextInterface resourceContextMock;

  @BeforeEach
  public void setup() {
    // Initialize a sample Table entity
    originalTable = new Table();
    originalTable.setName("sample_table");
    originalTable.setDescription("A sample table");
    originalTable.setOwners(
        listOf(
            new EntityReference()
                .withId(UUID.randomUUID())
                .withName("john")
                .withType(Entity.USER)));

    TagLabel topTag = new TagLabel();
    topTag.setTagFQN("Tier.Bronze");
    topTag.setSource(TagLabel.TagSource.CLASSIFICATION);
    topTag.setLabelType(TagLabel.LabelType.MANUAL);
    topTag.setState(TagLabel.State.CONFIRMED);
    originalTable.setTags(listOf(topTag));

    Column column = new Column();
    column.setName("column1");

    TagLabel columnTag = new TagLabel();
    columnTag.setTagFQN("Business Glossary.Term1");
    columnTag.setSource(TagLabel.TagSource.GLOSSARY);
    columnTag.setLabelType(TagLabel.LabelType.MANUAL);
    columnTag.setState(TagLabel.State.CONFIRMED);
    column.setTags(listOf(columnTag));

    originalTable.setColumns(listOf(column));

    Mockito.<EntityInterface<?>>when(resourceContextMock.getEntity()).thenReturn(originalTable);
  }

  @Test
  void testGetMetadataOperation() {
    Object[][] patchPathToOperations = {
      {"/" + Entity.FIELD_DESCRIPTION, MetadataOperation.EDIT_DESCRIPTION},
      {"/" + Entity.FIELD_DISPLAY_NAME, MetadataOperation.EDIT_DISPLAY_NAME},
      {"/" + Entity.FIELD_TAGS, MetadataOperation.EDIT_TAGS},
      {"/" + Entity.FIELD_DOMAINS, MetadataOperation.EDIT_DOMAINS},
      {"/" + Entity.FIELD_DOMAINS + "/0/id", MetadataOperation.EDIT_DOMAINS},
      {"/Unknown", MetadataOperation.EDIT_ALL} // Unknown fields map to EDIT_ALL
    };
    for (Object[] patchPathToOperation : patchPathToOperations) {
      assertEquals(
          patchPathToOperation[1],
          JsonPatchUtils.getMetadataOperation((String) patchPathToOperation[0]));
    }
  }

  @Test
  void changedLabelsReportsALabelAddedAtTheEntityOrAColumn() {
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.getTags().add(classificationLabel("PII.Sensitive"));
    updated.getColumns().getFirst().getTags().add(classificationLabel("PII.Restricted"));

    assertEquals(
        Set.of("PII.Sensitive", "PII.Restricted"),
        changedFqns(updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  @Test
  void changedLabelsReportsARemovalOnlyWhenTheWriteRemovesStoredLabels() {
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.setTags(listOf(classificationLabel("PII.Sensitive")));

    assertEquals(
        Set.of("PII.Sensitive", "Tier.Bronze"),
        changedFqns(updated, JsonPatchUtils.StoredLabels.REPLACED));
    assertEquals(Set.of("PII.Sensitive"), changedFqns(updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  /** Columns are matched by name, as the updater matches them, so moving a label is a change. */
  @Test
  void changedLabelsReportALabelMovedToAnotherColumn() {
    originalTable.getColumns().getFirst().setTags(listOf(classificationLabel("PII.Sensitive")));
    originalTable.getColumns().add(new Column().withName("column2"));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.setColumns(
        listOf(
            new Column().withName("column2").withTags(listOf(classificationLabel("PII.Sensitive"))),
            new Column().withName("column1")));

    assertEquals(
        List.of("PII.Sensitive", "PII.Sensitive"),
        JsonPatchUtils.changedLabels(originalTable, updated, JsonPatchUtils.StoredLabels.REPLACED)
            .stream()
            .map(TagLabel::getTagFQN)
            .toList());
  }

  @Test
  void changedLabelsIgnoreAColumnThatOnlyMovedWithItsLabels() {
    originalTable.getColumns().getFirst().setTags(listOf(classificationLabel("PII.Sensitive")));
    originalTable.getColumns().add(new Column().withName("column2"));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.setColumns(listOf(updated.getColumns().get(1), updated.getColumns().get(0)));

    assertEquals(Set.of(), changedFqns(updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  /** Columns whose names differ only in case are different columns, so a label moving is seen. */
  @Test
  void changedLabelsReportALabelMovedBetweenColumnsNamedAlikeButForCase() {
    originalTable.getColumns().getFirst().setName("ID");
    originalTable.getColumns().getFirst().setTags(listOf(classificationLabel("PII.Sensitive")));
    originalTable.getColumns().add(new Column().withName("id"));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.getColumns().get(0).setTags(listOf());
    updated.getColumns().get(1).setTags(listOf(classificationLabel("PII.Sensitive")));

    assertEquals(Set.of("PII.Sensitive"), changedFqns(updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  /** A column whose type changes is dropped and re-added, so even a PUT replaces its labels. */
  @Test
  void changedLabelsOfAPutReportLabelsOfAColumnItReadds() {
    originalTable.getColumns().getFirst().setTags(listOf(classificationLabel("PII.Sensitive")));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated
        .getColumns()
        .getFirst()
        .withDataType(ColumnDataType.BIGINT)
        .setTags(listOf(classificationLabel("Other.Tag")));

    assertEquals(
        Set.of("PII.Sensitive", "Other.Tag"),
        changedFqns(updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  @Test
  void changedLabelsOfAPutReportLabelsOfAColumnItDrops() {
    originalTable.getColumns().getFirst().setTags(listOf(classificationLabel("PII.Sensitive")));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.setColumns(listOf(new Column().withName("column2")));

    assertEquals(Set.of("PII.Sensitive"), changedFqns(updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  /** The updater carries a re-added column's labels forward when the write sends it none. */
  @Test
  void changedLabelsOfAPutKeepTheLabelsOfARetypedColumnSentWithout() {
    originalTable.getColumns().getFirst().setTags(listOf(classificationLabel("PII.Sensitive")));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.getColumns().getFirst().withDataType(ColumnDataType.BIGINT).setTags(null);

    assertEquals(Set.of(), changedFqns(updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  @Test
  void changedLabelsOfAPutKeepTheLabelsOfARetypedSearchIndexFieldSentWithout() {
    SearchIndex original =
        new SearchIndex()
            .withFields(
                listOf(
                    new SearchIndexField()
                        .withName("f")
                        .withDataType(SearchIndexDataType.TEXT)
                        .withTags(listOf(classificationLabel("PII.Sensitive")))));
    SearchIndex updated = JsonUtils.deepCopy(original, SearchIndex.class);
    updated.getFields().getFirst().withDataType(SearchIndexDataType.NUMBER).setTags(null);

    assertEquals(
        List.of(),
        JsonPatchUtils.changedLabels(original, updated, JsonPatchUtils.StoredLabels.MERGED));
  }

  /** A topic's re-added schema field does not carry its labels forward, so they are removed. */
  @Test
  void changedLabelsOfAPutReportTheLabelsOfARetypedTopicFieldSentWithout() {
    Topic original =
        new Topic()
            .withMessageSchema(
                new MessageSchema()
                    .withSchemaFields(
                        listOf(
                            new Field()
                                .withName("f")
                                .withDataType(FieldDataType.INT)
                                .withTags(listOf(classificationLabel("PII.Sensitive"))))));
    Topic updated = JsonUtils.deepCopy(original, Topic.class);
    updated.getMessageSchema().getSchemaFields().getFirst().withDataType(FieldDataType.LONG);
    updated.getMessageSchema().getSchemaFields().getFirst().setTags(null);

    assertEquals(
        Set.of("PII.Sensitive"),
        JsonPatchUtils.changedLabels(original, updated, JsonPatchUtils.StoredLabels.MERGED).stream()
            .map(TagLabel::getTagFQN)
            .collect(Collectors.toSet()));
  }

  /** A CSV import replaces the entity's own labels and keeps those of its columns. */
  @Test
  void changedLabelsOfAnImportRemoveOnlyTheEntitysOwnLabels() {
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.setTags(listOf(classificationLabel("PII.Sensitive")));
    updated.getColumns().getFirst().setTags(null);

    assertEquals(
        Set.of("PII.Sensitive", "Tier.Bronze"),
        changedFqns(updated, JsonPatchUtils.StoredLabels.REPLACED_AT_ENTITY));
  }

  /** An override PUT replaces stored labels only within the classifications it sends there. */
  @Test
  void changedLabelsOfAnOverrideRemoveOnlyWithinTheSentClassifications() {
    originalTable.getTags().add(classificationLabel("PII.Sensitive"));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.setTags(listOf(classificationLabel("Tier.Gold")));

    assertEquals(
        Set.of("Tier.Gold", "Tier.Bronze"),
        changedFqns(updated, JsonPatchUtils.StoredLabels.REPLACED_WITHIN_SENT_CLASSIFICATIONS));
  }

  @Test
  void changedLabelsIgnoreDerivedLabelsAndFieldsOtherThanTagAndSource() {
    originalTable
        .getTags()
        .add(classificationLabel("PII.Sensitive").withLabelType(TagLabel.LabelType.DERIVED));
    Table updated = JsonUtils.deepCopy(originalTable, Table.class);
    updated.setTags(
        listOf(
            classificationLabel("Tier.Bronze")
                .withDescription("described differently")
                .withState(TagLabel.State.SUGGESTED)));

    assertEquals(Set.of(), changedFqns(updated, JsonPatchUtils.StoredLabels.REPLACED));
  }

  private Set<String> changedFqns(Table updated, JsonPatchUtils.StoredLabels stored) {
    return JsonPatchUtils.changedLabels(originalTable, updated, stored).stream()
        .map(TagLabel::getTagFQN)
        .collect(Collectors.toSet());
  }

  private static TagLabel classificationLabel(String tagFqn) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  @Test
  void testAddClassificationTag() {
    // Create a patch to add a new Classification tag
    String patchString =
        "[\n"
            + "  {\n"
            + "    \"op\": \"add\",\n"
            + "    \"path\": \"/tags/-\",\n"
            + "    \"value\": {\n"
            + "      \"tagFQN\": \"PII.Sensitive\",\n"
            + "      \"source\": \"Classification\",\n"
            + "      \"labelType\": \"Manual\",\n"
            + "      \"state\": \"Confirmed\"\n"
            + "    }\n"
            + "  }\n"
            + "]";
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_TAGS));
    assertEquals(1, operations.size());
  }

  @Test
  void testRemoveGlossaryTag() {
    // Create a patch to remove the Glossary tag
    String patchString =
        "[\n"
            + "  {\n"
            + "    \"op\": \"remove\",\n"
            + "    \"path\": \"/columns/0/tags/0\"\n"
            + "  }\n"
            + "]";
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_GLOSSARY_TERMS));
    assertEquals(1, operations.size());
  }

  /**
   * The patch is tried before permissions are decided, so whether a test matches must not change
   * what the caller is asked for. ADR:2026-12-15-a-failed-patch-does-not-answer-with-the-entity
   */
  @ParameterizedTest
  @CsvSource({"test, A sample table", "test, a wrong guess", "TEST, a wrong guess"})
  void aTagEditAsksForTheSameOperationsWhetherItsTestMatchesOrNot(String op, String guess) {
    String patch =
        """
        [{"op": "add", "path": "/tags/-", "value": {"tagFQN": "PII.Sensitive",
          "source": "Classification", "labelType": "Manual", "state": "Confirmed"}},
         {"op": "%s", "path": "/description", "value": "%s"}]
        """
            .formatted(op, guess);

    assertEquals(
        Set.of(MetadataOperation.EDIT_TAGS, MetadataOperation.EDIT_DESCRIPTION),
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)));
  }

  @Test
  void aTagEditThatDoesNotApplyAsksForEveryLabelEditInsteadOfFailing() {
    String patch =
        """
        [{"op": "add", "path": "/tags/-", "value": {"tagFQN": "PII.Sensitive",
          "source": "Classification", "labelType": "Manual", "state": "Confirmed"}},
         {"op": "remove", "path": "/owners/5"}]
        """;

    assertEquals(
        Set.of(
            MetadataOperation.EDIT_OWNERS,
            MetadataOperation.EDIT_TAGS,
            MetadataOperation.EDIT_TIER,
            MetadataOperation.EDIT_CERTIFICATION,
            MetadataOperation.EDIT_GLOSSARY_TERMS),
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)));
  }

  /** A malformed operation is a patch that does not apply, not an error before permissions. */
  @Test
  void aTagEditWithAMalformedCopyStillAsksForEveryLabelEdit() {
    String patch =
        """
        [{"op": "add", "path": "/tags/-", "value": {"tagFQN": "PII.Sensitive",
          "source": "Classification", "labelType": "Manual", "state": "Confirmed"}},
         {"op": "copy", "from": 5, "path": "/description"}]
        """;

    assertTrue(
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch))
            .containsAll(
                Set.of(
                    MetadataOperation.EDIT_TAGS,
                    MetadataOperation.EDIT_TIER,
                    MetadataOperation.EDIT_CERTIFICATION,
                    MetadataOperation.EDIT_GLOSSARY_TERMS)));
  }

  @Test
  void aLabelChangeBesideAnEditAllLocationKeepsItsTagOperation() {
    String patch =
        """
        [
          {"op": "add", "path": "/sourceHash", "value": "changed"},
          {"op": "remove", "path": "/columns/0/tags/0"}
        ]
        """;

    assertEquals(
        Set.of(MetadataOperation.EDIT_ALL, MetadataOperation.EDIT_GLOSSARY_TERMS),
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)));
  }

  @Test
  void testAddClassificationAndRemoveGlossaryTag() {
    // Create a patch to add a Classification tag and remove a Glossary tag
    String patchString =
        "[\n"
            + "  {\n"
            + "    \"op\": \"add\",\n"
            + "    \"path\": \"/tags/-\",\n"
            + "    \"value\": {\n"
            + "      \"tagFQN\": \"PII.None\",\n"
            + "      \"source\": \"Classification\",\n"
            + "      \"labelType\": \"Manual\",\n"
            + "      \"state\": \"Confirmed\"\n"
            + "    }\n"
            + "  },\n"
            + "  {\n"
            + "    \"op\": \"remove\",\n"
            + "    \"path\": \"/columns/0/tags/0\"\n"
            + "  }\n"
            + "]";
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_TAGS));
    assertTrue(operations.contains(MetadataOperation.EDIT_GLOSSARY_TERMS));
    assertEquals(2, operations.size());
  }

  @Test
  void testReplaceTierTag() {
    // Create a patch to replace the Tier tag
    String patchString =
        "[\n"
            + "  {\n"
            + "    \"op\": \"replace\",\n"
            + "    \"path\": \"/tags/0/tagFQN\",\n"
            + "    \"value\": \"Tier.Silver\"\n"
            + "  }\n"
            + "]";
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_TIER));
    assertEquals(1, operations.size());
  }

  @Test
  void testModifyNonTagField() {
    // Create a patch to modify a non-tag field (e.g., description)
    String patchString =
        "[\n"
            + "  {\n"
            + "    \"op\": \"replace\",\n"
            + "    \"path\": \"/description\",\n"
            + "    \"value\": \"Updated table description\"\n"
            + "  }\n"
            + "]";
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_DESCRIPTION));
    assertEquals(1, operations.size());
  }

  @Test
  void testAddClassificationTagAtColumn() {
    // Create a patch to add a new Classification tag
    String patchString =
        "[\n"
            + "  {\n"
            + "    \"op\": \"add\",\n"
            + "    \"path\": \"/columns/0/tags/-\",\n"
            + "    \"value\": {\n"
            + "      \"tagFQN\": \"PII.Sensitive\",\n"
            + "      \"name\": \"Sensitive\",\n"
            + "      \"description\": \"PII which if lost, compromised, or disclosed without authorization, could result in substantial harm, embarrassment, inconvenience, or unfairness to an individual.\",\n"
            + "      \"source\": \"Classification\",\n"
            + "      \"labelType\": \"Manual\",\n"
            + "      \"state\": \"Confirmed\"\n"
            + "    }\n"
            + "  },\n"
            + "  {\n"
            + "    \"op\": \"add\",\n"
            + "    \"path\": \"/columns/0/tags/-\",\n"
            + "    \"value\": {\n"
            + "      \"tagFQN\": \"PersonalData.Personal\",\n"
            + "      \"name\": \"Personal\",\n"
            + "      \"description\": \"Data that can be used to directly or indirectly identify a person.\",\n"
            + "      \"source\": \"Classification\",\n"
            + "      \"labelType\": \"Manual\",\n"
            + "      \"state\": \"Confirmed\"\n"
            + "    }\n"
            + "  }\n"
            + "]";

    // Parse the patch string into javax.json.JsonPatch
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations using the overloaded method
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(
        operations.contains(MetadataOperation.EDIT_TAGS),
        "MetadataOperations should contain EDIT_TAGS");
    assertEquals(1, operations.size(), "There should be exactly one MetadataOperation");
  }

  @Test
  void testAddCertificationTag() {
    // Create a patch to add a new Certification tag
    long currentTime = System.currentTimeMillis();
    String patchString = getPatchString(currentTime, "    \"op\": \"add\",\n");
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_CERTIFICATION));
    assertEquals(1, operations.size());
  }

  @Test
  void testReplaceCertificationTag() {
    // Create a patch to replace the Certification tag
    long currentTime = System.currentTimeMillis();
    String patchString = getPatchString(currentTime, "    \"op\": \"replace\",\n");
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);

    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_CERTIFICATION));
    assertEquals(1, operations.size());
  }

  @Test
  void testRemoveCertificationTag() {
    // Create a patch to remove the Certification tag
    String patchString =
        """
            [
              {
                "op": "remove",
                "path": "/certification"
              }
            ]""";
    JsonPatch patch;
    try (JsonReader jsonReader = Json.createReader(new StringReader(patchString))) {
      JsonArray patchArray = jsonReader.readArray();
      patch = Json.createPatch(patchArray);
    }

    // Determine MetadataOperations
    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, patch);
    // Assertions
    assertTrue(operations.contains(MetadataOperation.EDIT_CERTIFICATION));
    assertEquals(1, operations.size());
  }

  /** The write path turns this replace into an add, so the check must see the tag it adds. */
  @Test
  void replaceTagsOnEntityWithoutTagsMapsToTagOperation() {
    Mockito.<EntityInterface<?>>when(resourceContextMock.getEntity())
        .thenReturn(new Table().withName("untagged_table").withTags(null));
    String patch =
        """
        [{"op": "replace", "path": "/tags", "value": [
          {"tagFQN": "PII.Sensitive", "source": "Classification",
           "labelType": "Manual", "state": "Confirmed"}]}]
        """;

    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch));

    assertEquals(Set.of(MetadataOperation.EDIT_TAGS), operations);
  }

  @Test
  void copyAndMoveReadFromAnotherPath() {
    String tokenPath = "/nodes/1/config/sinkConfig/credentials/token";
    String copy =
        """
        [{"op": "copy", "from": "%s", "path": "/description"}]
        """
            .formatted(tokenPath);
    String move =
        """
        [{"op": "replace", "path": "/displayName", "value": "renamed"},
         {"op": "move", "from": "%s", "path": "/description"}]
        """
            .formatted(tokenPath);

    assertTrue(JsonPatchUtils.readsFromAnotherPath(jsonPatch(copy)));
    assertTrue(JsonPatchUtils.readsFromAnotherPath(jsonPatch(move)));
  }

  @Test
  void addReplaceRemoveAndTestDoNotReadFromAnotherPath() {
    String patch =
        """
        [{"op": "add", "path": "/displayName", "value": "name"},
         {"op": "replace", "path": "/description", "value": "from"},
         {"op": "remove", "path": "/tags/0"},
         {"op": "test", "path": "/name", "value": "from"}]
        """;

    assertFalse(JsonPatchUtils.readsFromAnotherPath(jsonPatch(patch)));
  }

  /**
   * extractPatchedFields skips root paths, so a root replace bundled with a field edit looks like
   * that field edit alone; replacesWholeDocument must still see it.
   */
  @Test
  void replacesWholeDocumentSeesARootOperationEvenAlongsideFieldEdits() {
    JsonPatch rootAndDescription =
        jsonPatch(
            "[{\"op\":\"replace\",\"path\":\"\",\"value\":{\"name\":\"svc\"}},"
                + "{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"tidy up\"}]");

    assertEquals(Set.of("description"), JsonUtils.extractPatchedFields(rootAndDescription));
    assertTrue(JsonPatchUtils.replacesWholeDocument(rootAndDescription));
    assertTrue(
        JsonPatchUtils.replacesWholeDocument(
            jsonPatch("[{\"op\":\"replace\",\"path\":\"\",\"value\":{}}]")));
    assertTrue(
        JsonPatchUtils.replacesWholeDocument(
            jsonPatch("[{\"op\":\"replace\",\"path\":\"/\",\"value\":{}}]")));
  }

  /** A test operation only reads the document, so a root test changes nothing. */
  @Test
  void aRootTestOperationDoesNotReplaceTheWholeDocument() {
    assertFalse(
        JsonPatchUtils.replacesWholeDocument(
            jsonPatch(
                "[{\"op\":\"test\",\"path\":\"\",\"value\":{\"name\":\"svc\"}},"
                    + "{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"tidy up\"}]")));
  }

  @Test
  void fieldEditsDoNotReplaceTheWholeDocument() {
    assertFalse(
        JsonPatchUtils.replacesWholeDocument(
            jsonPatch(
                "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"tidy up\"},"
                    + "{\"op\":\"add\",\"path\":\"/connection/config/hostPort\",\"value\":\"h:1\"}]")));
  }

  @Test
  void aMoveOrCopyNeedsTheOperationOfItsFromLocation() {
    for (String op : List.of("move", "copy")) {
      String patch =
          """
          [{"op": "%s", "from": "/columns/0/name", "path": "/description"}]
          """
              .formatted(op);

      assertEquals(
          Set.of(MetadataOperation.EDIT_ALL),
          JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)),
          op);
    }
  }

  @Test
  void aMapKeyNamedLikeAFieldNeedsEditAll() {
    Mockito.<EntityInterface<?>>when(resourceContextMock.getEntity())
        .thenReturn(
            new EventSubscription()
                .withName("alert")
                .withDestinations(
                    List.of(
                        new SubscriptionDestination()
                            .withConfig(Map.of("headers", Map.of("x-team", "data"))))));
    for (String key : List.of("description", "tags", "displayName", "owners")) {
      String patch =
          """
          [{"op": "add", "path": "/destinations/0/config/headers/%s", "value": "v"}]
          """
              .formatted(key);

      assertEquals(
          Set.of(MetadataOperation.EDIT_ALL),
          JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)),
          key);
    }
  }

  @Test
  void movingALabelToAnotherObjectNeedsItsTagOperation() {
    String patch =
        """
        [{"op": "move", "from": "/columns/0/tags/0", "path": "/tags/1"}]
        """;

    assertEquals(
        Set.of(MetadataOperation.EDIT_GLOSSARY_TERMS),
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)));
  }

  @Test
  void touchingTagsWithoutChangingALabelNeedsEditTags() {
    String patch =
        """
        [{"op": "replace", "path": "/tags/0/tagFQN", "value": "Tier.Bronze"}]
        """;

    assertEquals(
        Set.of(MetadataOperation.EDIT_TAGS),
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)));
  }

  @Test
  void anEmptyPatchNeedsViewBasic() {
    assertEquals(
        Set.of(MetadataOperation.VIEW_BASIC),
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch("[]")));
  }

  @Test
  void aTermOfAGlossaryNamedTierIsAGlossaryTerm() {
    String patch =
        """
        [{"op": "add", "path": "/tags/-", "value": {"tagFQN": "Tier.Gold", "source": "Glossary",
          "labelType": "Manual", "state": "Confirmed"}}]
        """;

    assertEquals(
        Set.of(MetadataOperation.EDIT_GLOSSARY_TERMS),
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)));
  }

  @Test
  void anOperationTheRepositorySkipsCannotHideAnAddedLabel() {
    String patch =
        """
        [{"op": "add", "path": "/tags/1", "value": {"tagFQN": "PII.Sensitive",
          "source": "Classification", "labelType": "Manual", "state": "Confirmed",
          "href": "http://localhost/x"}},
         {"op": "copy", "from": "/tags/1/href", "path": "/tags"}]
        """;

    assertTrue(
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch))
            .contains(MetadataOperation.EDIT_TAGS));
  }

  @Test
  void touchedLocationsIncludeFromAndReportMalformedLocationsAsTheRoot() {
    JsonPatch patch =
        jsonPatch(
            """
            [{"op": "move", "from": "/roles/0", "path": "/description"},
             {"op": "add", "path": 7, "value": "x"}]
            """);

    assertEquals(List.of("/description", "/roles/0", ""), JsonPatchUtils.touchedLocations(patch));
    assertTrue(JsonPatchUtils.readsFrom(patch, "/roles"));
    assertFalse(JsonPatchUtils.readsFrom(patch, "/rolesAndMore"));
  }

  /** ADR:2026-12-03-custom-property-values-need-view-custom-fields */
  @Test
  void aPatchThatWritesOrReadsCustomPropertyValuesNeedsViewCustomFields() {
    List<String> patches =
        List.of(
            """
            [{"op": "add", "path": "/extension/costCenter", "value": "FIN-042"}]
            """,
            """
            [{"op": "remove", "path": "/extension"}]
            """,
            """
            [{"op": "copy", "from": "/extension/costCenter", "path": "/description"}]
            """,
            """
            [{"op": "test", "path": "/extension/costCenter", "value": "FIN-042"}]
            """);
    for (String patch : patches) {
      Set<MetadataOperation> operations =
          JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch));
      assertTrue(operations.contains(MetadataOperation.VIEW_CUSTOM_FIELDS), patch);
    }
  }

  @Test
  void aPatchOfAnotherFieldOrAFieldNamedLikeExtensionNeedsNoViewCustomFields() {
    String patch =
        """
        [{"op": "replace", "path": "/description", "value": "extension"},
         {"op": "add", "path": "/columns/0/description", "value": "/extension"}]
        """;

    Set<MetadataOperation> operations =
        JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch));

    assertFalse(operations.contains(MetadataOperation.VIEW_CUSTOM_FIELDS));
  }

  /**
   * The column API writes a topic schema field value as a patch under messageSchema. Only the
   * extension declared on Field lets the walk reach EditCustomFields; without it these resolve to
   * EditAll and a user allowed only EditCustomFields is refused.
   */
  @Test
  void aTopicSchemaFieldValuePatchNeedsEditCustomFields() {
    Mockito.<EntityInterface<?>>when(resourceContextMock.getEntity())
        .thenReturn(new Topic().withName("orders"));
    Mockito.when(resourceContextMock.getResource()).thenReturn(Entity.TOPIC);
    List<String> patches =
        List.of(
            """
            [{"op": "add", "path": "/messageSchema/schemaFields/0/extension/x", "value": "y"}]
            """,
            """
            [{"op": "add", "path": "/messageSchema/schemaFields/0/children/1/extension/x",
              "value": "y"}]
            """);
    for (String patch : patches) {
      assertEquals(
          Set.of(MetadataOperation.EDIT_CUSTOM_FIELDS),
          JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch)),
          patch);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        """
        [{"op": "add", "path": "/propertyValues/tier", "value": ["Silver"]}]
        """,
        """
        [{"op": "add", "path": "/propertyValues/tier/-", "value": "Silver"}]
        """,
        """
        [{"op": "test", "path": "/propertyValues/tier/0", "value": "Gold"}]
        """,
        """
        [{"op": "remove", "path": "/propertyDefinitions/0"}]
        """,
        """
        [{"op": "add", "path": "/propertyDefinitions/-",
          "value": {"name": "region", "datatype": "string"}}]
        """,
        """
        [{"op": "replace", "path": "/propertyDefinitions/0/description", "value": "x"}]
        """
      })
  void aLocationOfAFieldAuthorizedByChangeNeedsNoOperationOfItsOwn(String patch) {
    termAuthorizedByChange();

    assertEquals(Set.of(MetadataOperation.VIEW_BASIC), operations(patch));
  }

  @ParameterizedTest
  @ValueSource(strings = {"copy", "move"})
  void aCopyOrMoveOutOfAFieldAuthorizedByChangeNeedsTheOperationOfItsTarget(String op) {
    termAuthorizedByChange();

    assertEquals(
        Set.of(MetadataOperation.EDIT_DESCRIPTION),
        operations(
            """
            [{"op": "%s", "from": "/propertyValues/tier/0", "path": "/description"}]
            """
                .formatted(op)));
    assertEquals(
        Set.of(MetadataOperation.EDIT_ALL),
        operations(
            """
            [{"op": "%s", "from": "/propertyDefinitions/0/name", "path": "/name"}]
            """
                .formatted(op)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"copy", "move"})
  void aCopyOrMoveIntoAFieldAuthorizedByChangeNeedsTheOperationOfItsSource(String op) {
    termAuthorizedByChange();

    assertEquals(
        Set.of(MetadataOperation.EDIT_DESCRIPTION),
        operations(
            """
            [{"op": "%s", "from": "/description", "path": "/propertyValues/tier/0"}]
            """
                .formatted(op)));
  }

  /**
   * A location missing, not a string, or at the root writes the whole document, custom property
   * values included (ADR:2026-12-03-custom-property-values-need-view-custom-fields).
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        """
        [{"op": "add", "path": "", "value": {}}]
        """,
        """
        [{"op": "add", "path": "/", "value": "x"}]
        """,
        """
        [{"op": "add", "value": "x"}]
        """,
        """
        [{"op": "add", "path": 7, "value": "x"}]
        """
      })
  void aLocationOfTheWholeDocumentNeedsEditAllAndViewCustomFields(String patch) {
    termAuthorizedByChange();

    assertEquals(
        Set.of(MetadataOperation.EDIT_ALL, MetadataOperation.VIEW_CUSTOM_FIELDS),
        operations(patch));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        """
        [{"op": "add", "path": "/propertyValues~1tier", "value": ["x"]}]
        """,
        """
        [{"op": "add", "path": "/propertyValuesAndMore", "value": ["x"]}]
        """,
        """
        [{"op": "add", "path": "propertyDefinitions/0", "value": {}}]
        """
      })
  void aLocationThatOnlyResemblesAFieldAuthorizedByChangeNeedsEditAll(String patch) {
    termAuthorizedByChange();

    assertEquals(Set.of(MetadataOperation.EDIT_ALL), operations(patch));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        """
        {"op": "test", "path": "/propertyValues/tier/0", "value": "Silver"}
        """,
        """
        {"op": "remove", "path": "/propertyValues/missing"}
        """,
        """
        {"op": "add", "path": "/propertyValues/tier", "value": {"not": "a list"}}
        """
      })
  void aLabelEditIsDecidedWithoutApplyingAnEditOfAFieldAuthorizedByChange(String propertyEdit) {
    termAuthorizedByChange();

    assertEquals(
        Set.of(MetadataOperation.EDIT_TAGS),
        operations(
            """
            [{"op": "add", "path": "/tags/-", "value": {"tagFQN": "PII.None",
              "source": "Classification", "labelType": "Manual", "state": "Confirmed"}},
             %s]
            """
                .formatted(propertyEdit)));
  }

  @Test
  void movingALabelIntoAFieldAuthorizedByChangeNeedsTheOperationOfTheLabelItRemoves() {
    termAuthorizedByChange();

    assertEquals(
        Set.of(MetadataOperation.EDIT_TAGS),
        operations(
            """
            [{"op": "move", "from": "/tags/0", "path": "/propertyValues/tier/0"}]
            """));
  }

  @Test
  void aLabelReadOutOfAFieldAuthorizedByChangeNeedsEveryLabelOperation() {
    termAuthorizedByChange();

    assertEquals(
        Set.of(
            MetadataOperation.EDIT_ALL,
            MetadataOperation.EDIT_TAGS,
            MetadataOperation.EDIT_TIER,
            MetadataOperation.EDIT_CERTIFICATION,
            MetadataOperation.EDIT_GLOSSARY_TERMS),
        operations(
            """
            [{"op": "copy", "from": "/propertyValues/tier/0", "path": "/tags/0/tagFQN"}]
            """));
  }

  @Test
  void aLabelEditThatCannotBeAppliedDoesNotQuoteAFieldAuthorizedByChange() {
    termAuthorizedByChange();

    // Nothing is answered before permissions are decided: the patch asks for every label edit
    // and the apply after authorization reports the failure.
    // ADR:2026-12-15-a-failed-patch-does-not-answer-with-the-entity
    assertEquals(
        Set.of(
            MetadataOperation.EDIT_ALL,
            MetadataOperation.EDIT_TAGS,
            MetadataOperation.EDIT_TIER,
            MetadataOperation.EDIT_CERTIFICATION,
            MetadataOperation.EDIT_GLOSSARY_TERMS),
        operations(
            """
            [{"op": "remove", "path": "/tags/0"}, {"op": "remove", "path": "/missing/child"}]
            """));
  }

  private Set<MetadataOperation> operations(String patch) {
    return JsonPatchUtils.getMetadataOperations(resourceContextMock, jsonPatch(patch));
  }

  /** A term whose property fields are registered as its repository registers them. */
  private void termAuthorizedByChange() {
    ResourceRegistry.authorizeFieldByChange(Entity.GLOSSARY_TERM, "propertyDefinitions");
    ResourceRegistry.authorizeFieldByChange(Entity.GLOSSARY_TERM, "propertyValues");
    TagLabel label = new TagLabel();
    label.setTagFQN("PII.Sensitive");
    label.setSource(TagLabel.TagSource.CLASSIFICATION);
    label.setLabelType(TagLabel.LabelType.MANUAL);
    label.setState(TagLabel.State.CONFIRMED);
    GlossaryTerm term =
        new GlossaryTerm()
            .withName("term")
            .withDescription("A term")
            .withTags(listOf(label))
            .withPropertyDefinitions(
                listOf(
                    new GlossaryTermProperty()
                        .withName("tier")
                        .withDatatype(GlossaryTermPropertyDatatype.STRING)
                        .withDescription("The tier")))
            .withPropertyValues(new LinkedHashMap<>(Map.of("tier", List.of("Gold"))))
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        listOf(
                            new FieldChange()
                                .withName("propertyValues.tier")
                                .withOldValue("[\"Bronze\"]")
                                .withNewValue("[\"Gold\"]"))));
    Mockito.<EntityInterface<?>>when(resourceContextMock.getEntity()).thenReturn(term);
    Mockito.when(resourceContextMock.getResource()).thenReturn(Entity.GLOSSARY_TERM);
  }

  private static JsonPatch jsonPatch(String patch) {
    try (JsonReader reader = Json.createReader(new StringReader(patch))) {
      return Json.createPatch(reader.readArray());
    }
  }

  private static @NotNull String getPatchString(long currentTime, String operationString) {
    long oneYearInMillis = 365L * 24 * 60 * 60 * 1000;
    long expiryTime = currentTime + oneYearInMillis;
    return "[\n"
        + "  {\n"
        + operationString
        + "    \"path\": \"/certification\",\n"
        + "    \"value\": {\n"
        + "      \"tagLabel\": {\n"
        + "        \"tagFQN\": \"Certification.Gold\",\n"
        + "        \"labelType\": \"Manual\",\n"
        + "        \"state\": \"Confirmed\"\n"
        + "      },\n"
        + "      \"appliedDate\": "
        + currentTime
        + ",\n"
        + "      \"expiryDate\": "
        + expiryTime
        + "\n"
        + "    }\n"
        + "  }\n"
        + "]";
  }
}
