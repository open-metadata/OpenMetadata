package org.openmetadata.it.tests;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.factories.APIServiceTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.tests.search.SearchAssetFixtures;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateAPICollection;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * The value suggestions of Explore's advanced search: for each field the request carries the index,
 * field and classification filter the UI sends, and the seeded value must come back as a bucket.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class AdvancedSearchSuggestionIT {

  private static final String DISPLAY_NAME = "displayName.keyword";
  private static final String FQN = "fullyQualifiedName";
  private static final String DESCRIPTION = "Advanced search suggestion fixture";
  private static final String NO_FILTER = "";
  private static final String TAGS_FILTER =
      "{\"query\":{\"bool\":{\"must_not\":["
          + "{\"term\":{\"classification.name.keyword\":\"tier\"}},"
          + "{\"term\":{\"classification.name.keyword\":\"certification\"}}]}}}";
  private static final String CLASSIFICATION_FILTER =
      "{\"query\":{\"bool\":{\"must\":{\"term\":{\"classification.name.keyword\":\"%s\"}}}}}";

  /** Each field as the UI asks for its suggestions, and how to seed the value it must suggest. */
  enum SuggestionField {
    DATABASE("database", DISPLAY_NAME, NO_FILTER, AdvancedSearchSuggestionIT::database),
    DATABASE_SCHEMA("databaseSchema", DISPLAY_NAME, NO_FILTER, AdvancedSearchSuggestionIT::schema),
    API_COLLECTION(
        "apiCollection", DISPLAY_NAME, NO_FILTER, AdvancedSearchSuggestionIT::apiCollection),
    GLOSSARY("glossary", DISPLAY_NAME, NO_FILTER, AdvancedSearchSuggestionIT::glossary),
    DOMAINS("domain", DISPLAY_NAME, NO_FILTER, AdvancedSearchSuggestionIT::domain),
    DATA_PRODUCT("dataProduct", DISPLAY_NAME, NO_FILTER, AdvancedSearchSuggestionIT::dataProduct),
    TAGS("tag,glossaryTerm", FQN, TAGS_FILTER, AdvancedSearchSuggestionIT::tag),
    CERTIFICATION(
        "tag", FQN, CLASSIFICATION_FILTER.formatted("certification"), ns -> "Certification.Gold"),
    TIER("tag", FQN, CLASSIFICATION_FILTER.formatted("tier"), ns -> "Tier.Tier1");

    private final String index;
    private final String field;
    private final String query;
    private final Function<TestNamespace, String> seed;

    SuggestionField(
        String index, String field, String query, Function<TestNamespace, String> seed) {
      this.index = index;
      this.field = field;
      this.query = query;
      this.seed = seed;
    }
  }

  @ParameterizedTest
  @EnumSource(SuggestionField.class)
  void suggestsTheSeededValue(SuggestionField suggestion, TestNamespace ns) {
    String expected = suggestion.seed.apply(ns).toLowerCase(Locale.ROOT);
    String typed = expected.substring(expected.lastIndexOf('.') + 1);

    SearchAssetFixtures.awaitResult(
        suggestion + " suggestions for " + typed,
        () -> bucketKeys(suggestion, typed),
        keys -> keys.contains(expected));
  }

  private static Set<String> bucketKeys(SuggestionField suggestion, String typed) {
    JsonNode aggregations =
        client()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/search/aggregate",
                null,
                JsonNode.class,
                options(suggestion, typed))
            .path("aggregations");
    Set<String> keys = new HashSet<>();
    aggregations.forEach(
        aggregation ->
            aggregation
                .path("buckets")
                .forEach(bucket -> keys.add(bucket.path("key").asText().toLowerCase(Locale.ROOT))));
    return keys;
  }

  private static RequestOptions options(SuggestionField suggestion, String typed) {
    return RequestOptions.builder()
        .queryParam("index", suggestion.index)
        .queryParam("field", suggestion.field)
        .queryParam("value", ".*" + typed + ".*")
        .queryParam("q", suggestion.query)
        .queryParam("deleted", "false")
        .build();
  }

  private static String token(TestNamespace ns, String kind) {
    return "sugg" + kind + ns.uniqueShortId().toLowerCase(Locale.ROOT);
  }

  private static String createDatabase(TestNamespace ns, String name) {
    String service = DatabaseServiceTestFactory.createPostgres(ns).getFullyQualifiedName();
    return client()
        .databases()
        .create(new CreateDatabase().withName(name).withDisplayName(name).withService(service))
        .getFullyQualifiedName();
  }

  private static String database(TestNamespace ns) {
    String name = token(ns, "db");
    createDatabase(ns, name);
    return name;
  }

  private static String schema(TestNamespace ns) {
    String name = token(ns, "schema");
    client()
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(name)
                .withDisplayName(name)
                .withDatabase(createDatabase(ns, token(ns, "db"))));
    return name;
  }

  private static String apiCollection(TestNamespace ns) {
    String name = token(ns, "collection");
    client()
        .apiCollections()
        .create(
            new CreateAPICollection()
                .withName(name)
                .withDisplayName(name)
                .withService(APIServiceTestFactory.createRest(ns).getFullyQualifiedName()));
    return name;
  }

  private static String glossary(TestNamespace ns) {
    String name = token(ns, "glossary");
    ns.trackRoot(
        Entity.GLOSSARY,
        client()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(name)
                    .withDisplayName(name)
                    .withDescription(DESCRIPTION)));
    return name;
  }

  private static Domain createDomain(TestNamespace ns) {
    String name = token(ns, "domain");
    return ns.trackRoot(
        Entity.DOMAIN,
        client()
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDisplayName(name)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription(DESCRIPTION)));
  }

  private static String domain(TestNamespace ns) {
    return createDomain(ns).getDisplayName();
  }

  private static String dataProduct(TestNamespace ns) {
    String name = token(ns, "product");
    client()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(name)
                .withDisplayName(name)
                .withDomains(List.of(createDomain(ns).getFullyQualifiedName()))
                .withDescription(DESCRIPTION));
    return name;
  }

  private static String tag(TestNamespace ns) {
    String classification =
        ns.trackRoot(
                Entity.CLASSIFICATION,
                client()
                    .classifications()
                    .create(
                        new CreateClassification()
                            .withName(token(ns, "classification"))
                            .withDescription(DESCRIPTION)))
            .getFullyQualifiedName();
    return client()
        .tags()
        .create(
            new CreateTag()
                .withName(token(ns, "tag"))
                .withClassification(classification)
                .withDescription(DESCRIPTION))
        .getFullyQualifiedName();
  }

  private static OpenMetadataClient client() {
    return SdkClients.adminClient();
  }
}
