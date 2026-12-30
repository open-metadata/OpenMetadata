package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.tests.Datum;
import org.openmetadata.schema.tests.type.DataQualityReportMetadata;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeSummaryMap;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.DataModel;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.change.ChangeSummary;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.TypeRegistry;

class SearchIndexUtilsTest {

  @Test
  void policyTagsAreEveryTagOfTheTableItsColumnsAndItsDataModelOnce() {
    Column nested =
        new Column().withName("inner").withTags(List.of(new TagLabel().withTagFQN("PII.Email")));
    Column parent =
        new Column()
            .withName("outer")
            .withTags(List.of(new TagLabel().withTagFQN("PII.Sensitive")))
            .withChildren(List.of(nested));
    Table table =
        new Table()
            .withTags(
                List.of(
                    new TagLabel().withTagFQN("Tier.Tier1"),
                    new TagLabel().withTagFQN("PII.Sensitive")))
            .withColumns(List.of(parent))
            .withDataModel(
                new DataModel().withTags(List.of(new TagLabel().withTagFQN("Glossary.Revenue"))));

    assertEquals(
        List.of("Tier.Tier1", "PII.Sensitive", "PII.Email", "Glossary.Revenue"),
        SearchIndexUtils.policyTagFqns(table));
  }

  @ParameterizedTest
  @MethodSource("indexTargets")
  void getEntityTypesForIndexSelectsOnlyRequestedMembers(String index, List<String> expected) {
    assertEquals(
        expected,
        SearchIndexUtils.getEntityTypesForIndex(index, resolutionMappings(), Map.of(), "cluster"));
  }

