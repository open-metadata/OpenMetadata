package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.exists;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.must;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.mustNot;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.should;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.term;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.tests.search.AdvancedSearchSeed.AssetPair;
import org.openmetadata.it.tests.search.AdvancedSearchSeed.Pointer;
import org.openmetadata.it.tests.search.AdvancedSearchSeed.Seeded;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * Runs the {@code query_filter} each Explore advanced-search condition sends against the real
 * index mapping and asserts which seeded documents it keeps. The browser tests pin the JSON the
 * query builder writes; this pins what that JSON matches. Values are sent lowercased, as the UI
 * sends the aggregation keys of the lowercase-normalized keyword fields.
 */
@Tag(TestLane.SEARCH_CLUSTER)
@ExtendWith(TestNamespaceExtension.class)
class AdvancedSearchQueryFilterIT {

  private static final String DESCRIPTION_FIELD = "description";
  private static final String DESCRIPTION_STATUS_FIELD = "descriptionStatus";
  private static final String ENTITY_STATUS_FIELD = "entityStatus";
  private static final String COLUMN_TAGS_FIELD = "columns.tags.tagFQN";
  private static final String ABSENT_WORD = "xyzzyquux";
  private static final String STATUS_FIXTURE = "Entity status fixture";

  private static TestNamespace seedNamespace;
  private static Map<AssetPair, Seeded> seeded;

  /** An advanced-search field, the pair it is seeded on, and where the matching doc holds it. */
  enum SearchField {
    OWNERS("ownerDisplayName", AssetPair.TABLES, Pointer.OWNER, true),
    TAGS("tags.tagFQN", AssetPair.TABLES, Pointer.TAG, true),
    TIER("tier.tagFQN", AssetPair.TOPICS, Pointer.TIER, true),
    SERVICE("service.displayName.keyword", AssetPair.TABLES, Pointer.SERVICE, false),
    DATABASE("database.displayName.keyword", AssetPair.TABLES, Pointer.DATABASE, false),
    DATABASE_SCHEMA(
        "databaseSchema.displayName.keyword", AssetPair.TABLES, Pointer.DATABASE_SCHEMA, false),
    COLUMN("columns.name.keyword", AssetPair.TABLES, Pointer.COLUMN, false),
    DISPLAY_NAME("displayName.keyword", AssetPair.TABLES, Pointer.DISPLAY_NAME, false),
    SERVICE_TYPE("serviceType", AssetPair.TABLES, Pointer.SERVICE_TYPE, false),
    SCHEMA_FIELD(
        "messageSchema.schemaFields.name.keyword", AssetPair.TOPICS, Pointer.SCHEMA_FIELD, true),
    CONTAINER_COLUMN(
        "dataModel.columns.name.keyword", AssetPair.CONTAINERS, Pointer.CONTAINER_COLUMN, true),
    DATA_MODEL_TYPE("dataModelType", AssetPair.DATA_MODELS, Pointer.DATA_MODEL_TYPE, false),
    FIELD("fields.name.keyword", AssetPair.SEARCH_INDEXES, Pointer.FIELD, false),
    TASK("tasks.displayName.keyword", AssetPair.PIPELINES, Pointer.TASK, true),
    DOMAINS("domains.displayName.keyword", AssetPair.TABLES, Pointer.DOMAIN, true),
    NAME("name.keyword", AssetPair.TABLES, Pointer.NAME, false),
    PROJECT("project.keyword", AssetPair.DATA_MODELS, Pointer.PROJECT, true),
    CHART("charts.displayName.keyword", AssetPair.DASHBOARDS, Pointer.CHART, true),
    RESPONSE_SCHEMA_FIELD(
        "responseSchema.schemaFields.name.keyword",
        AssetPair.API_ENDPOINTS,
        Pointer.RESPONSE_SCHEMA_FIELD,
        true),
    REQUEST_SCHEMA_FIELD(
        "requestSchema.schemaFields.name.keyword",
        AssetPair.API_ENDPOINTS,
        Pointer.REQUEST_SCHEMA_FIELD,
        true),
    DATA_PRODUCT("dataProducts.displayName.keyword", AssetPair.TABLES, Pointer.DATA_PRODUCT, true);

