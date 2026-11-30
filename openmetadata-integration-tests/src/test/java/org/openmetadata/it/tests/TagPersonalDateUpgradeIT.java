package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TagRepository;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.RequestEntityCache;

/** Uses owned synthetic rows; neither the global tag registry nor the shipped PII tag is replaced. */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class TagPersonalDateUpgradeIT {
  @Test
  void persistedHistoricalPairsConvergeAcrossConcurrentStartupsApiCacheAndSearch(TestNamespace ns) {
    for (String variant : List.of("B", "C")) {
      Fixture fixture = fixture(ns, variant);
      ObjectNode before = raw(fixture.tag());
      Tag cachedBefore = api(fixture.tag());
      assertEquals("DateRecognizer", cachedBefore.getRecognizers().getFirst().getName());
      Entity.getSearchRepository().updateEntity(reference(fixture.tag()));
      awaitSearch(fixture.tag(), cachedBefore);
      assertCachedReads(fixture.tag(), before);

      Adapter first = new Adapter();
      Adapter second = new Adapter();
      CompletableFuture.allOf(
              CompletableFuture.runAsync(
                  () -> first.reconcile(fixture.seed(), fixture.tag().getId())),
              CompletableFuture.runAsync(
                  () -> second.reconcile(fixture.seed(), fixture.tag().getId())))
          .join();
      ObjectNode after = raw(fixture.tag());
      ObjectNode expected = before.deepCopy();
      ObjectNode expectedDate = (ObjectNode) expected.path("recognizers").get(0);
      expectedDate.put("name", "PersonalDateRecognizer");
      expectedDate.put("displayName", "Personal Date Recognizer");
      expectedDate.put("description", "Recognize actual dates with personal-date context.");
      ((ObjectNode) expectedDate.path("recognizerConfig")).put("name", "PersonalDateRecognizer");
      ((ArrayNode)
              expected
                  .path("recognizers")
                  .get(1)
                  .path("recognizerConfig")
                  .path("supportedEntities"))
          .remove(0);
      assertEquals(expected, after, "Only the approved pair delta may be persisted");
      assertEquals(before.path("version"), after.path("version"));
      assertEquals(before.path("updatedAt"), after.path("updatedAt"));
      assertEquals(
          before.path("autoClassificationEnabled"), after.path("autoClassificationEnabled"));
      assertEquals(
          before.path("recognizers").get(0).path("id"),
          after.path("recognizers").get(0).path("id"));
      assertEquals(
          before.path("recognizers").get(0).path("exceptionList"),
          after.path("recognizers").get(0).path("exceptionList"));
      assertEquals(
          "PersonalDateRecognizer", after.path("recognizers").get(0).path("name").asText());
      assertEquals(
          JsonUtils.readTree("[\"NRP\",\"LOCATION\"]"),
          after.path("recognizers").get(1).path("recognizerConfig").path("supportedEntities"));
      assertEquals(
          before.path("recognizers").get(1).path("recognizerConfig").path("context"),
          after.path("recognizers").get(1).path("recognizerConfig").path("context"));
      assertCachedReads(fixture.tag(), after);
      Tag current = api(fixture.tag());
      assertEquals("PersonalDateRecognizer", current.getRecognizers().getFirst().getName());
      awaitSearch(fixture.tag(), current);
      first.reconcile(fixture.seed(), fixture.tag().getId());
      assertEquals(after, raw(fixture.tag()));
    }
  }

  @Test
  void sameVersionAdministratorEditDefeatsStaleContentCasAndSurvivesReconciliation(
      TestNamespace ns) {
    Fixture fixture = fixture(ns, "C");
    String snapshot = raw(fixture.tag()).toString();
    ObjectNode administrator = (ObjectNode) JsonUtils.readTree(snapshot);
    ((ObjectNode) administrator.path("recognizers").get(0)).put("confidenceThreshold", 0.9);
    administrator.put("updatedAt", administrator.path("updatedAt").asLong() + 1);
    write(fixture.tag(), administrator);
    EntityDAO<Tag> dao = dao();
    assertEquals(
        0,
        dao.updateIfMatches(
            dao.getTableName(),
            dao.getNameHashColumn(),
            fixture.tag().getFullyQualifiedName(),
            fixture.tag().getId().toString(),
            snapshot,
            snapshot));
    new Adapter().reconcile(fixture.seed(), fixture.tag().getId());
    assertEquals(administrator, raw(fixture.tag()));
    assertEquals(0.9, api(fixture.tag()).getRecognizers().getFirst().getConfidenceThreshold());
  }

  @Test
  void deletedDefaultsNeverReturnOrEnableClassificationAndSoftDeletedRowsAreUntouched(
      TestNamespace ns) {
    for (String shape : List.of("[]", "date", "spacy")) {
      Fixture fixture = fixture(ns, "C");
      ObjectNode current = raw(fixture.tag());
      ArrayNode entries = (ArrayNode) current.path("recognizers");
      if ("[]".equals(shape)) {
        entries.removeAll();
      } else {
        entries.remove("date".equals(shape) ? 0 : 1);
      }
      // Keep unrelated seeded slots present: this test isolates deliberate affected-slot deletion.
      for (JsonNode entry : JsonUtils.valueToTree(fixture.seed().getRecognizers())) {
        if (List.of("PhoneRecognizer", "UrlRecognizer").contains(entry.path("name").asText())) {
          entries.add(entry.deepCopy());
        }
      }
      current.put("autoClassificationEnabled", false);
      current.put("disabled", true);
      write(fixture.tag(), current);
      Adapter adapter = new Adapter();
      adapter.reconcile(fixture.seed(), fixture.tag().getId());
      adapter.reconcile(fixture.seed(), fixture.tag().getId());
      assertEquals(current, raw(fixture.tag()));
      assertFalse(api(fixture.tag()).getAutoClassificationEnabled());
    }
    Fixture deleted = fixture(ns, "B");
    ObjectNode rawDeleted = raw(deleted.tag());
    rawDeleted.put("deleted", true);
    rawDeleted.put("provider", "user");
    write(deleted.tag(), rawDeleted);
    new Adapter().reconcile(deleted.seed(), deleted.tag().getId());
    assertEquals(rawDeleted, raw(deleted.tag()));
  }

  @Test
  void postCommitSearchFailureKeepsDatabaseAndCacheCorrectAndCanBeRepaired(TestNamespace ns) {
    Fixture fixture = fixture(ns, "C");
    Tag old = api(fixture.tag());
    Entity.getSearchRepository().updateEntity(reference(old));
    awaitSearch(old, old);
    assertCachedReads(fixture.tag(), raw(fixture.tag()));
    SearchRepository unavailable = spy(Entity.getSearchRepository());
    doThrow(new IllegalStateException("synthetic search boundary outage"))
        .when(unavailable)
        .updateEntity(any(EntityReference.class));
    Adapter adapter = new Adapter(unavailable);
    adapter.reconcile(fixture.seed(), fixture.tag().getId());
    assertCachedReads(fixture.tag(), raw(fixture.tag()));
    Tag committed = api(fixture.tag());
    assertEquals("PersonalDateRecognizer", committed.getRecognizers().getFirst().getName());
    // The application retry worker may already have consumed our owned row and repaired it.
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              boolean durable =
                  Entity.getCollectionDAO()
                      .searchIndexRetryQueueDAO()
                      .findByStatuses(
                          List.of(
                              SearchIndexRetryQueue.STATUS_PENDING,
                              SearchIndexRetryQueue.STATUS_PENDING_RETRY_1,
                              SearchIndexRetryQueue.STATUS_PENDING_RETRY_2,
                              SearchIndexRetryQueue.STATUS_IN_PROGRESS,
                              SearchIndexRetryQueue.STATUS_FAILED),
                          10000)
                      .stream()
                      .anyMatch(row -> fixture.tag().getId().toString().equals(row.getEntityId()));
              assertTrue(durable || searchMatches(fixture.tag(), committed));
            });
    Entity.getSearchRepository().updateEntity(reference(fixture.tag()));
    awaitSearch(fixture.tag(), committed);
    assertEquals(
        "PersonalDateRecognizer",
        raw(fixture.tag()).path("recognizers").get(0).path("name").asText());
  }

  @Test
  void providerRepairSharesTheCasWithoutReenablingOrResurrectingAffectedSlots(TestNamespace ns) {
    Fixture fixture = fixture(ns, "C");
    ObjectNode current = raw(fixture.tag());
    current.put("provider", "user");
    current.put("autoClassificationEnabled", false);
    current.put("autoClassificationPriority", 7);
    ((ArrayNode) current.path("recognizers")).remove(0);
    write(fixture.tag(), current);
    Tag systemSeed = fixture.seed().withProvider(ProviderType.SYSTEM);
    Adapter adapter = new Adapter();
    try {
      adapter.reconcile(systemSeed, fixture.tag().getId());
      ObjectNode expected = current.deepCopy();
      expected.put("provider", "system");
      assertEquals(expected, raw(fixture.tag()));
    } finally {
      adapter.executeInTransaction(
          () -> {
            restoreOwnedFixtureProvider(fixture.tag());
            return null;
          });
    }
  }

  @Test
  void productionDispatchDoesNotConvertOtherTagFqns(TestNamespace ns) {
    Fixture fixture = fixture(ns, "B");
    new Adapter().reconcileSeededTags(List.of(fixture.seed()));
    assertEquals(
        "DateRecognizer", raw(fixture.tag()).path("recognizers").get(0).path("name").asText());
  }

  @Test
  void oldServerCollisionAndPostUpgradeFeedbackRemainIntact(TestNamespace ns) {
    Fixture fixture = fixture(ns, "C");
    JsonNode oldDate = raw(fixture.tag()).path("recognizers").get(0).deepCopy();
    Adapter adapter = new Adapter();
    adapter.reconcile(fixture.seed(), fixture.tag().getId());
    Tag committed = api(fixture.tag());
    JsonNode feedback =
        JsonUtils.readTree(
            "[{\"op\":\"add\",\"path\":\"/recognizers/0/exceptionList/-\",\"value\":{\"entityLink\":\"<#E::table::synthetic.feedback>\",\"reason\":\"after upgrade\"}}]");
    SdkClients.adminClient().tags().patch(committed.getId(), feedback);
    ObjectNode polluted = raw(fixture.tag());
    ((ArrayNode) polluted.path("recognizers")).add(oldDate);
    write(fixture.tag(), polluted);
    adapter.reconcile(fixture.seed(), fixture.tag().getId());
    adapter.reconcile(fixture.seed(), fixture.tag().getId());
    assertEquals(polluted, raw(fixture.tag()));
    assertEquals(2, api(fixture.tag()).getRecognizers().getFirst().getExceptionList().size());
  }

  private Fixture fixture(TestNamespace ns, String variant) {
    String classification =
        ns.trackRoot(
                Entity.CLASSIFICATION,
                SdkClients.adminClient()
                    .classifications()
                    .create(
                        new CreateClassification()
                            .withName(ns.uniqueShortId() + "_date_upgrade_" + variant)
                            .withDescription("Owned personal-date upgrade fixture")))
            .getFullyQualifiedName();
    Tag tag =
        SdkClients.adminClient()
            .tags()
            .create(
                new CreateTag()
                    .withName("NonSensitive")
                    .withClassification(classification)
                    .withDescription("Owned upgrade fixture"));
    JsonNode seedJson =
        resource("/json/data/tags/piiTagsWithRecognizers.json").path("createTags").get(1);
    Tag seed =
        JsonUtils.readValue(seedJson.toString(), Tag.class)
            .withFullyQualifiedName(tag.getFullyQualifiedName())
            .withProvider(tag.getProvider());
    ArrayNode pair =
        (ArrayNode) resource("/json/recognizer-upgrades/non-sensitive-date-" + variant + ".json");
    for (JsonNode entry : pair) {
      ((ObjectNode) entry).put("id", UUID.randomUUID().toString());
      ((ObjectNode) entry)
          .set(
              "exceptionList",
              JsonUtils.readTree(
                  "[{\"entityLink\":\"<#E::table::synthetic.before>\",\"reason\":\"before upgrade\",\"addedAt\":12345} ]"));
    }
    for (JsonNode entry : seedJson.path("recognizers")) {
      if (List.of("PhoneRecognizer", "UrlRecognizer").contains(entry.path("name").asText())) {
        ObjectNode unrelated = entry.deepCopy();
        unrelated.put("id", UUID.randomUUID().toString());
        pair.add(unrelated);
      }
    }
    ObjectNode current = raw(tag);
    current.set("recognizers", pair);
    write(tag, current);
    return new Fixture(tag, seed);
  }

  private void restoreOwnedFixtureProvider(Tag fixture) {
    String snapshot = dao().findJsonByIdForUpdate(fixture.getId(), Include.ALL);
    if (snapshot != null) {
      ObjectNode latest = (ObjectNode) JsonUtils.readTree(snapshot);
      assertEquals(fixture.getId().toString(), latest.path("id").asText());
      assertEquals(fixture.getFullyQualifiedName(), latest.path("fullyQualifiedName").asText());
      if (ProviderType.SYSTEM.value().equals(latest.path("provider").asText())) {
        latest.put("provider", ProviderType.USER.value());
        assertEquals(
            1,
            dao()
                .updateIfMatches(
                    dao().getTableName(),
                    dao().getNameHashColumn(),
                    fixture.getFullyQualifiedName(),
                    fixture.getId().toString(),
                    latest.toString(),
                    snapshot));
        EntityRepository.invalidateCacheForEntity(
            Entity.TAG, fixture.getId(), fixture.getFullyQualifiedName());
      }
    }
  }

  private JsonNode resource(String path) {
    final JsonNode result;
    try (InputStream stream = TagPersonalDateUpgradeIT.class.getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("Missing fixture " + path);
      }
      result = JsonUtils.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read fixture " + path, e);
    }
    return result;
  }

  private static EntityDAO<Tag> dao() {
    return Entity.getCollectionDAO().tagDAO();
  }

  private static ObjectNode raw(Tag tag) {
    return (ObjectNode)
        JsonUtils.readTree(
            dao().findById(dao().getTableName(), tag.getId(), dao().getCondition(Include.ALL)));
  }

  private static void write(Tag tag, ObjectNode json) {
    dao().update(tag.getId(), tag.getFullyQualifiedName(), json.toString());
    EntityRepository.invalidateCacheForEntity(Entity.TAG, tag.getId(), tag.getFullyQualifiedName());
  }

  private static void assertCachedReads(Tag tag, ObjectNode expected) {
    TagRepository repository = (TagRepository) Entity.getEntityRepository(Entity.TAG);
    assertCachedRead(
        expected,
        () ->
            repository.get(
                null, tag.getId(), repository.getFields("recognizers"), Include.NON_DELETED, true),
        () ->
            EntityRepository.CACHE_WITH_ID.getIfPresent(
                new ImmutablePair<>(Entity.TAG, tag.getId())));
    assertCachedRead(
        expected,
        () ->
            repository.getByName(
                null,
                tag.getFullyQualifiedName(),
                repository.getFields("recognizers"),
                Include.NON_DELETED,
                true),
        () ->
            EntityRepository.CACHE_WITH_NAME.getIfPresent(
                new ImmutablePair<>(Entity.TAG, tag.getFullyQualifiedName())));
  }

  private static void assertCachedRead(
      ObjectNode expected, Supplier<Tag> read, Supplier<String> cacheValue) {
    Awaitility.await()
        .pollInSameThread()
        .atMost(Duration.ofSeconds(5))
        .until(
            () -> {
              RequestEntityCache.clear();
              try {
                assertCachedPolicy(expected, read.get());
                String cachedJson = cacheValue.get();
                if (cachedJson != null) {
                  assertCachedJson(expected, cachedJson);
                }
                // Retry only a racing eviction; stale policy must fail immediately.
                return cachedJson != null;
              } finally {
                RequestEntityCache.clear();
              }
            });
  }

  private static void assertCachedJson(ObjectNode expected, String cachedJson) {
    assertNotNull(cachedJson, "The direct repository read must populate the Guava cache");
    assertCachedPolicy(expected, JsonUtils.readValue(cachedJson, Tag.class));
  }

  private static void assertCachedPolicy(ObjectNode expected, Tag actual) {
    JsonNode expectedJson =
        JsonUtils.readTree(
            JsonUtils.pojoToJson(JsonUtils.readValue(expected.toString(), Tag.class)));
    JsonNode actualJson = JsonUtils.readTree(JsonUtils.pojoToJson(actual));
    for (String field :
        List.of(
            "recognizers", "disabled", "autoClassificationEnabled", "autoClassificationPriority")) {
      assertEquals(expectedJson.path(field), actualJson.path(field), "Cached tag field " + field);
    }
  }

  private static Tag api(Tag tag) {
    return SdkClients.adminClient().tags().get(tag.getId().toString(), "recognizers");
  }

  private static EntityReference reference(Tag tag) {
    return new EntityReference()
        .withType(Entity.TAG)
        .withId(tag.getId())
        .withFullyQualifiedName(tag.getFullyQualifiedName());
  }

  private void awaitSearch(Tag tag, Tag expected) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              JsonNode source = searchSource(tag);
              assertEquals(
                  recognizerJson(expected),
                  source.path("recognizers"),
                  "Search recognizers for " + tag.getFullyQualifiedName());
              assertEquals(
                  JsonUtils.valueToTree(expected.getAutoClassificationEnabled()),
                  source.path("autoClassificationEnabled"),
                  "Search classification flag for " + tag.getFullyQualifiedName());
            });
  }

  private boolean searchMatches(Tag tag, Tag expected) {
    JsonNode source = searchSource(tag);
    return recognizerJson(expected).equals(source.path("recognizers"))
        && JsonUtils.valueToTree(expected.getAutoClassificationEnabled())
            .equals(source.path("autoClassificationEnabled"));
  }

  private JsonNode recognizerJson(Tag tag) {
    // Compare timestamp numbers through the same JSON boundary as the search response.
    return JsonUtils.readTree(JsonUtils.pojoToJson(tag.getRecognizers()));
  }

  private JsonNode searchSource(Tag tag) {
    String response =
        SdkClients.adminClient()
            .search()
            .query("id:" + tag.getId())
            .index("tag_search_index")
            .size(1)
            .execute();
    return JsonUtils.readTree(response).path("hits").path("hits").path(0).path("_source");
  }

  private record Fixture(Tag tag, Tag seed) {}

  private static final class Adapter extends TagRepository {
    private final SearchRepository targetSearch;

    Adapter() {
      this(Entity.getSearchRepository());
    }

    Adapter(SearchRepository targetSearch) {
      super(false);
      this.targetSearch = targetSearch;
    }

    @Override
    public SearchRepository getSearchRepository() {
      return targetSearch;
    }

    void reconcile(Tag seed, UUID id) {
      reconcilePersonalDateTag(seed, id);
    }
  }
}
