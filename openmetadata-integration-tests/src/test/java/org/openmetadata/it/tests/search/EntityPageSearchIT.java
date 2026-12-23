package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.ALL_INDEX;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.DATA_ASSET_INDEX;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.DELETED;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.awaitExactIds;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.certificationOp;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.classification;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.client;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.createGlossaryTerm;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.createOwner;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.hits;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.idsQuery;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.label;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.must;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.patched;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.pinned;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.query;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.search;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.tagsOp;
import static org.openmetadata.it.tests.search.SearchAssetFixtures.term;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * The search half of the header edits in playwright/e2e/Pages/Entity.spec.ts, for each of the
 * sixteen asset types it runs on: what a tier, tag, glossary term or certification set on an
 * asset's page does to the Explore quick filter for it, and what a follow does to the home page's
 * followed-assets search. Each filter has the shape the UI sends and is pinned to the test's own
 * asset. The pages' own behaviour is in the entity-matrix browser tests.
 */
@Tag(TestLane.SEARCH_CLUSTER)
@ExtendWith(TestNamespaceExtension.class)
class EntityPageSearchIT {

  private static final String TIER_FIELD = "tier.tagFQN";
  private static final String TAGS_FIELD = "tags.tagFQN";
  private static final String CERTIFICATION_FIELD = "certification.tagLabel.tagFQN";
  private static final String FOLLOWERS_FIELD = "followers";
  private static final String TIER1 = "Tier.Tier1";
  private static final String TIER5 = "Tier.Tier5";
  private static final String PERSONAL = "PersonalData.Personal";
  private static final String SENSITIVE = "PII.Sensitive";
  private static final String GOLD = "Certification.Gold";
  private static final String SILVER = "Certification.Silver";

  /**
   * Add, replace and remove, as the page does each: after every write the asset is found by the
   * filter for each value it now holds, and no longer by the one it held before.
   */
  @ParameterizedTest
  @EnumSource(
      value = ExploreAsset.class,
      names = {
        "API_ENDPOINT", "TABLE", "STORED_PROCEDURE", "DASHBOARD", "PIPELINE", "TOPIC", "ML_MODEL",
        "CONTAINER", "SEARCH_INDEX", "DASHBOARD_DATA_MODEL", "METRIC", "CHART", "DIRECTORY", "FILE",
        "SPREADSHEET", "WORKSHEET"
      })
  void tierTagGlossaryTermAndCertificationEditsMoveTheAssetBetweenQuickFilters(
      ExploreAsset asset, TestNamespace ns) {
    EntityInterface<?> entity = asset.create(ns);
    String id = entity.getId().toString();
    String firstTerm = createGlossaryTerm(ns).getFullyQualifiedName();
    String secondTerm = createGlossaryTerm(ns).getFullyQualifiedName();
    Map<String, String> first =
        Map.of(TIER_FIELD, TIER1, TAGS_FIELD, PERSONAL, CERTIFICATION_FIELD, GOLD);
    Map<String, String> second =
        Map.of(TIER_FIELD, TIER5, TAGS_FIELD, SENSITIVE, CERTIFICATION_FIELD, SILVER);

    patched(
        asset.collection,
        entity,
        tagsOp(classification(TIER1), classification(PERSONAL), glossary(firstTerm)),
        certificationOp(GOLD));
    first.forEach((field, value) -> awaitFound(asset, field, value, id, true));
    awaitFound(asset, TAGS_FIELD, firstTerm, id, true);

    patched(
        asset.collection,
        entity,
        tagsOp(classification(TIER5), classification(SENSITIVE), glossary(secondTerm)),
        certificationOp(SILVER));
    second.forEach((field, value) -> awaitFound(asset, field, value, id, true));
    awaitFound(asset, TAGS_FIELD, secondTerm, id, true);
    first.forEach((field, value) -> awaitFound(asset, field, value, id, false));
    awaitFound(asset, TAGS_FIELD, firstTerm, id, false);

    patched(asset.collection, entity, tagsOp(), Map.of("op", "remove", "path", "/certification"));
    second.forEach((field, value) -> awaitFound(asset, field, value, id, false));
    awaitFound(asset, TAGS_FIELD, secondTerm, id, false);
  }