    final String field;
    final AssetPair pair;
    final String pointer;
    final boolean isMissingOnOther;

    SearchField(String field, AssetPair pair, String pointer, boolean isMissingOnOther) {
      this.field = field;
      this.pair = pair;
      this.pointer = pointer;
      this.isMissingOnOther = isMissingOnOther;
    }
  }

  /** Which of the pair a condition keeps: the matching asset, the other, both or neither. */
  private enum Kept {
    MATCHING,
    OTHER,
    BOTH,
    NEITHER
  }

  /** The advanced-search conditions, each with the clause the query builder writes. */
  enum Condition {
    EQUALS,
    NOT_EQUALS,
    CONTAINS,
    NOT_CONTAINS,
    ANY_IN,
    NOT_IN,
    IS_NULL,
    IS_NOT_NULL;

    Map<String, Object> clause(String field, String value) {
      return switch (this) {
        case EQUALS -> term(field, value);
        case NOT_EQUALS -> mustNot(term(field, value));
        case CONTAINS -> contains(field, value);
        case NOT_CONTAINS -> mustNot(contains(field, value));
        case ANY_IN -> should(List.of(term(field, value)));
        case NOT_IN -> must(List.of(mustNot(term(field, value))));
        case IS_NULL -> mustNot(exists(field));
        case IS_NOT_NULL -> exists(field);
      };
    }

    Kept kept(boolean isMissingOnOther) {
      return switch (this) {
        case EQUALS, CONTAINS, ANY_IN -> Kept.MATCHING;
        case NOT_EQUALS, NOT_CONTAINS, NOT_IN -> Kept.OTHER;
        case IS_NULL -> isMissingOnOther ? Kept.OTHER : Kept.NEITHER;
        case IS_NOT_NULL -> isMissingOnOther ? Kept.MATCHING : Kept.BOTH;
      };
    }
  }

  private record Expectation(String label, Map<String, Object> clause, Set<String> kept) {}

  @BeforeAll
  static void seed() {
    seedNamespace = new TestNamespace(AdvancedSearchQueryFilterIT.class.getSimpleName());
    seedNamespace.setMethodId("seed");
    seeded = AdvancedSearchSeed.seed(seedNamespace);
  }

  @AfterAll
  static void cleanup() {
    NamespaceCleanup.deleteRoots(seedNamespace.drainTrackedRoots());
  }

  static Stream<Arguments> fieldsAndConditions() {
    return Arrays.stream(SearchField.values())
        .flatMap(
            field ->
                Arrays.stream(Condition.values()).map(condition -> Arguments.of(field, condition)));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("fieldsAndConditions")
  void everyConditionMatchesOnTheRealMapping(SearchField field, Condition condition) {
    Seeded pair = seeded.get(field.pair);
    String expected = pair.expected().get(field.pointer);
    assertThat(pair.matchingDoc().at(field.pointer).asText())
        .as("indexed %s of the matching %s", field.pointer, field.pair)
        .isEqualTo(expected);
    String value = lower(expected);
    Map<String, Object> filter =
        SearchAssetFixtures.oneRule(condition.clause(field.field, value), pair.ids());

    // The seed waits through a realtime get-by-id, which sees a doc before the index refreshes;
    // a search only sees it after, so poll until the kept set settles.
    SearchAssetFixtures.awaitExactIds(
        String.format("%s %s '%s'", field.field, condition, value),
        filter,
        keptIds(pair, condition.kept(field.isMissingOnOther)));
  }

  @Test
  void entityStatusAcrossEntityTypes(TestNamespace ns) {
    EntityInterface<?> approvedTerm =
        withStatus(
            "glossaryTerms",
            GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns)),
            EntityStatus.APPROVED);
    EntityInterface<?> draftModel =
        withStatus("mlmodels", SearchAssetFixtures.createMlModel(ns), EntityStatus.DRAFT);
    EntityInterface<?> inReviewProduct =
        withStatus("dataProducts", createDataProduct(ns), EntityStatus.IN_REVIEW);
    List<String> ids = idsOf(approvedTerm, draftModel, inReviewProduct);

