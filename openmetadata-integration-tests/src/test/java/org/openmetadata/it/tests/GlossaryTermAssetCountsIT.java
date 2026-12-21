package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Glossary term ITs: The assets a term is applied to: asset counts per term and the term assets
 * endpoints.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermAssetCountsIT extends GlossaryTermITSupport {
  // ===================================================================
  // ASSET ENDPOINT TESTS WITH PARENT FILTER
  // ===================================================================

  @Test
  void get_assetsCountsWithParentFilter(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create two glossaries with terms
    CreateGlossary createGlossary1 =
        new CreateGlossary()
            .withName(ns.prefix("asset_count_glossary1"))
            .withDescription("Glossary 1 for asset count test");
    Glossary glossary1 = client.glossaries().create(createGlossary1);

    CreateGlossary createGlossary2 =
        new CreateGlossary()
            .withName(ns.prefix("asset_count_glossary2"))
            .withDescription("Glossary 2 for asset count test");
    Glossary glossary2 = client.glossaries().create(createGlossary2);

    // Create terms in glossary1
    CreateGlossaryTerm termReq1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("count_term1"))
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Term 1 in glossary 1");
    GlossaryTerm term1 = createEntity(termReq1);

    CreateGlossaryTerm termReq2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("count_term2"))
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Term 2 in glossary 1");
    GlossaryTerm term2 = createEntity(termReq2);

    // Create term in glossary2
    CreateGlossaryTerm termReq3 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("count_term3"))
            .withGlossary(glossary2.getFullyQualifiedName())
            .withDescription("Term in glossary 2");
    GlossaryTerm term3 = createEntity(termReq3);

    // Get counts with parent=glossary1: should only include glossary1's terms
    String countsWithParent = getAssetCounts(client, glossary1.getFullyQualifiedName());
    assertNotNull(countsWithParent);
    ObjectMapper mapper = new ObjectMapper();
    JsonNode filteredCounts = mapper.readTree(countsWithParent);
    assertTrue(
        filteredCounts.has(term1.getFullyQualifiedName()), "Should contain term1 from glossary1");
    assertTrue(
        filteredCounts.has(term2.getFullyQualifiedName()), "Should contain term2 from glossary1");
    assertFalse(
        filteredCounts.has(term3.getFullyQualifiedName()),
        "Should not contain terms from glossary2 when filtering by glossary1");

    // The unfiltered count spans every term on the shared server
    // (get_assetsCountsWithNoParent_coversTermsOfEveryGlossary);
    // the other parent shows the filter keeps each glossary's terms apart.
    JsonNode glossary2Counts =
        mapper.readTree(getAssetCounts(client, glossary2.getFullyQualifiedName()));
    assertTrue(
        glossary2Counts.has(term3.getFullyQualifiedName()), "Should contain term3 from glossary2");
    assertFalse(
        glossary2Counts.has(term1.getFullyQualifiedName()),
        "Should not contain terms from glossary1 when filtering by glossary2");
  }

  /** Without a parent the counts cover the terms of every glossary, not of one. */
  @Test
  void get_assetsCountsWithNoParent_coversTermsOfEveryGlossary(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm first =
        createEntity(termIn("noparent_count", GlossaryTestFactory.createWithName(ns, "first")));
    GlossaryTerm second =
        createEntity(termIn("noparent_count", GlossaryTestFactory.createWithName(ns, "second")));

    JsonNode counts = new ObjectMapper().readTree(getAssetCounts(client, null));

    // -1 when the term is missing from the counts; neither term is applied to an asset
    assertEquals(0, counts.path(first.getFullyQualifiedName()).asInt(-1), "count of the first");
    assertEquals(0, counts.path(second.getFullyQualifiedName()).asInt(-1), "count of the second");
  }

  /** Each term's count equals the search engine's own count of it, with and without a parent. */
  @Test
  void get_assetsCounts_matchTheSearchCountOfEachTermWithAndWithoutParent(TestNamespace ns) {
    Glossary glossary = GlossaryTestFactory.createWithName(ns, "counted");
    // Upper case and an accent: the search field folds both, so this checks counts still match
    GlossaryTerm applied = createEntity(termIn(ns.prefix("Applied_Café"), glossary));
    GlossaryTerm unused = createEntity(termIn(ns.prefix("Unused_Term"), glossary));
    createTableTaggedWithTerm(ns, applied, "counted");

    awaitCountsMatchTheSearchCount(glossary, applied.getFullyQualifiedName());

    assertCountWithAndWithoutParent(glossary, unused.getFullyQualifiedName(), 0);
  }

  // The table and its column entry are indexed separately, so both counts are read together
  private void awaitCountsMatchTheSearchCount(Glossary glossary, String termFqn) {
    Awaitility.await("the term's count matches the search count of its assets")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              int searched = SearchDocs.countCarrying(termFqn);
              assertTrue(searched > 0, "the tagged table is searchable by its term");
              assertCountWithAndWithoutParent(glossary, termFqn, searched);
            });
  }

  private void assertCountWithAndWithoutParent(Glossary glossary, String termFqn, int expected) {
    OpenMetadataClient client = SdkClients.adminClient();
    String withParent = getAssetCounts(client, glossary.getFullyQualifiedName());
    String withoutParent = getAssetCounts(client, null);
    // -1 when the term is missing from the counts
    assertEquals(expected, JsonUtils.readTree(withParent).path(termFqn).asInt(-1), "with parent");
    assertEquals(expected, JsonUtils.readTree(withoutParent).path(termFqn).asInt(-1), "no parent");
  }

  @Test
  void get_termAssetsById(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("noparent_assets_glossary"))
            .withDescription("Glossary for assets without parent test");
    Glossary glossary = client.glossaries().create(createGlossary);

    CreateGlossaryTerm termReq =
        new CreateGlossaryTerm()
            .withName(ns.prefix("noparent_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for no-parent test");
    GlossaryTerm term = createEntity(termReq);

    String result = getTermAssetsById(client, term.getId().toString());
    assertNotNull(result);
  }

  @Test
  void get_termAssetsByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("noparent_name_glossary"))
            .withDescription("Glossary for name assets without parent test");
    Glossary glossary = client.glossaries().create(createGlossary);

    CreateGlossaryTerm termReq =
        new CreateGlossaryTerm()
            .withName(ns.prefix("noparent_name_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for no-parent name test");
    GlossaryTerm term = createEntity(termReq);

    String result = getTermAssetsByName(client, term.getFullyQualifiedName());
    assertNotNull(result);
  }

  private String getAssetCounts(OpenMetadataClient client, String parent) {
    RequestOptions.Builder optionsBuilder = RequestOptions.builder();
    if (parent != null) {
      optionsBuilder.queryParam("parent", parent);
    }
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, "/v1/glossaryTerms/assets/counts", null, optionsBuilder.build());
  }

  private String getTermAssetsById(OpenMetadataClient client, String id) {
    RequestOptions.Builder optionsBuilder = RequestOptions.builder();
    optionsBuilder.queryParam("limit", "10");
    optionsBuilder.queryParam("offset", "0");
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, "/v1/glossaryTerms/" + id + "/assets", null, optionsBuilder.build());
  }

  private String getTermAssetsByName(OpenMetadataClient client, String fqn) {
    RequestOptions.Builder optionsBuilder = RequestOptions.builder();
    optionsBuilder.queryParam("limit", "10");
    optionsBuilder.queryParam("offset", "0");
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/glossaryTerms/name/" + fqn + "/assets",
            null,
            optionsBuilder.build());
  }
}
