package org.openmetadata.it.catalog.databases;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;

@ExtendWith(TestNamespaceExtension.class)
class TableCardinalityProfileIT {

  @Test
  void profileReadersNeedSampleDataPermissionToSeeCategoryValues(TestNamespace ns) {
    Table table = ShortStackFactory.table(ns);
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
                            .withName("v")
                            .withTimestamp(timestamp)
                            .withDistinctCount(2.0)
                            .withCardinalityDistribution(
                                new CardinalityDistribution()
                                    .withCategories(List.of("private-plan", "private-status"))
                                    .withCounts(List.of(8, 2))
                                    .withPercentages(List.of(80.0, 20.0))))),
            Table.class);

    User user =
        DenyPolicyPrincipals.userDeniedWhen(
            ns.shortPrefix("no_samples"), "table", MetadataOperation.VIEW_SAMPLE_DATA, null, ns);
    OpenMetadataClient reader =
        SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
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
    assertThat(get(reader, "/v1/tables/" + table.getId() + "/context?format=json").toString())
        .doesNotContain("private-plan", "private-status");

    JsonNode authorizedDistribution =
        get(admin, latestPath).at("/columns/1/profile/cardinalityDistribution");
    assertThat(authorizedDistribution.path("categories"))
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