    awaitStatus(Condition.EQUALS, EntityStatus.APPROVED, ids, idsOf(approvedTerm));
    awaitStatus(Condition.EQUALS, EntityStatus.DRAFT, ids, idsOf(draftModel));
    awaitStatus(Condition.EQUALS, EntityStatus.IN_REVIEW, ids, idsOf(inReviewProduct));
    awaitStatus(
        Condition.NOT_EQUALS, EntityStatus.APPROVED, ids, idsOf(draftModel, inReviewProduct));
  }

  @Test
  void descriptionConditions(TestNamespace ns) {
    String phrase = "the word unique" + ns.uniqueShortId() + " to test";
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    Table table =
        createTable(
            ns,
            tableRequest(ns, schema, "described", List.of(column(null)))
                .withDescription(
                    "This is a table description containing " + phrase + " the search."));
    String described = table.getId().toString();
    String undescribed = createTable(ns, schema, "undescribed", null);
    List<String> ids = List.of(described, undescribed);
    awaitAllIndexed(ids);
    assertKept(ids, descriptionExpectations(phrase, described, undescribed));

    SearchAssetFixtures.patch(
        "tables",
        table,
        JsonUtils.valueToTree(
            List.of(SearchAssetFixtures.addOperation("/description", "<p></p>"))));
    assertKept(
        ids,
        List.of(
            new Expectation(
                "cleared description", mustNot(exists(DESCRIPTION_FIELD)), Set.copyOf(ids)),
            new Expectation(
                "status after clearing",
                term(DESCRIPTION_STATUS_FIELD, "INCOMPLETE"),
                Set.copyOf(ids))));
  }

  private static List<Expectation> descriptionExpectations(
      String phrase, String described, String undescribed) {
    return List.of(
        new Expectation("contains", matchPhrase(phrase), Set.of(described)),
        new Expectation("not contains", mustNot(matchPhrase(phrase)), Set.of(undescribed)),
        new Expectation(
            "not contains absent",
            mustNot(matchPhrase(ABSENT_WORD)),
            Set.of(described, undescribed)),
        new Expectation("is not null", exists(DESCRIPTION_FIELD), Set.of(described)),
        new Expectation("is null", mustNot(exists(DESCRIPTION_FIELD)), Set.of(undescribed)),
        new Expectation(
            "status complete", term(DESCRIPTION_STATUS_FIELD, "COMPLETE"), Set.of(described)),
        new Expectation(
            "status incomplete",
            term(DESCRIPTION_STATUS_FIELD, "INCOMPLETE"),
            Set.of(undescribed)));
  }

  @Test
  void columnTagConditions(TestNamespace ns) {
    String tag1 = tagFqn(ns, "tagone");
    String tag2 = tagFqn(ns, "tagtwo");
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    String table1 = createTable(ns, schema, "first", tag1);
    String table2 = createTable(ns, schema, "second", tag2);
    String untagged = createTable(ns, schema, "untagged", null);
    List<String> ids = List.of(table1, table2, untagged);
    awaitAllIndexed(ids);

    assertKept(ids, columnTagExpectations(tag1, tag2, table1, table2, untagged));
  }

  private static List<Expectation> columnTagExpectations(
      String tag1, String tag2, String table1, String table2, String untagged) {
    Map<String, Object> anyIn =
        should(List.of(term(COLUMN_TAGS_FIELD, lower(tag1)), term(COLUMN_TAGS_FIELD, lower(tag2))));
    return List.of(
        columnTag(Condition.EQUALS, tag1, Set.of(table1)),
        columnTag(Condition.EQUALS, tag2, Set.of(table2)),
        columnTag(Condition.NOT_EQUALS, tag1, Set.of(table2, untagged)),
        columnTag(Condition.CONTAINS, tag1, Set.of(table1)),
        columnTag(Condition.NOT_CONTAINS, tag1, Set.of(table2, untagged)),
        new Expectation("any in tag1, tag2", anyIn, Set.of(table1, table2)),
        columnTag(Condition.NOT_IN, tag1, Set.of(table2, untagged)),
        columnTag(Condition.IS_NOT_NULL, tag1, Set.of(table1, table2)),
        columnTag(Condition.IS_NULL, tag1, Set.of(untagged)));
  }

  private static Expectation columnTag(Condition condition, String tag, Set<String> kept) {
    return new Expectation(
        condition + " " + tag, condition.clause(COLUMN_TAGS_FIELD, lower(tag)), kept);
  }

  /** Every document carries a descriptionStatus, so this waits until all of {@code ids} index. */
  private static void awaitAllIndexed(List<String> ids) {
    SearchAssetFixtures.awaitExactIds(
        "all fixtures indexed",
        SearchAssetFixtures.oneRule(exists(DESCRIPTION_STATUS_FIELD), ids),
        ids);
  }

  private static void assertKept(List<String> ids, List<Expectation> expectations) {
    expectations.forEach(
        expectation ->
            SearchAssetFixtures.awaitExactIds(
                expectation.label(),
                SearchAssetFixtures.oneRule(expectation.clause(), ids),
                expectation.kept()));
  }

  private static List<String> keptIds(Seeded pair, Kept kept) {
    return switch (kept) {
      case MATCHING -> List.of(pair.matchingId());
      case OTHER -> List.of(pair.otherId());
      case BOTH -> pair.ids();
      case NEITHER -> List.of();
    };
  }

  private static EntityInterface<?> withStatus(
      String collection, EntityInterface<?> entity, EntityStatus status) {
    SearchAssetFixtures.patch(
        collection,
        entity,
        JsonUtils.valueToTree(
            List.of(SearchAssetFixtures.addOperation("/entityStatus", status.value()))));
    return entity;
  }

  private static EntityInterface<?> createDataProduct(TestNamespace ns) {
    return SearchAssetFixtures.client()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix("status_product"))
                .withDomains(List.of(createDomainFqn(ns)))
                .withDescription(STATUS_FIXTURE));
  }

  private static String createDomainFqn(TestNamespace ns) {
    return ns.trackRoot(
            Entity.DOMAIN,
            SearchAssetFixtures.client()
                .domains()
                .create(
                    new CreateDomain()
                        .withName(ns.prefix("status_domain"))
                        .withDomainType(CreateDomain.DomainType.AGGREGATE)
                        .withDescription(STATUS_FIXTURE)))
        .getFullyQualifiedName();
  }

  private static void awaitStatus(
      Condition condition, EntityStatus status, List<String> ids, List<String> expected) {
    SearchAssetFixtures.awaitExactIds(
        "Status " + condition + " " + status,
        SearchAssetFixtures.oneRule(condition.clause(ENTITY_STATUS_FIELD, status.value()), ids),
        expected);
  }

  private static List<String> idsOf(EntityInterface<?>... entities) {
    return Arrays.stream(entities).map(entity -> entity.getId().toString()).toList();
  }

  private static String tagFqn(TestNamespace ns, String name) {
    return SearchAssetFixtures.createTag(ns, name).getFullyQualifiedName();
  }

  private static Column column(String tagFqn) {
    Column column = new Column().withName("tagged").withDataType(ColumnDataType.INT);
    return tagFqn == null
        ? column
        : column.withTags(List.of(SearchAssetFixtures.label(tagFqn, TagSource.CLASSIFICATION)));
  }

  private static String createTable(TestNamespace ns, String schema, String name, String tagFqn) {
    return createTable(ns, tableRequest(ns, schema, name, List.of(column(tagFqn))))
        .getId()
        .toString();
  }

  private static Table createTable(TestNamespace ns, CreateTable request) {
    return SearchAssetFixtures.client().tables().create(request);
  }

  private static CreateTable tableRequest(
      TestNamespace ns, String schema, String name, List<Column> columns) {
    return new CreateTable()
        .withName(ns.prefix(name))
        .withDatabaseSchema(schema)
        .withColumns(columns);
  }

  private static String lower(String value) {
    return value.toLowerCase(Locale.ROOT);
  }

  private static Map<String, Object> contains(String field, String value) {
    return Map.of("wildcard", Map.of(field, Map.of("value", "*" + value + "*")));
  }

  private static Map<String, Object> matchPhrase(String phrase) {
    return Map.of("match_phrase", Map.of(DESCRIPTION_FIELD, phrase));
  }
}
