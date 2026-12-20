package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.BulkCreateConflictPolicy;
import org.openmetadata.schema.type.BulkCreateItemResult.Reason;
import org.openmetadata.schema.type.BulkCreateResult;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.GlossaryTerms;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Glossary term ITs: Creating terms in a batch with createMany, reading them by ids, and the
 * permissions both apply.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermBatchIT extends GlossaryTermITSupport {
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createMany_skipsExistingAndRepeatedNames(boolean softDeleted, TestNamespace ns) {
    final Glossary glossary =
        GlossaryTestFactory.createWithName(ns, "bulk_existing_" + softDeleted);
    final CreateGlossaryTerm existingRequest =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Existing description");
    final GlossaryTerm existing = createEntity(existingRequest);
    if (softDeleted) {
      deleteEntity(existing.getId().toString());
    }
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First occurrence");
    final CreateGlossaryTerm repeated =
        new CreateGlossaryTerm()
            .withName(fresh.getName())
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Must not replace the first occurrence");
    existingRequest.setDescription("Must not overwrite the existing term");

    final List<GlossaryTerm> created = createManyTerms(List.of(fresh, existingRequest, repeated));

    assertEquals(List.of(fresh.getName()), created.stream().map(GlossaryTerm::getName).toList());
    assertEquals(
        fresh.getDescription(), getEntity(created.getFirst().getId().toString()).getDescription());
    final GlossaryTerm stored =
        SdkClients.adminClient().glossaryTerms().get(existing.getId().toString(), "", "all");
    assertEquals(existing.getDescription(), stored.getDescription());
    assertEquals(softDeleted, stored.getDeleted());
    assertTrue(createManyTerms(List.of(existingRequest)).isEmpty());
  }

  @Test
  void createMany_sameNameInDifferentGlossariesCreatesBoth(TestNamespace ns) {
    final Glossary first = GlossaryTestFactory.createWithName(ns, "first");
    final Glossary second = GlossaryTestFactory.createWithName(ns, "second");
    final List<GlossaryTerm> created =
        createManyTerms(
            List.of(
                new CreateGlossaryTerm()
                    .withName("shared")
                    .withGlossary(first.getFullyQualifiedName())
                    .withDescription("First"),
                new CreateGlossaryTerm()
                    .withName("shared")
                    .withGlossary(second.getFullyQualifiedName())
                    .withDescription("Second")));

    assertEquals(2, created.size());
    assertNotEquals(
        created.getFirst().getFullyQualifiedName(), created.getLast().getFullyQualifiedName());
  }

  @Test
  void createMany_sameNameUnderDifferentParentReportsValidationFailure(TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createWithName(ns, "different_parent");
    final CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName("parent")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent term");
    final GlossaryTerm parent = createEntity(parentRequest);
    final CreateGlossaryTerm existingRequest =
        new CreateGlossaryTerm()
            .withName("shared")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Existing root term");
    createEntity(existingRequest);
    existingRequest.setParent(parent.getFullyQualifiedName());
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Fresh term");

    final BulkCreateResult result =
        SdkClients.adminClient()
            .glossaryTerms()
            .createMany(List.of(fresh, existingRequest), BulkCreateConflictPolicy.SKIP);
    assertEquals(1, result.getCreatedCount());
    assertEquals(1, result.getFailedCount());
    assertEquals(Reason.VALIDATION_ERROR, result.getResults().getLast().getReason());
    assertFalse(result.getResults().getLast().getMessage().isBlank());
    assertNull(result.getResults().getLast().getId());
    assertEquals(
        fresh.getName(), getEntity(result.getResults().getFirst().getId().toString()).getName());
  }

  private List<GlossaryTerm> createManyTerms(List<CreateGlossaryTerm> requests) {
    final String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.POST, "/v1/glossaryTerms/createMany", requests);
    return JsonUtils.readObjects(response, GlossaryTerm.class);
  }

  @Test
  void createMany_firstValidOccurrenceWinsAfterMappingFailure(TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Valid");
    final CreateGlossaryTerm invalid =
        new CreateGlossaryTerm()
            .withName(fresh.getName())
            .withGlossary(glossary.getFullyQualifiedName())
            .withRelatedTerms(List.of(ns.prefix("missing_term")))
            .withDescription("Invalid reference");

    final BulkCreateResult result = GlossaryTerms.createMany(List.of(invalid, fresh)).execute();
    assertEquals(1, result.getCreatedCount());
    assertEquals(1, result.getFailedCount());
    assertEquals(0, result.getResults().getFirst().getIndex());
    assertEquals(Reason.VALIDATION_ERROR, result.getResults().getFirst().getReason());
    assertTrue(result.getResults().getFirst().getMessage().contains("not found"));
    assertNull(result.getResults().getFirst().getId());
    assertEquals(
        fresh.getName(), getEntity(result.getResults().getLast().getId().toString()).getName());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createMany_failPolicyPreservesExistingTerms(boolean softDeleted, TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createWithName(ns, "fail_policy_" + softDeleted);
    final CreateGlossaryTerm existingRequest =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Original");
    final GlossaryTerm existing = createEntity(existingRequest);
    if (softDeleted) {
      deleteEntity(existing.getId().toString());
    }
    existingRequest.setDescription("Must not overwrite");
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("New");
    final BulkCreateResult result =
        GlossaryTerms.createMany(List.of(existingRequest, fresh, fresh))
            .onConflict(BulkCreateConflictPolicy.FAIL)
            .execute();

    assertEquals(1, result.getCreatedCount());
    assertEquals(0, result.getSkippedCount());
    assertEquals(2, result.getFailedCount());
    assertNull(result.getResults().getFirst().getId());
    assertEquals(Reason.ALREADY_EXISTS, result.getResults().getFirst().getReason());
    assertEquals(Reason.DUPLICATE_IN_REQUEST, result.getResults().getLast().getReason());
    final GlossaryTerm stored =
        SdkClients.adminClient().glossaryTerms().get(existing.getId().toString(), "", "all");
    assertEquals(softDeleted, stored.getDeleted());
    assertEquals(existing.getDescription(), stored.getDescription());
  }

  @Test
  void createMany_withoutPolicyRejectsInvalidTermsBeforeWriting(TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Valid");
    final CreateGlossaryTerm invalid =
        new CreateGlossaryTerm()
            .withName("invalid")
            .withGlossary(ns.prefix("missing_glossary"))
            .withDescription("Invalid");
    final OpenMetadataException error =
        assertThrows(OpenMetadataException.class, () -> createManyTerms(List.of(fresh, invalid)));
    assertEquals(404, error.getStatusCode());
    assertEquals(
        List.of(fresh.getName()),
        createManyTerms(List.of(fresh)).stream().map(GlossaryTerm::getName).toList());
  }

  @ParameterizedTest
  @ValueSource(strings = {"skip", "fail"})
  void createMany_conflictsDoNotExposeUnreadableEntityIds(String policy, TestNamespace ns)
      throws Exception {
    final Glossary glossary = GlossaryTestFactory.createWithName(ns, "no_read_" + policy);
    final CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Original");
    final GlossaryTerm existing = createEntity(request);
    final String token =
        deniedGlossaryOperationToken(ns, "noRead_" + policy, MetadataOperation.VIEW_BASIC);
    final HttpClient client = HttpClient.newHttpClient();
    final String path = SdkClients.getServerUrl() + "/v1/glossaryTerms";
    final HttpResponse<String> read =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(path + "/" + existing.getId()))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(403, read.statusCode(), read.body());
    final HttpResponse<String> response =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(path + "/createMany?onConflict=" + policy))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(List.of(request))))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
    final BulkCreateResult result = JsonUtils.readValue(response.body(), BulkCreateResult.class);
    assertEquals(Reason.ALREADY_EXISTS, result.getResults().getFirst().getReason());
    assertNull(result.getResults().getFirst().getId());
    assertFalse(response.body().contains(existing.getId().toString()));
  }

  /**
   * ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read: a term a deny rule refuses is
   * left out of its glossary's listing, and reading it by name is refused, which is what sends the
   * UI to its permission page.
   */
  @Test
  void listing_leavesOutATermADenyRuleRefuses(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String prefix = ns.shortPrefix("gtDenyList");
    Classification classification =
        admin
            .classifications()
            .create(
                new CreateClassification()
                    .withName(prefix + "_cls")
                    .withDescription("Classification a deny rule matches"));
    String secret =
        admin
            .tags()
            .create(
                new CreateTag()
                    .withName("secret")
                    .withDescription("Tag a deny rule hides")
                    .withClassification(classification.getFullyQualifiedName()))
            .getFullyQualifiedName();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm hidden =
        createEntity(
            new CreateGlossaryTerm()
                .withName("hidden")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Carries the secret tag")
                .withTags(
                    List.of(
                        new TagLabel()
                            .withTagFQN(secret)
                            .withSource(TagLabel.TagSource.CLASSIFICATION)
                            .withLabelType(TagLabel.LabelType.MANUAL)
                            .withState(TagLabel.State.CONFIRMED))));
    GlossaryTerm visible =
        createEntity(
            new CreateGlossaryTerm()
                .withName("visible")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Carries no tag"));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(prefix + "_pol")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("denySecret")
                                .withResources(List.of("All"))
                                .withOperations(List.of(MetadataOperation.ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("matchAllTags('" + secret + "')"))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String email = prefix + "@test.openmetadata.org";
    admin
        .users()
        .create(
            new CreateUser().withName(prefix).withEmail(email).withRoles(List.of(role.getId())));
    String token = JwtAuthProvider.tokenFor(email, email, new String[] {}, 3600);
    HttpClient client = HttpClient.newHttpClient();
    String base = SdkClients.getServerUrl() + "/v1/glossaryTerms";

    HttpResponse<String> listing =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(base + "?limit=50&glossary=" + glossary.getId()))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, listing.statusCode(), listing.body());
    List<String> ids = new ArrayList<>();
    JsonUtils.readTree(listing.body()).path("data").forEach(t -> ids.add(t.path("id").asText()));
    assertEquals(List.of(visible.getId().toString()), ids, listing.body());

    HttpResponse<String> byName =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(base + "/name/" + hidden.getFullyQualifiedName()))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(403, byName.statusCode(), byName.body());
  }

  @Test
  void createMany_deniedCallerCannotCreateOrReadConflictIds(TestNamespace ns) throws Exception {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Original");
    final GlossaryTerm existing = createEntity(request);
    final String token = deniedGlossaryOperationToken(ns, "bulkCreate", MetadataOperation.CREATE);
    final HttpRequest httpRequest =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + "/v1/glossaryTerms/createMany"))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(List.of(request))))
            .build();
    final HttpResponse<String> response =
        HttpClient.newHttpClient().send(httpRequest, HttpResponse.BodyHandlers.ofString());
    assertEquals(403, response.statusCode(), response.body());
    assertFalse(response.body().contains(existing.getId().toString()));
  }

  // -------------------------------------------------------------------------
  // GET /glossaryTerms/byIds: batch fetch tests
  //
  // Regression coverage for the Sentry-reported N+1 on the Relations Graph
  // tab: the UI used to fan out N parallel `GET /glossaryTerms/{id}` calls
  // (~180ms each) to hydrate related-term graphs. The byIds endpoint replaces
  // that with a single batched call.
  // -------------------------------------------------------------------------

  @Test
  void getGlossaryTermsByIds_returnsAllRequestedTerms_inOneCall(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    GlossaryTerm term1 =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_term1"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("byIds test term 1"));
    GlossaryTerm term2 =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_term2"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("byIds test term 2"));
    GlossaryTerm term3 =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_term3"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("byIds test term 3"));

    String idsParam = term1.getId() + "," + term2.getId() + "," + term3.getId();
    String response = byIds(client, idsParam, null);

    JsonNode arr = new ObjectMapper().readTree(response);
    assertTrue(arr.isArray(), "Response must be a JSON array");
    assertEquals(3, arr.size(), "All 3 requested terms should be returned");
  }

  @Test
  void getGlossaryTermsByIds_honorsFieldsParam_hydratesRelatedTerms(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    GlossaryTerm related =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_related"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Related term"));
    GlossaryTerm focused =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_focused"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Focused term")
                .withRelatedTerms(List.of(related.getFullyQualifiedName())));

    String response =
        byIds(client, focused.getId().toString(), "relatedTerms,children,parent,owners");

    JsonNode arr = new ObjectMapper().readTree(response);
    assertEquals(1, arr.size());
    JsonNode node = arr.get(0);
    JsonNode relatedTerms = node.path("relatedTerms");
    assertTrue(
        relatedTerms.isArray() && relatedTerms.size() == 1,
        "relatedTerms should be hydrated when requested via fields=relatedTerms");
    // TermRelation shape is {relationType, term: {id, ...}}; the id lives
    // nested under `term`, not at the top of the array element.
    assertEquals(related.getId().toString(), relatedTerms.get(0).path("term").path("id").asText());
  }

  @Test
  void getGlossaryTermsByIds_silentlyOmitsMissingIds(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    GlossaryTerm real =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_real"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Real term"));
    UUID fake = UUID.randomUUID();

    String response = byIds(client, real.getId() + "," + fake, null);

    JsonNode arr = new ObjectMapper().readTree(response);
    assertEquals(
        1, arr.size(), "Missing Ids must be silently dropped, not raise a 404 for the batch");
    assertEquals(real.getId().toString(), arr.get(0).path("id").asText());
  }

  @Test
  void getGlossaryTermsByIds_emptyIdsParam_returnsEmptyArray(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String response = byIds(client, "", null);

    JsonNode arr = new ObjectMapper().readTree(response);
    assertTrue(arr.isArray());
    assertEquals(0, arr.size());
  }

  @Test
  void getGlossaryTermsByIds_malformedUuid_returns400(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // The SDK throws InvalidRequestException ONLY for HTTP 400; any
    // other status surfaces as ApiException or a status-specific
    // subclass, so the type assertion locks the status code while the
    // message substring locks the error body.
    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class, () -> byIds(client, "not-a-uuid,also-not-a-uuid", null));
    assertTrue(
        ex.getMessage().toLowerCase().contains("invalid"),
        "Expected 'invalid' in the error body, got: " + ex.getMessage());
  }

  @Test
  void getGlossaryTermsByIds_tooManyIds_returns400(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // 101 > MAX_BATCH_BY_IDS (100): small enough that the URL stays well
    // under Jetty's 8 KB request-header limit so the request reaches the
    // resource's server-side cap and gets a real 400 (instead of being
    // rejected upstream with 431 Request Header Fields Too Large).
    StringBuilder ids = new StringBuilder();
    for (int i = 0; i < 101; i++) {
      if (i > 0) {
        ids.append(',');
      }
      ids.append(UUID.randomUUID());
    }

    InvalidRequestException ex =
        assertThrows(InvalidRequestException.class, () -> byIds(client, ids.toString(), null));
    assertTrue(
        ex.getMessage().toLowerCase().contains("too many"),
        "Expected 'too many' in the error body, got: " + ex.getMessage());
  }

  private String byIds(OpenMetadataClient client, String idsParam, String fieldsParam) {
    RequestOptions.Builder opts = RequestOptions.builder().queryParam("ids", idsParam);
    if (fieldsParam != null) {
      opts.queryParam("fields", fieldsParam);
    }
    return client
        .getHttpClient()
        .executeForString(HttpMethod.GET, "/v1/glossaryTerms/byIds", null, opts.build());
  }
}
