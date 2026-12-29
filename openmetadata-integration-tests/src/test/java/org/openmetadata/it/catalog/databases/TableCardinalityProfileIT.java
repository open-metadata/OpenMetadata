package org.openmetadata.it.catalog.databases;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.CustomMetric;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;

@ExtendWith(TestNamespaceExtension.class)
class TableCardinalityProfileIT {
  private static final String MASKED_VALUE = "********";

  @Test
  void profileReadersNeedSampleDataPermissionToSeeCategoryValues(TestNamespace ns) {
    Table table = ShortStackFactory.table(ns);
    User user =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("no_samples"), "table", MetadataOperation.VIEW_SAMPLE_DATA, null, ns);
    OpenMetadataClient reader =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    assertProfileAccess(table, reader);
  }

  @Test
  void tablePiiMasksCategoryValuesForReadersOfMaskedSamples(TestNamespace ns) {
    Table table = ShortStackFactory.table(ns);
    User user = UserTestFactory.createUser(ns, "masked_samples");
    OpenMetadataClient reader =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    OpenMetadataClient admin = SdkClients.adminClient();
    admin
        .tables()
        .patch(
            table.getId(),
            JsonUtils.readTree(
                """
            [{"op":"add","path":"/tags","value":[{"tagFQN":"PII.Sensitive",
              "source":"Classification","labelType":"Manual","state":"Confirmed"}]}]
            """));
    admin
        .tables()
        .updateSampleData(
            table.getId(),
            new TableData().withColumns(List.of("v")).withRows(List.of(List.of("private-plan"))));

    TableData sample = reader.tables().getSampleData(table.getId()).getSampleData();
    assertThat(sample.getRows().getFirst()).containsExactly(MASKED_VALUE);
    assertProfileAccess(table, reader);
  }

  @Test
  void categoryMaskingMatchesSampleNamesIgnoringCase(TestNamespace ns) {
    Table table = ShortStackFactory.table(ns);
    User user = UserTestFactory.createUser(ns, "case_samples");
    OpenMetadataClient reader =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    OpenMetadataClient admin = SdkClients.adminClient();
    admin
        .tables()
        .patch(
            table.getId(),
            JsonUtils.readTree(
                """
                [{"op":"add","path":"/columns/-","value":{"name":"email","dataType":"STRING"}},
                 {"op":"add","path":"/columns/-","value":{"name":"Email","dataType":"STRING",
                  "tags":[{"tagFQN":"PII.Sensitive","source":"Classification",
                           "labelType":"Manual","state":"Confirmed"}]}}]
                """));
    admin
        .tables()
        .updateSampleData(
            table.getId(),
            new TableData()
                .withColumns(List.of("Email", "email"))
                .withRows(List.of(List.of("sensitive", "private-plan"))));
    long timestamp = addProfile(table, "email");

    TableData sample = reader.tables().getSampleData(table.getId()).getSampleData();
    assertThat(sample.getRows().getFirst()).containsExactly(MASKED_VALUE, MASKED_VALUE);
    String fqn = table.getFullyQualifiedName();
    String latest = "/v1/tables/" + fqn + "/tableProfile/latest";
    JsonNode email = get(reader, latest).at("/columns/2");
    assertThat(email.path("name").asText()).isEqualTo("email");
    assertRedacted(email.at("/profile/cardinalityDistribution"));
    assertVisible(get(admin, latest).at("/columns/2/profile/cardinalityDistribution"));
    assertRedacted(
        get(reader, "/v1/columns/name/" + fqn + ".email?entityType=table&fields=profile")
            .at("/profile/cardinalityDistribution"));
    String window = "?startTs=" + (timestamp - 1000) + "&endTs=" + (timestamp + 1000);
    assertRedacted(
        get(reader, "/v1/entity/profiles/table/" + fqn + window + "&profileType=COLUMN")
            .at("/data/0/profileData/cardinalityDistribution"));
  }

  @Test
  void parentOnlySearchMasksProfileWhenChildIsSensitive(TestNamespace ns) {
    Table table = ShortStackFactory.table(ns);
    User user = UserTestFactory.createUser(ns, "nested_samples");
    OpenMetadataClient reader =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    OpenMetadataClient admin = SdkClients.adminClient();
    addSensitiveContact(table, admin);
    admin
        .tables()
        .updateCustomMetric(
            table.getId(),
            new CustomMetric()
                .withName("contact_count")
                .withColumnName("contact")
                .withExpression("SELECT COUNT(contact) FROM t"));
    addProfile(table, "contact");

    TableData sample = reader.tables().getSampleData(table.getId()).getSampleData();
    assertThat(sample.getRows().getFirst()).containsExactly(MASKED_VALUE);
    String latestPath = "/v1/tables/" + table.getFullyQualifiedName() + "/tableProfile/latest";
    JsonNode latest = get(reader, latestPath).at("/columns/2");
    assertThat(latest.path("name").asText()).isEqualTo("contact [MASKED]");
    assertThat(latest.hasNonNull("profile")).isFalse();

    String searchPath =
        "/v1/tables/" + table.getId() + "/columns/search?q=contact&fields=profile,customMetrics";
    assertVisible(get(admin, searchPath).at("/data/0/profile/cardinalityDistribution"));
    JsonNode result = get(reader, searchPath).at("/data/0");
    assertThat(result.path("name")).isEqualTo(latest.path("name"));
    assertThat(result.path("children").isEmpty()).isTrue();
    assertThat(result.at("/customMetrics/0/name").asText()).isEqualTo("contact_count");
    assertThat(result.hasNonNull("profile")).isFalse();
  }

  @Test
  void maskedSampleHidesNestedSiblingCategoriesButKeepsAggregates(TestNamespace ns) {
    Table table = ShortStackFactory.table(ns);
    User user = UserTestFactory.createUser(ns, "sibling_samples");
    OpenMetadataClient reader =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
    OpenMetadataClient admin = SdkClients.adminClient();
    addSensitiveContact(table, admin);
    admin
        .tables()
        .patch(
            table.getId(),
            JsonUtils.readTree(
                """
        [{"op":"add","path":"/columns/-","value":{"name":"contact.label","dataType":"STRING"}}]
        """));
    long timestamp = addProfile(table, "contact.zip");
    String fqn = table.getFullyQualifiedName();
    String latest = "/v1/tables/" + fqn + "/tableProfile/latest";
    String distribution = "/columns/2/children/1/profile/cardinalityDistribution";
    String window = "?startTs=" + (timestamp - 1000) + "&endTs=" + (timestamp + 1000);

    assertThat(reader.tables().getSampleData(table.getId()).getSampleData().getRows().getFirst())
        .containsExactly(MASKED_VALUE);
    assertVisible(get(admin, latest).at(distribution));
    assertRedacted(get(reader, latest).at(distribution));
    assertRedacted(
        get(reader, "/v1/tables/" + fqn + ".contact.zip/columnProfile" + window)
            .at("/data/0/cardinalityDistribution"));
    assertRedacted(
        get(reader, "/v1/entity/profiles/table/" + fqn + window + "&profileType=COLUMN")
            .at("/data/0/profileData/cardinalityDistribution"));

    addProfile(table, "contact.label");
    assertVisible(get(reader, latest).at("/columns/3/profile/cardinalityDistribution"));
  }

  private static void addSensitiveContact(Table table, OpenMetadataClient admin) {
    admin
        .tables()
        .patch(
            table.getId(),
            JsonUtils.readTree(
                """
                [{"op":"add","path":"/columns/-","value":{
                  "name":"contact","dataType":"STRUCT","dataTypeDisplay":"struct<email:string,zip:string>",
                  "children":[{"name":"email","dataType":"STRING"},
                              {"name":"zip","dataType":"STRING"}]}}]
                """));
    // Adding a parent only persists its own tags, so tag the child once it exists.
    admin
        .tables()
        .patch(
            table.getId(),
            JsonUtils.readTree(
                """
                [{"op":"add","path":"/columns/2/children/0/tags/-","value":{
                  "tagFQN":"PII.Sensitive","source":"Classification",
                  "labelType":"Manual","state":"Confirmed"}}]
                """));
    admin
        .tables()
        .updateSampleData(
            table.getId(),
            new TableData()
                .withColumns(List.of("contact"))
                .withRows(List.of(List.of("private-plan"))));
  }

  private static long addProfile(Table table, String columnName) {
    long timestamp = System.currentTimeMillis();
    OpenMetadataClient admin = SdkClients.adminClient();
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/tables/" + table.getId() + "/tableProfile",
            new CreateTableProfile()
                .withTableProfile(new TableProfile().withTimestamp(timestamp).withRowCount(10.0))
                .withColumnProfile(
                    List.of(
                        new ColumnProfile()
                            .withName(columnName)
                            .withTimestamp(timestamp)
                            .withDistinctCount(2.0)
                            .withCardinalityDistribution(
                                new CardinalityDistribution()
                                    .withCategories(List.of("private-plan", "private-status"))
                                    .withCounts(List.of(8, 2))
                                    .withPercentages(List.of(80.0, 20.0))))),
            Table.class);

    return timestamp;
  }

  private static void assertProfileAccess(Table table, OpenMetadataClient reader) {
    long timestamp = addProfile(table, "v");
    String fqn = table.getFullyQualifiedName();
    String latestPath = "/v1/tables/" + fqn + "/tableProfile/latest";
    String window = "?startTs=" + (timestamp - 1000) + "&endTs=" + (timestamp + 1000);

    assertRedacted(get(reader, latestPath).at("/columns/1/profile/cardinalityDistribution"));
    assertRedacted(
        get(reader, "/v1/tables/" + fqn + ".v/columnProfile" + window)
            .at("/data/0/cardinalityDistribution"));
    assertRedacted(
        get(reader, "/v1/columns/name/" + fqn + ".v?entityType=table&fields=profile")
            .at("/profile/cardinalityDistribution"));
    assertRedacted(
        get(reader, "/v1/tables/" + table.getId() + "/columns?fields=profile")
            .at("/data/1/profile/cardinalityDistribution"));
    assertRedacted(
        get(reader, "/v1/tables/" + table.getId() + "/columns/search?q=v&fields=profile")
            .at("/data/0/profile/cardinalityDistribution"));
    assertRedacted(
        get(reader, "/v1/entity/profiles/table/" + fqn + window + "&profileType=COLUMN")
            .at("/data/0/profileData/cardinalityDistribution"));
    JsonNode allProfiles =
        get(reader, "/v1/entity/profiles/table" + window + "&profileType=COLUMN").path("data");
    JsonNode storedProfile =
        StreamSupport.stream(allProfiles.spliterator(), false)
            .filter(
                profile ->
                    table.getId().toString().equals(profile.at("/entityReference/id").asText()))
            .findFirst()
            .orElseThrow();
    assertRedacted(storedProfile.at("/profileData/cardinalityDistribution"));
    JsonNode context = get(reader, "/v1/tables/" + table.getId() + "/context?format=json");
    assertRedacted(context.at("/observability/columnProfiles/0/cardinalityDistribution"));
    assertThat(context.toString()).doesNotContain("private-plan", "private-status");

    OpenMetadataClient admin = SdkClients.adminClient();
    assertVisible(get(admin, latestPath).at("/columns/1/profile/cardinalityDistribution"));
    assertVisible(
        get(admin, "/v1/entity/profiles/table/" + fqn + window + "&profileType=COLUMN")
            .at("/data/0/profileData/cardinalityDistribution"));
  }

  private static void assertVisible(JsonNode distribution) {
    assertThat(distribution.path("categories"))
        .isEqualTo(JsonUtils.readTree("[\"private-plan\",\"private-status\"]"));
  }

  private static void assertRedacted(JsonNode distribution) {
    assertThat(distribution.path("counts")).isEqualTo(JsonUtils.readTree("[8,2]"));
    assertThat(distribution.path("percentages")).isEqualTo(JsonUtils.readTree("[80.0,20.0]"));
    assertThat(distribution.path("categories").isEmpty()).isTrue();
  }

  private static JsonNode get(OpenMetadataClient client, String path) {
    return JsonUtils.readTree(
        client.getHttpClient().executeForString(HttpMethod.GET, path, null, null));
  }
}