  /**
   * A follow puts the asset in its follower's followed-assets search, and a repeated follow leaves
   * the follower in its search document once; an un-follow takes it out.
   */
  @ParameterizedTest
  @EnumSource(
      value = ExploreAsset.class,
      names = {
        "API_ENDPOINT", "TABLE", "STORED_PROCEDURE", "DASHBOARD", "PIPELINE", "TOPIC", "ML_MODEL",
        "CONTAINER", "SEARCH_INDEX", "DASHBOARD_DATA_MODEL", "METRIC", "CHART", "DIRECTORY", "FILE",
        "SPREADSHEET", "WORKSHEET"
      })
  void followedAssetIsInItsFollowersSearchUntilUnfollowed(ExploreAsset asset, TestNamespace ns) {
    EntityInterface<?> entity = asset.create(ns);
    String id = entity.getId().toString();
    UUID follower = createOwner(ns).getId();
    String followers = "/v1/" + asset.collection + "/" + id + "/followers";
    Map<String, Object> followed =
        pinned(must(List.of(term(FOLLOWERS_FIELD, follower.toString()))), List.of(id));

    client().getHttpClient().execute(HttpMethod.PUT, followers, follower, ChangeEvent.class);
    awaitExactIds(asset + " followed", followed, List.of(id));

    client().getHttpClient().execute(HttpMethod.PUT, followers, follower, ChangeEvent.class);
    assertThat(followersOf(id))
        .as(asset + " followers after a repeated follow")
        .containsExactly(follower.toString());

    client()
        .getHttpClient()
        .execute(HttpMethod.DELETE, followers + "/" + follower, null, ChangeEvent.class);
    awaitExactIds(asset + " un-followed", followed, List.of());
  }

  /**
   * A follow puts the service in the search the profile Following tab runs, over every index; an
   * un-follow takes it out.
   */
  @ParameterizedTest
  @EnumSource(FollowedService.class)
  void followedServiceIsInItsFollowersSearchUntilUnfollowed(
      FollowedService service, TestNamespace ns) {
    String id = service.create(ns).getId().toString();
    UUID follower = createOwner(ns).getId();
    String followers = "/v1/services/" + service.collection + "/" + id + "/followers";
    Map<String, Object> followed =
        pinned(must(List.of(term(FOLLOWERS_FIELD, follower.toString()))), List.of(id));

    client().getHttpClient().execute(HttpMethod.PUT, followers, follower, ChangeEvent.class);
    awaitExactIds(ALL_INDEX, service + " followed", followed, List.of(id));

    client()
        .getHttpClient()
        .execute(HttpMethod.DELETE, followers + "/" + follower, null, ChangeEvent.class);
    awaitExactIds(ALL_INDEX, service + " un-followed", followed, List.of());
  }

  private static List<String> followersOf(String id) {
    List<String> followers = new ArrayList<>();
    hits(search(
            DATA_ASSET_INDEX,
            "",
            JsonUtils.pojoToJson(query(idsQuery(List.of(id)))),
            Map.of(DELETED, "false")))
        .forEach(
            hit ->
                hit.path("_source").path(FOLLOWERS_FIELD).forEach(f -> followers.add(f.asText())));
    return followers;
  }

  private static TagLabel glossary(String termFqn) {
    return label(termFqn, TagSource.GLOSSARY);
  }

  /** The quick filter Explore sends for {@code value} keeps the asset, or drops it. */
  private static void awaitFound(
      ExploreAsset asset, String field, String value, String id, boolean found) {
    awaitExactIds(
        asset + " " + field + "=" + value + (found ? " found" : " not found"),
        pinned(must(List.of(term(field, value.toLowerCase(Locale.ROOT)))), List.of(id)),
        found ? List.of(id) : List.of());
  }
}
