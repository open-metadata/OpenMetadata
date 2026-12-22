package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.openmetadata.schema.api.services.CreatePipelineService.PipelineServiceType;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.Style;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.ImageList;
import org.openmetadata.schema.type.Profile;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.type.profile.SubscriptionConfig;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Tests for the {@link SearchIndex#buildSearchIndexDoc()} template method, verifying the
 * orchestration: populateCommonFields -> mixin dispatch -> buildSearchIndexDocInternal -> fqnHash ->
 * cleanup.
 */
class BuildSearchIndexDocTest {

  private static MockedStatic<Entity> entityStaticMock;

  @BeforeAll
  static void setUp() {
    SearchRepository mockSearchRepo =
        Mockito.mock(SearchRepository.class, Mockito.RETURNS_DEEP_STUBS);
    entityStaticMock = Mockito.mockStatic(Entity.class);
    entityStaticMock.when(Entity::getSearchRepository).thenReturn(mockSearchRepo);
  }

  @AfterAll
  static void tearDown() {
    entityStaticMock.close();
  }

  private void mockAllStatics() {
    entityStaticMock
        .when(() -> Entity.getEntityTags(anyString(), any()))
        .thenReturn(Collections.emptyList());

    CollectionDAO dao = mock(CollectionDAO.class);
    CollectionDAO.EntityRelationshipDAO relDao = mock(CollectionDAO.EntityRelationshipDAO.class);
    when(dao.relationshipDAO()).thenReturn(relDao);
    when(relDao.findFrom(any(UUID.class), anyString(), anyInt()))
        .thenReturn(Collections.emptyList());
    entityStaticMock.when(Entity::getCollectionDAO).thenReturn(dao);
  }

  // ==================== Phase 1: populateCommonFields dispatch ====================

  @Test
  void testEntityInterface_getsCommonFields() {
    Dashboard d =
        new Dashboard()
            .withId(UUID.randomUUID())
            .withName("test")
            .withFullyQualifiedName("svc.test");

    mockAllStatics();

    Map<String, Object> result = new DashboardIndex(d).buildSearchIndexDoc();

    // displayName falls back to name when entity has no explicit displayName
    assertEquals("test", result.get("displayName"));
    assertEquals(Entity.DASHBOARD, result.get("entityType"));
    assertNotNull(result.get("owners"));
  }

  @Test
  void aRunDocumentCarriesItsPipelinesAccessFields() {
    EntityReference owner =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("o");
    EntityReference domain =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DOMAIN).withName("d");
    EntityReference service =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.PIPELINE_SERVICE)
            .withName("airflow");
    TagLabel tier = new TagLabel().withTagFQN("Tier.Tier1");
    TagLabel taskTag = new TagLabel().withTagFQN("PII.Sensitive");
    Pipeline pipeline =
        new Pipeline()
            .withId(UUID.randomUUID())
            .withName("p")
            .withFullyQualifiedName("svc.p")
            .withServiceType(
                org.openmetadata.schema.api.services.CreatePipelineService.PipelineServiceType
                    .Airflow)
            .withService(service)
            .withOwners(List.of(owner))
            .withDomains(List.of(domain))
            .withTags(List.of(tier))
            .withCertification(
                new AssetCertification()
                    .withTagLabel(new TagLabel().withTagFQN("Certification.Gold")));
    org.openmetadata.schema.entity.data.PipelineStatus status =
        new org.openmetadata.schema.entity.data.PipelineStatus()
            .withExecutionId("exec-1")
            .withTimestamp(System.currentTimeMillis())
            .withExecutionStatus(org.openmetadata.schema.type.StatusType.Successful);

    mockAllStatics();
    // getAllTags merges the tags of the pipeline's tasks into its own.
    entityStaticMock
        .when(() -> Entity.getEntityTags(Entity.PIPELINE, pipeline))
        .thenReturn(List.of(tier, taskTag));

    Map<String, Object> result = new PipelineExecutionIndex(pipeline, status).buildSearchIndexDoc();

    assertEquals("pipelineExecution", result.get("entityType"));
    assertEquals(owner.getId().toString(), first(result, "owners").get("id"));
    assertEquals(domain.getId().toString(), first(result, "domains").get("id"));
    assertEquals(service.getId().toString(), ((Map<?, ?>) result.get("service")).get("id"));
    assertEquals(List.of("PII.Sensitive"), tagFqns(result.get("tags")));
    assertEquals("Tier.Tier1", ((Map<?, ?>) result.get("tier")).get("tagFQN"));
    assertEquals(
        "Certification.Gold",
        ((Map<?, ?>) ((Map<?, ?>) result.get("certification")).get("tagLabel")).get("tagFQN"));
  }

  @Test
  void aRunDocumentMeasuresItsRuntimeFromItsStartNotItsKey() {
    long logicalDate = 1_000L;
    Pipeline pipeline =
        new Pipeline()
            .withId(UUID.randomUUID())
            .withName("p")
            .withFullyQualifiedName("svc.p")
            .withServiceType(PipelineServiceType.Airflow);
    PipelineStatus run =
        new PipelineStatus()
            .withExecutionId("exec-2")
            .withTimestamp(logicalDate)
            .withStartTime(90_000L)
            .withEndTime(90_600L)
            .withExecutionStatus(StatusType.Failed);
    mockAllStatics();
    entityStaticMock
        .when(() -> Entity.getEntityTags(Entity.PIPELINE, pipeline))
        .thenReturn(List.of());

    Map<String, Object> result = new PipelineExecutionIndex(pipeline, run).buildSearchIndexDoc();

    assertEquals(logicalDate, result.get("timestamp"));
    assertEquals(90_000L, result.get("startTime"));
    assertEquals(600L, result.get("runtime"));
  }

  private static Map<?, ?> first(Map<String, Object> doc, String field) {
    return (Map<?, ?>) ((List<?>) doc.get(field)).get(0);
  }

  private static List<Object> tagFqns(Object tags) {
    return ((List<?>) tags).stream().<Object>map(tag -> ((Map<?, ?>) tag).get("tagFQN")).toList();
  }

  // ==================== Phase 2: Mixin dispatch ====================

  @Test
  void testDataAssetIndex_getsAllThreeMixins() {
    EntityReference serviceRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("dashboardService")
            .withName("looker");

    Dashboard d =
        new Dashboard()
            .withId(UUID.randomUUID())
            .withName("d")
            .withFullyQualifiedName("looker.d")
            .withService(serviceRef)
            .withServiceType(
                org.openmetadata.schema.api.data.CreateDashboardDataModel.DashboardServiceType
                    .Looker);

    mockAllStatics();

    Map<String, Object> result = new DashboardIndex(d).buildSearchIndexDoc();

    // TaggableIndex
    assertTrue(result.containsKey("tags"));
    assertTrue(result.containsKey("tier"));
    assertTrue(result.containsKey("classificationTags"));
    assertTrue(result.containsKey("glossaryTags"));
    // ServiceBackedIndex
    assertNotNull(result.get("service"));
    assertNotNull(result.get("serviceType"));
    // LineageIndex
    assertTrue(result.containsKey("upstreamLineage"));
  }

  @Test
  void testServiceBackedIndex_usesPrefetchedServiceStyle() {
    EntityReference serviceRef =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType("dashboardService")
            .withName("looker");
    Style style =
        new Style().withColor("#1A2B3C").withIconURL("https://example.com/custom-dashboard.svg");

    Dashboard d =
        new Dashboard()
            .withId(UUID.randomUUID())
            .withName("d")
            .withFullyQualifiedName("looker.d")
            .withService(serviceRef)
            .withServiceType(
                org.openmetadata.schema.api.data.CreateDashboardDataModel.DashboardServiceType
                    .Looker);

    mockAllStatics();

    Map<String, Object> result =
        new DashboardIndex(d)
            .buildSearchIndexDoc(
                DocBuildContext.of(
                    null, DocBuildContext.ServiceStylePrefetch.prefetched(Optional.of(style))));
    Object serviceDoc = result.get("service");

    assertTrue(serviceDoc instanceof Map<?, ?>);
    Map<?, ?> serviceMap = (Map<?, ?>) serviceDoc;
    assertEquals(style, serviceMap.get(Entity.FIELD_STYLE));
  }

  @Test
  void testTaggableAndLineageOnly_noServiceFields() {
    Domain domain =
        new Domain().withId(UUID.randomUUID()).withName("eng").withFullyQualifiedName("eng");

    mockAllStatics();

    Map<String, Object> result = new DomainIndex(domain).buildSearchIndexDoc();

    // TaggableIndex
    assertTrue(result.containsKey("tags"));
    // LineageIndex
    assertTrue(result.containsKey("upstreamLineage"));
    // NOT ServiceBackedIndex
    assertFalse(result.containsKey("serviceType"));
  }

  @Test
  void testTaggableOnly_noServiceOrLineage() {
    Query query =
        new Query().withId(UUID.randomUUID()).withName("q").withFullyQualifiedName("svc.q");

    mockAllStatics();

    Map<String, Object> result = new QueryIndex(query).buildSearchIndexDoc();

    // TaggableIndex
    assertTrue(result.containsKey("tags"));
    // NOT LineageIndex
    assertFalse(result.containsKey("upstreamLineage"));
    // NOT ServiceBackedIndex
    assertFalse(result.containsKey("serviceType"));
  }

  @Test
  void testLineageOnly_noTagsOrService() {
    DatabaseService svc =
        new DatabaseService()
            .withId(UUID.randomUUID())
            .withName("mysql")
            .withFullyQualifiedName("mysql");

    mockAllStatics();

    Map<String, Object> result = new DatabaseServiceIndex(svc).buildSearchIndexDoc();

    // LineageIndex
    assertTrue(result.containsKey("upstreamLineage"));
    // TaggableIndex (service indexes now implement TaggableIndex)
    assertTrue(result.containsKey("classificationTags"));
    assertTrue(result.containsKey("glossaryTags"));
    assertTrue(result.containsKey("tier"));
    // NOT ServiceBackedIndex (it IS a service, not service-backed)
    assertFalse(result.containsKey("serviceType"));
  }

  @Test
  void testBaseSearchIndexOnly_getsCommonFieldsButNoMixinFields() {
    // UserIndex implements bare SearchIndex (no TaggableIndex, no LineageIndex)
    org.openmetadata.schema.entity.teams.User user =
        new org.openmetadata.schema.entity.teams.User()
            .withId(UUID.randomUUID())
            .withName("alice")
            .withFullyQualifiedName("alice");

    mockAllStatics();

    Map<String, Object> result = new UserIndex(user).buildSearchIndexDoc();

    // Common fields present (displayName falls back to name)
    assertEquals(Entity.USER, result.get("entityType"));
    // No mixin-applied fields
    assertFalse(result.containsKey("classificationTags"));
    assertFalse(result.containsKey("glossaryTags"));
    assertFalse(result.containsKey("tier"));
    assertFalse(result.containsKey("upstreamLineage"));
    assertFalse(result.containsKey("service"));
  }

  @Test
  void profileWebhooksOfUsersAndTeamsAreNotIndexed() {
    Profile profile =
        new Profile()
            .withImages(new ImageList().withImage(URI.create("https://img.example.com/a.png")))
            .withSubscription(
                new SubscriptionConfig()
                    .withSlack(
                        new Webhook().withEndpoint(URI.create("https://hooks.example.com/x"))));
    mockAllStatics();

    List<Map<String, Object>> docs =
        List.of(
            new UserIndex(
                    new User()
                        .withId(UUID.randomUUID())
                        .withName("alice")
                        .withFullyQualifiedName("alice")
                        .withProfile(profile))
                .buildSearchIndexDoc(),
            new TeamIndex(
                    new Team()
                        .withId(UUID.randomUUID())
                        .withName("data")
                        .withFullyQualifiedName("data")
                        .withProfile(profile))
                .buildSearchIndexDoc());

    for (Map<String, Object> doc : docs) {
      Map<?, ?> indexedProfile = (Map<?, ?>) doc.get("profile");
      assertFalse(indexedProfile.containsKey("subscription"), doc.toString());
      assertTrue(indexedProfile.containsKey("images"), doc.toString());
    }
  }

  // ==================== Phase 4: fqnHash ====================

  @Test
  void testFqnHash_generatedWhenFqnPresent() {
    Dashboard d =
        new Dashboard()
            .withId(UUID.randomUUID())
            .withName("hash-test")
            .withFullyQualifiedName("svc.hash-test");

    mockAllStatics();

    Map<String, Object> result = new DashboardIndex(d).buildSearchIndexDoc();

    assertNotNull(result.get("fqnHash"));
    assertEquals(FullyQualifiedName.buildHash("svc.hash-test"), result.get("fqnHash"));
  }

  @Test
  void testFqnHash_generatedForMultiPartFqn() {
    Dashboard d =
        new Dashboard()
            .withId(UUID.randomUUID())
            .withName("deep")
            .withFullyQualifiedName("svc.project.deep");

    mockAllStatics();

    Map<String, Object> result = new DashboardIndex(d).buildSearchIndexDoc();

    assertNotNull(result.get("fqnHash"));
    assertEquals(FullyQualifiedName.buildHash("svc.project.deep"), result.get("fqnHash"));
  }

  // ==================== Phase 5: removeNonIndexableFields ====================

  @Test
  void testChangeDescriptionRemovedFromDoc() {
    Dashboard d =
        new Dashboard()
            .withId(UUID.randomUUID())
            .withName("cleanup-test")
            .withFullyQualifiedName("svc.cleanup-test");

    mockAllStatics();

    Map<String, Object> result = new DashboardIndex(d).buildSearchIndexDoc();

    assertFalse(result.containsKey("changeDescription"));
    assertFalse(result.containsKey("incrementalChangeDescription"));
    assertFalse(result.containsKey("connection"));
    assertFalse(result.containsKey("changeSummary"));
  }
}