  static Stream<Arguments> indexTargets() {
    return Stream.of(
        Arguments.of("table", List.of("table")),
        Arguments.of("table_search_index", List.of("table")),
        Arguments.of("cluster_table_search_index", List.of("table")),
        Arguments.of("table, table_search_index, table", List.of("table")),
        Arguments.of(" table , databaseSchema ", List.of("databaseSchema", "table")),
        Arguments.of("dataAsset", List.of("databaseSchema", "table", "tableColumn")),
        Arguments.of("cluster_dataAsset", List.of("databaseSchema", "table", "tableColumn")),
        Arguments.of("all", List.of("databaseSchema", "table", "tableColumn", "team")),
        Arguments.of("customEntity", List.of("customEntity")),
        Arguments.of("table, ,unknown,", List.of("table")),
        Arguments.of("cluster_all", List.of("databaseSchema", "table", "tableColumn", "team")),
        Arguments.of("tableColumn", List.of("tableColumn")));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"unknown", "", " , "})
  void getEntityTypesForIndexReturnsEmptyForUnknownTargets(String index) {
    assertEquals(
        List.of(),
        SearchIndexUtils.getEntityTypesForIndex(index, resolutionMappings(), Map.of(), "cluster"));
  }

  @Test
  void getEntityTypesForIndexWorksWithoutClusterPrefixAndReturnsImmutableResults() {
    List<String> types =
        SearchIndexUtils.getEntityTypesForIndex(
            "table,dataAsset", resolutionMappings(), Map.of(), null);
    assertEquals(List.of("databaseSchema", "table", "tableColumn"), types);
    assertThrows(UnsupportedOperationException.class, () -> types.add("team"));
  }

  private static Map<String, IndexMapping> resolutionMappings() {
    return Map.of(
        "table", resolutionMapping("table", List.of("all", "dataAsset")),
        "tableColumn", resolutionMapping("column", List.of("all", "dataAsset", "table")),
        "databaseSchema", resolutionMapping("schema", List.of("all", "dataAsset")),
        "team", resolutionMapping("team", List.of("all")),
        "customEntity", resolutionMapping("custom", null));
  }

  private static IndexMapping resolutionMapping(String name, List<String> parents) {
    return IndexMapping.builder().indexName(name + "_search_index").parentAliases(parents).build();
  }

  @Test
  void getEntityTypesForIndexSupportsRegisteredAliases() {
    Map<String, IndexMapping> mappings = resolutionMappings();
    assertEquals(
        List.of("customEntity"),
        SearchIndexUtils.getEntityTypesForIndex(
            "customAlias",
            mappings,
            Map.of("customAlias", mappings.get("customEntity")),
            "cluster"));
  }

  @Test
  void getEntityTypesForIndexSupportsEmptyRegistryAndClusterPrefix() {
    assertEquals(
        List.of(), SearchIndexUtils.getEntityTypesForIndex("all", Map.of(), Map.of(), null));
    assertEquals(List.of(), SearchIndexUtils.getEntityTypesForIndex("all", null, null, "cluster"));
    assertEquals(
        List.of("table"),
        SearchIndexUtils.getEntityTypesForIndex(
            "table_search_index", resolutionMappings(), Map.of(), ""));
  }

  @Test
  void knownIndexNamesCoversEntityTypesIndexNamesAndAliases() {
    Set<String> known = SearchIndexUtils.knownIndexNames(resolutionMappings());

    assertTrue(known.containsAll(List.of("table", "tableColumn", "customEntity")));
    assertTrue(known.containsAll(List.of("table_search_index", "custom_search_index")));
    assertTrue(known.containsAll(List.of("all", "dataAsset")));
    assertFalse(known.contains("nope_search_index"));
    assertEquals(Set.of(), SearchIndexUtils.knownIndexNames(null));
  }

  @ParameterizedTest
  @MethodSource("typedIndexes")
  void unknownIndexNamesNamesOnlyWhatOpenMetadataDoesNotManage(
      String typed, List<String> expected) {
    Set<String> known = SearchIndexUtils.knownIndexNames(resolutionMappings());
    for (String clusterAlias : new String[] {"cluster", null}) {
      String resolved =
          SearchIndexUtils.getIndexOrAliasName(typed, resolutionMappings(), Map.of(), clusterAlias);
      assertEquals(
          expected,
          SearchIndexUtils.unknownIndexNames(resolved, known, clusterAlias),
          typed + " with cluster alias " + clusterAlias);
    }
  }

  static Stream<Arguments> typedIndexes() {
    return Stream.of(
        Arguments.of("table", List.of()),
        Arguments.of("table_search_index", List.of()),
        Arguments.of("all", List.of()),
        Arguments.of("dataAsset", List.of()),
        Arguments.of("nope_search_index", List.of("nope_search_index")),
        Arguments.of("table,nope", List.of("nope")),
        Arguments.of("nope,nope", List.of("nope")),
        Arguments.of("nope*", List.of()),
        Arguments.of("di-data-assets-table", List.of()));
  }

  @Test
  void unknownIndexNamesStripsTheClusterPrefixTheCallerAlreadyTyped() {
    Set<String> known = SearchIndexUtils.knownIndexNames(resolutionMappings());
    assertEquals(
        List.of(),
        SearchIndexUtils.unknownIndexNames("cluster_table_search_index", known, "cluster"));
    assertEquals(
        List.of("nope"), SearchIndexUtils.unknownIndexNames("cluster_nope", known, "cluster"));
  }

  @Test
  void unknownIndexNamesKeepsServerErrorWhenItCannotClassify() {
    assertEquals(List.of(), SearchIndexUtils.unknownIndexNames("nope", Set.of(), "cluster"));
    assertEquals(List.of(), SearchIndexUtils.unknownIndexNames(null, Set.of("table"), null));
  }

  @Test
  void getIndexOrAliasNamePreservesNullAndUnknownTargetsWithoutRegistry() {
    assertNull(SearchIndexUtils.getIndexOrAliasName(null, null, null, null));
    assertEquals("", SearchIndexUtils.getIndexOrAliasName("", null, null, "cluster"));
    assertEquals("unknown", SearchIndexUtils.getIndexOrAliasName("unknown", null, null, null));
    assertEquals(
        "cluster_unknown", SearchIndexUtils.getIndexOrAliasName("unknown", null, null, "cluster"));
  }

  @Test
  void testParseHelpersAndRemoveFieldByPathSupportsNestedLists() {
    UUID followerId = UUID.randomUUID();
    UUID ownerId = UUID.randomUUID();
    List<EntityReference> refs =
        List.of(new EntityReference().withId(followerId), new EntityReference().withId(ownerId));
    List<TagLabel> tags = List.of(new TagLabel().withTagFQN("PII.Sensitive"));
    Map<String, Object> owner =
        new HashMap<>(Map.of("name", "alice", "email", "alice@example.com"));
    Map<String, Object> column1 = new HashMap<>(Map.of("name", "id", "description", "identifier"));
    Map<String, Object> column2 = new HashMap<>(Map.of("name", "amount", "description", "metric"));
    Map<String, Object> doc = new HashMap<>();
    doc.put("owner", owner);
    doc.put("columns", new ArrayList<>(List.of(column1, column2)));
    doc.put("simple", "value");

    assertEquals(
        List.of(followerId.toString(), ownerId.toString()), SearchIndexUtils.parseFollowers(refs));
    assertEquals(
        List.of(followerId.toString(), ownerId.toString()), SearchIndexUtils.parseOwners(refs));
    assertEquals(List.of(), SearchIndexUtils.parseFollowers(null));
    assertEquals(List.of(), SearchIndexUtils.parseOwners(null));
    assertSame(tags, SearchIndexUtils.parseTags(tags));
    assertEquals(List.of(), SearchIndexUtils.parseTags(null));

    SearchIndexUtils.removeNonIndexableFields(
        doc, Set.of("owner.email", "columns.description", "simple"));

    assertFalse(owner.containsKey("email"));
    assertFalse(column1.containsKey("description"));
    assertFalse(column2.containsKey("description"));
    assertFalse(doc.containsKey("simple"));
  }

  @Test
  void testNormalizeFollowersExpandsIdStringsIntoEntityReferences() {
    UUID followerId = UUID.randomUUID();
    Map<String, Object> source = new HashMap<>();
    source.put("id", UUID.randomUUID().toString());
    source.put("name", "test-page");
    source.put("pageType", "Article");
    source.put("followers", new ArrayList<>(List.of(followerId.toString())));

    assertThrows(
        IllegalArgumentException.class,
        () -> JsonUtils.readOrConvertValueLenient(source, Page.class));

    SearchIndexUtils.normalizeFollowers(source);
    Page page = JsonUtils.readOrConvertValueLenient(source, Page.class);

    assertEquals(1, page.getFollowers().size());
    EntityReference follower = page.getFollowers().getFirst();
    assertEquals(followerId, follower.getId());
    assertEquals(Entity.USER, follower.getType());
  }

  @Test
  void testNormalizeFollowersLeavesEmptyOrMissingFollowersUntouched() {
    Map<String, Object> missing = new HashMap<>();
    missing.put("name", "no-followers");
    SearchIndexUtils.normalizeFollowers(missing);
    assertFalse(missing.containsKey("followers"));

    Map<String, Object> empty = new HashMap<>();
    empty.put("followers", new ArrayList<>());
    SearchIndexUtils.normalizeFollowers(empty);
    assertEquals(List.of(), empty.get("followers"));
  }

  @Test
  void testBuildAggregationTreeAndParseMetricAggregationReport() {
    SearchAggregation aggregation =
        SearchIndexUtils.buildAggregationTree(
            "bucketName=team:aggType=terms:field=owner.name,"
                + "bucketName=max_ts:aggType=max:field=timestamp");
    DataQualityReportMetadata metadata = aggregation.getAggregationMetadata();
    JsonObject aggregationResults =
        Json.createObjectBuilder()
            .add(
                "sterms#team",
                Json.createObjectBuilder()
                    .add(
                        "buckets",
                        Json.createArrayBuilder()
                            .add(
                                Json.createObjectBuilder()
                                    .add("key", "analytics")
                                    .add(
                                        "max#max_ts",
                                        Json.createObjectBuilder().add("value", 42)))))
            .build();

    assertEquals(List.of("sterms#team", "max#max_ts"), metadata.getKeys());
    assertEquals(List.of("owner.name"), metadata.getDimensions());
    assertEquals(List.of("timestamp"), metadata.getMetrics());
    assertEquals("team", aggregation.getAggregationTree().getChildren().get(0).getName());
    assertEquals(
        "max_ts",
        aggregation.getAggregationTree().getChildren().get(0).getChildren().get(0).getName());

    DataQualityReport report =
        SearchIndexUtils.parseAggregationResults(Optional.of(aggregationResults), metadata);
    Datum datum = report.getData().get(0);
    assertEquals("analytics", datum.getAdditionalProperties().get("owner.name"));
    assertEquals("42", datum.getAdditionalProperties().get("timestamp"));
  }

  @Test
  void testParseAggregationResultsForLeafTermsAggregation() {
    SearchAggregation aggregation =
        SearchIndexUtils.buildAggregationTree(
            "bucketName=status_counts:aggType=terms:field=testCaseResult.testCaseStatus");
    DataQualityReportMetadata metadata = aggregation.getAggregationMetadata();
    JsonObject aggregationResults =
        Json.createObjectBuilder()
            .add(
                "sterms#status_counts",
                Json.createObjectBuilder()
                    .add(
                        "buckets",
                        Json.createArrayBuilder()
                            .add(
                                Json.createObjectBuilder()
                                    .add("key", "Success")
                                    .add("doc_count", 3))))
            .build();

    DataQualityReport report =
        SearchIndexUtils.parseAggregationResults(Optional.of(aggregationResults), metadata);
    Datum datum = report.getData().get(0);
    assertEquals("Success", datum.getAdditionalProperties().get("testCaseResult.testCaseStatus"));
    assertEquals("3", datum.getAdditionalProperties().get("document_count"));
  }

  @Test
  void testDescriptionAndTagSourceProcessing() {
    TagLabel manualTag =
        new TagLabel().withTagFQN("PII.Sensitive").withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel manualTier =
        new TagLabel().withTagFQN("Tier.Tier1").withLabelType(TagLabel.LabelType.MANUAL);
    Column column =
        new Column()
            .withName("amount")
            .withDescription("column description")
            .withTags(List.of(manualTier));
    ChangeSummaryMap changeSummaryMap =
        new ChangeSummaryMap()
            .withAdditionalProperty(
                "description",
                new ChangeSummary()
                    .withChangedBy("collateaiapplicationbot")
                    .withChangeSource(ChangeSource.MANUAL))
            .withAdditionalProperty(
                "columns.amount.description",
                new ChangeSummary()
                    .withChangedBy("analyst")
                    .withChangeSource(ChangeSource.SUGGESTED));
    Table table =
        new Table()
            .withDescription("table description")
            .withTags(List.of(manualTag))
            .withColumns(List.of(column))
            .withChangeDescription(new ChangeDescription().withChangeSummary(changeSummaryMap));

    SearchIndexUtils.TagAndTierSources tagAndTierSources =
        SearchIndexUtils.processTagAndTierSources(table);
    Map<String, Integer> descriptionSources =
        SearchIndexUtils.processDescriptionSources(
            table, changeSummaryMap.getAdditionalProperties());

    assertTrue(SearchIndexUtils.hasColumns(table));
    assertFalse(SearchIndexUtils.hasColumns(new Topic()));
    assertEquals(
        ChangeSource.SUGGESTED.value(),
        SearchIndexUtils.getDescriptionSource(
            "table description", changeSummaryMap.getAdditionalProperties(), "description"));
    assertNull(
        SearchIndexUtils.getDescriptionSource(
            null, changeSummaryMap.getAdditionalProperties(), "description"));
    assertEquals(
        changeSummaryMap.getAdditionalProperties(), SearchIndexUtils.getChangeSummaryMap(table));
    assertEquals(1, tagAndTierSources.getTagSources().get(TagLabel.LabelType.MANUAL.value()));
    assertEquals(1, tagAndTierSources.getTierSources().get(TagLabel.LabelType.MANUAL.value()));
    assertEquals(2, descriptionSources.get(ChangeSource.SUGGESTED.value()));
  }

  @Test
  void testAiBotAppliedTagsCountAsGenerated() {
    TagLabel botTag =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withAppliedBy("collateaiapplicationbot");
    TagLabel botTier =
        new TagLabel()
            .withTagFQN("Tier.Tier1")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withAppliedBy("aiautomationapplicationbot");
    TagLabel humanTag =
        new TagLabel()
            .withTagFQN("PersonalData.Personal")
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withAppliedBy("analyst");
    Table table = new Table().withTags(List.of(botTag, botTier, humanTag));

    SearchIndexUtils.TagAndTierSources tagAndTierSources =
        SearchIndexUtils.processTagAndTierSources(table);

    assertEquals(1, tagAndTierSources.getTagSources().get(TagLabel.LabelType.GENERATED.value()));
    assertEquals(1, tagAndTierSources.getTierSources().get(TagLabel.LabelType.GENERATED.value()));
    assertEquals(1, tagAndTierSources.getTagSources().get(TagLabel.LabelType.MANUAL.value()));
    assertNull(tagAndTierSources.getTierSources().get(TagLabel.LabelType.MANUAL.value()));
  }

  @Test
  void testSearchAggregationBuilderHelpers() {
    SearchAggregationNode termNode = SearchAggregation.terms("team", "owner.name", 25);
    SearchAggregationNode topHitsNode = SearchAggregation.topHits("latest", 1, "timestamp", "desc");
    SearchAggregationNode filterNode =
        SearchAggregation.filter("only_failed", "{\"term\":{\"status\":\"Failed\"}}");
    SearchAggregationNode maxNode = SearchAggregation.max("max_ts", "timestamp");
    SearchAggregationNode countNode = SearchAggregation.valueCount("count", "id");
    SearchAggregationNode selectorNode =
        SearchAggregation.bucketSelector("threshold", "params.count > 1", "count", "value");
    SearchAggregationNode sortNode =
        SearchAggregation.bucketSort("sort", 10, 5, "timestamp", "desc");
    SearchAggregationNode statsNode = SearchAggregation.statsBucket("stats", "team>count");
    SearchAggregationNode root = new SearchAggregationNode("root", "root", null);
    SearchAggregationNode emptyNode = new SearchAggregationNode();
    SearchAggregation parsedWithSiblings =
        SearchIndexUtils.buildAggregationTree(
            "bucketName=team:aggType=terms:field=owner.name::"
                + "bucketName=latest:aggType=top_hits:size=1&sort_field=timestamp&sort_order=desc");

    root.addChild(termNode);
    termNode.addChild(maxNode);
    emptyNode.addChild(filterNode);
    SearchAggregation aggregation = SearchAggregation.fromTree(root);

    assertEquals("terms", termNode.getType());
    assertEquals("25", termNode.getValue().get("size"));
    assertEquals("desc", topHitsNode.getValue().get("sort_order"));
    assertEquals("{\"term\":{\"status\":\"Failed\"}}", filterNode.getValue().get("query"));
    assertEquals("timestamp", maxNode.getValue().get("field"));
    assertEquals("id", countNode.getValue().get("field"));
    assertEquals("params.count > 1", selectorNode.getValue().get("script"));
    assertEquals("10", sortNode.getValue().get("size"));
    assertEquals("team>count", statsNode.getValue().get("buckets_path"));
    assertEquals(1, emptyNode.getChildren().size());
    assertEquals(
        List.of("sterms#team", "max#max_ts"), aggregation.getAggregationMetadata().getKeys());
    assertEquals(2, parsedWithSiblings.getAggregationTree().getChildren().size());
    assertEquals(
        "top_hits", parsedWithSiblings.getAggregationTree().getChildren().get(1).getType());
    assertEquals(
        "timestamp",
        parsedWithSiblings.getAggregationTree().getChildren().get(1).getValue().get("sort_field"));
  }

  @Test
  void testBuildTypedCustomPropertiesSupportsDifferentPropertyTypes() {
    UUID ownerId = UUID.randomUUID();
    Map<String, Object> ownerRef =
        new HashMap<>(
            Map.of(
                "id", ownerId.toString(),
                "type", "user",
                "name", "alice",
                "fullyQualifiedName", "user.alice",
                "displayName", "Alice"));
    Map<String, Object> extension = new HashMap<>();
    extension.put("age", 7);
    extension.put("score", "7.5");
    extension.put("observedAt", "1700000000000");
    extension.put("interval", new HashMap<>(Map.of("start", 1L, "end", 2L)));
    extension.put("releaseDate", "2026-03-09");
    extension.put("owner", ownerRef);
    extension.put("reviewers", List.of(ownerRef));
    extension.put("status", List.of("READY", "FAILED"));
    extension.put("markdownBody", "hello");
    extension.put(
        "tableData", new HashMap<>(Map.of("rows", List.of(Map.of("c1", "foo", "c2", 2)))));
    extension.put(
        "link", new HashMap<>(Map.of("url", "https://example.com", "displayText", "Docs")));
    extension.put("genericList", List.of("alpha", 2, true));
    extension.put(
        "genericEntityMap",
        new HashMap<>(
            Map.of(
                "id", ownerId.toString(),
                "type", "user",
                "name", "alice",
                "fullyQualifiedName", "user.alice",
                "displayName", "Alice")));
    extension.put("genericIntervalMap", new HashMap<>(Map.of("start", "2024", "end", "2025")));
    extension.put(
        "genericLinkMap",
        new HashMap<>(Map.of("url", "https://docs.example.com", "displayText", "Reference")));
    extension.put(
        "genericRowsMap",
        new HashMap<>(Map.of("rows", List.of(Map.of("first", "alpha", "second", "beta")))));
    extension.put("genericFallbackMap", new HashMap<>(Map.of("code", "A1", "score", 99)));
    extension.put("badNumber", "not-a-number");
    extension.put("badTimestamp", "not-a-long");

    try (MockedStatic<TypeRegistry> typeRegistry =
        org.mockito.Mockito.mockStatic(TypeRegistry.class)) {
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "age"))
          .thenReturn("integer");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "score"))
          .thenReturn("number");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "observedAt"))
          .thenReturn("timestamp");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "interval"))
          .thenReturn("timeInterval");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "releaseDate"))
          .thenReturn("date-cp");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "owner"))
          .thenReturn("entityReference");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "reviewers"))
          .thenReturn("entityReferenceList");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "status"))
          .thenReturn("enum");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "markdownBody"))
          .thenReturn("markdown");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "tableData"))
          .thenReturn("table-cp");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "link"))
          .thenReturn("hyperlink-cp");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "genericList"))
          .thenThrow(new IllegalStateException("missing"));
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "genericEntityMap"))
          .thenThrow(new IllegalStateException("missing"));
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "genericIntervalMap"))
          .thenThrow(new IllegalStateException("missing"));
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "genericLinkMap"))
          .thenThrow(new IllegalStateException("missing"));
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "genericRowsMap"))
          .thenThrow(new IllegalStateException("missing"));
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "genericFallbackMap"))
          .thenThrow(new IllegalStateException("missing"));
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "badNumber"))
          .thenReturn("integer");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("table", "badTimestamp"))
          .thenReturn("timestamp");

      List<Map<String, Object>> typedProperties =
          SearchIndexUtils.buildTypedCustomProperties(extension, "table");

      assertEquals(List.of(), SearchIndexUtils.buildTypedCustomProperties(null, "table"));
      assertEquals(7L, entryByName(typedProperties, "age").get("longValue"));
      assertEquals(7.5, entryByName(typedProperties, "score").get("doubleValue"));
      assertEquals(1700000000000L, entryByName(typedProperties, "observedAt").get("longValue"));
      assertEquals(1L, entryByName(typedProperties, "interval").get("start"));
      assertEquals("2026-03-09", entryByName(typedProperties, "releaseDate").get("stringValue"));
      assertEquals(ownerId.toString(), entryByName(typedProperties, "owner").get("refId"));
      assertEquals("Alice", entryByName(typedProperties, "owner").get("stringValue"));
      assertEquals(ownerId.toString(), entryByName(typedProperties, "reviewers").get("refId"));
      assertEquals(2, entriesByName(typedProperties, "status").size());
      assertEquals("hello", entryByName(typedProperties, "markdownBody").get("textValue"));
      assertEquals("foo", entryByName(typedProperties, "tableData.rows.c1").get("stringValue"));
      assertEquals("2", entryByName(typedProperties, "tableData.rows.c2").get("textValue"));
      assertEquals("Docs", entryByName(typedProperties, "link.displayText").get("stringValue"));
      assertEquals(
          "https://example.com", entryByName(typedProperties, "link.url").get("textValue"));
      assertEquals("unknown", entryByName(typedProperties, "genericList").get("propertyType"));
      assertEquals("alpha 2 true", entryByName(typedProperties, "genericList").get("stringValue"));
      assertEquals(
          "Alice alice user.alice",
          entryByName(typedProperties, "genericEntityMap").get("stringValue"));
      assertEquals(
          "2024 2025", entryByName(typedProperties, "genericIntervalMap").get("stringValue"));
      assertEquals(
          "Reference https://docs.example.com",
          entryByName(typedProperties, "genericLinkMap").get("stringValue"));
      assertContainsWords(
          entryByName(typedProperties, "genericRowsMap").get("stringValue").toString(),
          "alpha",
          "beta");
      assertContainsWords(
          entryByName(typedProperties, "genericFallbackMap").get("stringValue").toString(),
          "A1",
          "99");
      assertEquals("not-a-number", entryByName(typedProperties, "badNumber").get("stringValue"));
      assertEquals("not-a-long", entryByName(typedProperties, "badTimestamp").get("stringValue"));
    }
  }

  @Test
  void testTransformColumnExtensionsAtPathRecursesIntoChildren() {
    Map<String, Object> childColumn = new HashMap<>();
    childColumn.put("name", "child");
    childColumn.put("extension", new HashMap<>(Map.of("status", "READY")));

    Map<String, Object> topLevelColumn = new HashMap<>();
    topLevelColumn.put("name", "amount");
    topLevelColumn.put("extension", new HashMap<>(Map.of("age", 5)));
    topLevelColumn.put("children", new ArrayList<>(List.of(childColumn)));

    Map<String, Object> nestedColumn = new HashMap<>();
    nestedColumn.put(
        "extension",
        new HashMap<>(Map.of("link", new HashMap<>(Map.of("url", "https://example.com")))));

    Map<String, Object> nestedDataModel = new HashMap<>();
    nestedDataModel.put("columns", new ArrayList<>(List.of(nestedColumn)));

    Map<String, Object> doc = new HashMap<>();
    doc.put("columns", new ArrayList<>(List.of(topLevelColumn)));
    doc.put("dataModel", nestedDataModel);

    try (MockedStatic<TypeRegistry> typeRegistry =
        org.mockito.Mockito.mockStatic(TypeRegistry.class)) {
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("tableColumn", "age"))
          .thenReturn("integer");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("tableColumn", "status"))
          .thenReturn("enum");
      typeRegistry
          .when(() -> TypeRegistry.getCustomPropertyType("nestedColumn", "link"))
          .thenReturn("hyperlink-cp");

      SearchIndexUtils.transformColumnExtensions(doc, "tableColumn");
      SearchIndexUtils.transformColumnExtensionsAtPath(doc, "dataModel.columns", "nestedColumn");
      SearchIndexUtils.transformColumnExtensionsAtPath(
          new HashMap<>(), "missing.columns", "tableColumn");

      assertTrue(topLevelColumn.containsKey("customPropertiesTyped"));
      assertTrue(childColumn.containsKey("customPropertiesTyped"));
      assertTrue(nestedColumn.containsKey("customPropertiesTyped"));
      assertEquals(1, ((List<?>) topLevelColumn.get("customPropertiesTyped")).size());
      assertEquals(
          "READY",
          entryByName(castEntries(childColumn.get("customPropertiesTyped")), "status")
              .get("stringValue"));
      assertEquals(
          "https://example.com",
          entryByName(castEntries(nestedColumn.get("customPropertiesTyped")), "link.url")
              .get("textValue"));
    }
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> castEntries(Object entries) {
    return (List<Map<String, Object>>) entries;
  }

  private static Map<String, Object> entryByName(List<Map<String, Object>> entries, String name) {
    return entries.stream()
        .filter(entry -> name.equals(entry.get("name")))
        .findFirst()
        .orElseThrow();
  }

  private static List<Map<String, Object>> entriesByName(
      List<Map<String, Object>> entries, String name) {
    return entries.stream().filter(entry -> name.equals(entry.get("name"))).toList();
  }

  private static void assertContainsWords(String value, String... expectedWords) {
    Set<String> actualWords = Set.of(value.split(" "));
    assertEquals(Set.of(expectedWords), actualWords);
  }

  @Test
  void stripDocMapIfOversizedDropsColumnTreeWhenStillTooLargeAfterLineage() {
    Map<String, Object> doc = oversizedContainerDoc();
    int before = JsonUtils.pojoToJson(doc).getBytes(StandardCharsets.UTF_8).length;

    Map<String, Object> stripped =
        SearchIndexUtils.stripDocMapIfOversized(doc, 4096, "doc-1", "container");

    int after = JsonUtils.pojoToJson(stripped).getBytes(StandardCharsets.UTF_8).length;
    assertTrue(after < before, "doc should shrink");
    assertTrue(after <= 4096, "doc should fit under the cap after the column tree is stripped");
    assertColumnTreeStripped(stripped, 3);
  }

  @Test
  void stripLineageForSizeCountsALoneSurrogateAsOneReplacementByte() {
    final String json = "{\"name\":\"\uD800\"}";
    assertSame(json, SearchIndexUtils.stripLineageForSize(json, 12, "doc-1", Entity.TABLE));
  }

  @Test
  void aLoneSurrogateIsEscapedWhenWritingTheDocument() throws Exception {
    final var document = SearchIndexUtils.measureUtf8("{\"name\":\"\uD800\"}");
    assertEquals(12, document.bytes());
    assertArrayEquals(
        "{\"name\":\"\\uD800\"}".getBytes(StandardCharsets.UTF_8),
        JsonUtils.getObjectMapper().writeValueAsBytes(document.jsonValue()));
  }

  @Test
  void stripLineageForSizeDropsColumnTreeWhenStillTooLargeAfterLineage() {
    String json = JsonUtils.pojoToJson(oversizedContainerDoc());

    String stripped = SearchIndexUtils.stripLineageForSize(json, 4096, "doc-2", "container");

    assertTrue(stripped.getBytes(StandardCharsets.UTF_8).length <= 4096);
    assertFalse(stripped.contains("\"children\""), "nested children stripped from JSON");
    assertFalse(stripped.contains("columnNamesFuzzy"), "derived columnNamesFuzzy stripped");
  }

  @Test
  void stripDocMapIfOversizedLeavesNormalContainerUntouched() {
    Map<String, Object> doc = new HashMap<>();
    doc.put("id", UUID.randomUUID().toString());
    Map<String, Object> dataModel = new HashMap<>();
    dataModel.put("columns", new ArrayList<>(List.of(columnWithChildren("c1", 2))));
    doc.put("dataModel", dataModel);
    doc.put("columnNames", List.of("c1"));

    Map<String, Object> result =
        SearchIndexUtils.stripDocMapIfOversized(doc, 10 * 1024 * 1024, "doc-3", "container");

    assertColumnsRetainChildren(result);
    assertTrue(result.containsKey("columnNames"), "normal doc keeps columnNames");
  }

  @Test
  @SuppressWarnings("unchecked")
  void stripColumnTreeForSizeAlsoHandlesTopLevelTableColumns() {
    Map<String, Object> doc = new HashMap<>();
    doc.put("columns", new ArrayList<>(List.of(columnWithChildren("c1", 3))));
    doc.put("columnNames", List.of("c1", "c1.a"));
    doc.put("columnNamesFuzzy", "c1 c1.a");

    SearchIndexUtils.stripColumnTreeForSize(doc);

    List<Map<String, Object>> columns = (List<Map<String, Object>>) doc.get("columns");
    assertFalse(columns.get(0).containsKey("children"), "table columns lose children too");
    assertFalse(doc.containsKey("columnNames"));
    assertFalse(doc.containsKey("columnNamesFuzzy"));
  }

  @SuppressWarnings("unchecked")
  private static void assertColumnTreeStripped(Map<String, Object> doc, int expectedTopLevel) {
    Map<String, Object> dataModel = (Map<String, Object>) doc.get("dataModel");
    List<Map<String, Object>> columns = (List<Map<String, Object>>) dataModel.get("columns");
    assertEquals(expectedTopLevel, columns.size(), "top-level columns are kept");
    for (Map<String, Object> column : columns) {
      assertFalse(column.containsKey("children"), "nested children are stripped");
    }
    assertFalse(doc.containsKey("columnNames"), "derived columnNames is stripped");
    assertFalse(doc.containsKey("columnNamesFuzzy"), "derived columnNamesFuzzy is stripped");
  }

  @SuppressWarnings("unchecked")
  private static void assertColumnsRetainChildren(Map<String, Object> doc) {
    Map<String, Object> dataModel = (Map<String, Object>) doc.get("dataModel");
    List<Map<String, Object>> columns = (List<Map<String, Object>>) dataModel.get("columns");
    assertTrue(columns.get(0).containsKey("children"), "small doc keeps children");
  }

  private static Map<String, Object> oversizedContainerDoc() {
    Map<String, Object> doc = new HashMap<>();
    doc.put("id", UUID.randomUUID().toString());
    doc.put("name", "huge_container");
    List<Map<String, Object>> columns = new ArrayList<>();
    List<String> flattened = new ArrayList<>();
    for (int c = 0; c < 3; c++) {
      columns.add(columnWithChildren("col" + c, 2000));
      for (int i = 0; i < 2000; i++) {
        flattened.add("col" + c + ".child" + i);
      }
    }
    Map<String, Object> dataModel = new HashMap<>();
    dataModel.put("columns", columns);
    doc.put("dataModel", dataModel);
    doc.put("columnNames", flattened);
    doc.put("columnNamesFuzzy", String.join(" ", flattened));
    return doc;
  }

  private static Map<String, Object> columnWithChildren(String name, int childCount) {
    Map<String, Object> column = new HashMap<>();
    column.put("name", name);
    column.put("dataType", "STRUCT");
    List<Map<String, Object>> children = new ArrayList<>();
    for (int i = 0; i < childCount; i++) {
      Map<String, Object> child = new HashMap<>();
      child.put("name", "child" + i);
      child.put("dataType", "VARCHAR");
      child.put("description", "child column with descriptive text to add bytes " + i);
      children.add(child);
    }
    column.put("children", children);
    return column;
  }
}
