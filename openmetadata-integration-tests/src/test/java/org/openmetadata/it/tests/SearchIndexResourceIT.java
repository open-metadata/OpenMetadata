package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.SearchServiceTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateSearchIndex;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.SearchIndex;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.SearchService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.SearchIndexDataType;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.searchindex.SearchIndexSampleData;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.searchindex.SearchIndexResource;
import org.openmetadata.service.security.mask.PIIMasker;

/**
 * Integration tests for SearchIndex entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds search index-specific tests for
 * fields and mapping configuration.
 *
 * <p>Migrated from: org.openmetadata.service.resources.searchindex.SearchIndexResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class SearchIndexResourceIT extends BaseEntityIT<SearchIndex, CreateSearchIndex> {

  private static final List<String> SAMPLE_MESSAGES =
      List.of(
          "{\"publicId\":1,\"payload\":{\"contact\":{\"details\":{\"email\":\"SAMPLE_SECRET_A\"}}}}",
          "opaque SAMPLE_SECRET_B");

  private enum SampleTagLocation {
    ENTITY,
    FIELD,
    DEEP_FIELD,
    NON_SENSITIVE
  }

  private String defaultListService;

  /** A search index inherits its service's domain, though the domain PATCH tests skip it. */
  @Override
  protected boolean inheritsDomainFromParent() {
    return true;
  }

  {
    supportsLineage = true;
    supportsSearchIndex = false;
    supportsAsyncDelete = true;
    supportsCustomExtension = true;
    supportsDomains = false;
    supportsLifeCycle = true;
    supportsListHistoryByTimestamp = true;
    supportsBulkAPI = true;
    supportsDataContract = true;
  }

  private static final TestNamespace CLASS_NAMESPACE = new TestNamespace("SearchIndexResourceIT");
  private static volatile SearchService sharedService;

  @BeforeAll
  static void createSharedService() {
    sharedService = SearchServiceTestFactory.createElasticSearch(CLASS_NAMESPACE);
  }

  @AfterAll
  static void deleteSharedService() {
    sharedService = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private SearchService resolveService(TestNamespace ns) {
    SearchService service = sharedService;
    return service != null && ns.belongsTo(SearchIndexResourceIT.class)
        ? service
        : SearchServiceTestFactory.createElasticSearch(ns);
  }

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  @Override
  protected String getResourcePath() {
    return SearchIndexResource.COLLECTION_PATH;
  }

  @Override
  protected CreateSearchIndex createMinimalRequest(TestNamespace ns) {
    List<SearchIndexField> fields = createDefaultFields();

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex"));
    request.setService(resolveService(ns).getFullyQualifiedName());
    request.setDescription("Test search index created by integration test");
    request.setFields(fields);

    return request;
  }

  @Override
  protected CreateSearchIndex createRequest(String name, TestNamespace ns) {
    List<SearchIndexField> fields = createDefaultFields();

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(name);
    request.setService(resolveService(ns).getFullyQualifiedName());
    request.setFields(fields);

    return request;
  }

  private List<SearchIndexField> createDefaultFields() {
    SearchIndexField idField =
        new SearchIndexField()
            .withName("id")
            .withDataType(SearchIndexDataType.TEXT)
            .withDescription("ID field");
    SearchIndexField nameField =
        new SearchIndexField()
            .withName("name")
            .withDataType(SearchIndexDataType.KEYWORD)
            .withDescription("Name field");
    return Arrays.asList(idField, nameField);
  }

  @Override
  protected SearchIndex createEntity(CreateSearchIndex createRequest) {
    SearchIndex searchIndex = SdkClients.adminClient().searchIndexes().create(createRequest);
    if (defaultListService == null && searchIndex.getService() != null) {
      defaultListService = searchIndex.getService().getFullyQualifiedName();
    }
    return searchIndex;
  }

  @Override
  protected SearchIndex getEntity(String id) {
    return SdkClients.adminClient().searchIndexes().get(id);
  }

  @Override
  protected SearchIndex getEntityByName(String fqn) {
    return SdkClients.adminClient().searchIndexes().getByName(fqn);
  }

  @Override
  protected SearchIndex patchEntity(String id, SearchIndex entity) {
    return SdkClients.adminClient().searchIndexes().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().searchIndexes().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().searchIndexes().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().searchIndexes().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "searchIndex";
  }

  @Override
  protected void validateCreatedEntity(SearchIndex entity, CreateSearchIndex createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getService(), "SearchIndex must have a service");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()),
        "FQN should contain search index name");
  }

  @Override
  protected ListResponse<SearchIndex> listEntities(ListParams params) {
    if (!params.getFilters().containsKey("service") && defaultListService != null) {
      params = params.copy();
      params.setService(defaultListService);
    }
    return SdkClients.adminClient().searchIndexes().list(params);
  }

  @Override
  protected SearchIndex getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().searchIndexes().get(id, fields);
  }

  @Override
  protected SearchIndex getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().searchIndexes().getByName(fqn, fields);
  }

  @Override
  protected SearchIndex getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().searchIndexes().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().searchIndexes().getVersionList(id);
  }

  @Override
  protected SearchIndex getVersion(UUID id, Double version) {
    return SdkClients.adminClient().searchIndexes().getVersion(id.toString(), version);
  }

  // ===================================================================
  // SEARCH INDEX-SPECIFIC TESTS
  // ===================================================================

  @Test
  void post_searchIndexWithoutRequiredFields_4xx(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_no_service"));

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating search index without service should fail");
  }

  @Test
  void post_searchIndexWithFields_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields =
        Arrays.asList(
            new SearchIndexField()
                .withName("title")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("Title field"),
            new SearchIndexField()
                .withName("timestamp")
                .withDataType(SearchIndexDataType.DATE)
                .withDescription("Timestamp field"));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_with_fields"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);
    assertNotNull(searchIndex.getFields());
    assertEquals(2, searchIndex.getFields().size());
  }

  @Test
  void post_searchIndexWithInvalidFieldName_4xx(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_invalid_field"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(
        List.of(
            new SearchIndexField()
                .withName("title>invalid")
                .withDataType(SearchIndexDataType.TEXT)));

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating search index with invalid field name should fail");
  }

  @Test
  void put_searchIndexFields_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> initialFields = createDefaultFields();
    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_add_fields"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(initialFields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);

    List<SearchIndexField> newFields =
        Arrays.asList(
            new SearchIndexField()
                .withName("added_field")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("Added field"));

    searchIndex.setFields(newFields);
    SearchIndex updated = patchEntity(searchIndex.getId().toString(), searchIndex);
    assertNotNull(updated);
    assertNotNull(updated.getFields());
  }

  @Test
  void test_searchIndexInheritsDomainFromService(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields = createDefaultFields();
    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_inherit_domain"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);
    assertNotNull(searchIndex.getService());
    assertEquals(service.getFullyQualifiedName(), searchIndex.getService().getFullyQualifiedName());
  }

  @Test
  void post_searchIndexWithDifferentService_200_OK(TestNamespace ns) {
    SearchService elasticSearchService = SearchServiceTestFactory.createElasticSearch(ns);
    SearchService openSearchService = SearchServiceTestFactory.createOpenSearch(ns);

    List<SearchService> services = Arrays.asList(elasticSearchService, openSearchService);

    for (int i = 0; i < services.size(); i++) {
      SearchService service = services.get(i);
      List<SearchIndexField> fields = createDefaultFields();

      CreateSearchIndex request = new CreateSearchIndex();
      request.setName(ns.prefix("searchindex_service_" + i));
      request.setService(service.getFullyQualifiedName());
      request.setFields(fields);

      SearchIndex searchIndex = createEntity(request);
      assertNotNull(searchIndex);
      assertEquals(
          service.getFullyQualifiedName(), searchIndex.getService().getFullyQualifiedName());
    }

    ListParams params = new ListParams();
    params.setLimit(100);
    params.setService(elasticSearchService.getFullyQualifiedName());

    ListResponse<SearchIndex> list = listEntities(params);
    assertTrue(list.getData().size() >= 1);
    for (SearchIndex searchIndex : list.getData()) {
      assertEquals(
          elasticSearchService.getFullyQualifiedName(),
          searchIndex.getService().getFullyQualifiedName());
    }
  }

  @Test
  void put_searchIndexUpdateNestedFields_200_OK(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> childFields =
        new ArrayList<>(
            Arrays.asList(
                new SearchIndexField()
                    .withName("name")
                    .withDataType(SearchIndexDataType.TEXT)
                    .withDescription("Name field"),
                new SearchIndexField()
                    .withName("displayName")
                    .withDataType(SearchIndexDataType.KEYWORD)
                    .withDescription("Display name field")));

    List<SearchIndexField> fields =
        List.of(
            new SearchIndexField()
                .withName("tableSearchIndex")
                .withDataType(SearchIndexDataType.NESTED)
                .withChildren(childFields));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_nested_fields"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);
    assertNotNull(searchIndex.getFields());
    assertEquals(1, searchIndex.getFields().size());
    assertNotNull(searchIndex.getFields().get(0).getChildren());
    assertEquals(2, searchIndex.getFields().get(0).getChildren().size());

    childFields.add(
        new SearchIndexField()
            .withName("updatedBy")
            .withDataType(SearchIndexDataType.KEYWORD)
            .withDescription("Updated by field"));

    List<SearchIndexField> updatedFields =
        List.of(
            new SearchIndexField()
                .withName("tableSearchIndex")
                .withDataType(SearchIndexDataType.NESTED)
                .withChildren(childFields));

    searchIndex.setFields(updatedFields);
    SearchIndex updated = patchEntity(searchIndex.getId().toString(), searchIndex);
    assertNotNull(updated);
    assertNotNull(updated.getFields());
    assertEquals(1, updated.getFields().size());
    assertNotNull(updated.getFields().get(0).getChildren());
    assertEquals(3, updated.getFields().get(0).getChildren().size());
  }

  @Test
  void put_searchIndexMultipleFieldTypes_200_OK(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields =
        Arrays.asList(
            new SearchIndexField()
                .withName("id")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("ID field"),
            new SearchIndexField()
                .withName("firstName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("First name field"),
            new SearchIndexField()
                .withName("lastName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("Last name field"),
            new SearchIndexField()
                .withName("email")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("Email field"),
            new SearchIndexField()
                .withName("tags")
                .withDataType(SearchIndexDataType.ARRAY)
                .withDescription("Tags array field"),
            new SearchIndexField()
                .withName("address")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("Address field"),
            new SearchIndexField()
                .withName("postalCode")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("Postal code field"),
            new SearchIndexField()
                .withName("county")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("County field"));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_field_types"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);
    SearchIndex retrieved = getEntity(searchIndex.getId().toString());
    assertNotNull(retrieved.getFields());
    assertEquals(8, retrieved.getFields().size());

    for (SearchIndexField field : retrieved.getFields()) {
      assertNotNull(field.getFullyQualifiedName());
      assertNotNull(field.getDataType());
    }
  }

  @Test
  void patch_searchIndexAddFields_200_OK(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> initialFields =
        Arrays.asList(
            new SearchIndexField()
                .withName("id")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("ID field"),
            new SearchIndexField()
                .withName("firstName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("First name field"),
            new SearchIndexField()
                .withName("lastName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("Last name field"),
            new SearchIndexField()
                .withName("email")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("Email field"));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_patch_fields"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(initialFields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);
    assertEquals(4, searchIndex.getFields().size());

    List<SearchIndexField> updatedFields = new ArrayList<>(initialFields);
    updatedFields.add(
        new SearchIndexField()
            .withName("phone")
            .withDataType(SearchIndexDataType.TEXT)
            .withDescription("Phone number field"));

    searchIndex.setFields(updatedFields);
    SearchIndex updated = patchEntity(searchIndex.getId().toString(), searchIndex);
    assertNotNull(updated);
    assertEquals(5, updated.getFields().size());
  }

  @Test
  @Disabled("SearchIndex sample data PUT returns null - needs investigation")
  void put_searchIndexSampleData_200_OK(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields =
        Arrays.asList(
            new SearchIndexField()
                .withName("email")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("Email field"),
            new SearchIndexField()
                .withName("firstName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("First name field"),
            new SearchIndexField()
                .withName("lastName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("Last name field"));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_sample_data"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);

    List<String> messages =
        Arrays.asList(
            "{\"email\": \"email1@email.com\", \"firstName\": \"Bob\", \"lastName\": \"Jones\"}",
            "{\"email\": \"email2@email.com\", \"firstName\": \"Test\", \"lastName\": \"User\"}",
            "{\"email\": \"email3@email.com\", \"firstName\": \"Jane\", \"lastName\": \"Doe\"}");

    SearchIndexSampleData sampleData = new SearchIndexSampleData().withMessages(messages);
    searchIndex.setSampleData(sampleData);

    SearchIndex updated = patchEntity(searchIndex.getId().toString(), searchIndex);
    assertNotNull(updated);

    SearchIndex retrieved = getEntityWithFields(searchIndex.getId().toString(), "sampleData");
    assertNotNull(retrieved.getSampleData());
    assertEquals(3, retrieved.getSampleData().getMessages().size());

    List<String> updatedMessages =
        Arrays.asList(
            "{\"email\": \"email1@email.com\", \"firstName\": \"Bob\", \"lastName\": \"Jones\"}",
            "{\"email\": \"email2@email.com\", \"firstName\": \"Test\", \"lastName\": \"User\"}");

    sampleData.setMessages(updatedMessages);
    searchIndex.setSampleData(sampleData);
    SearchIndex updated2 = patchEntity(searchIndex.getId().toString(), searchIndex);
    assertNotNull(updated2);

    SearchIndex retrieved2 = getEntityWithFields(searchIndex.getId().toString(), "sampleData");
    assertNotNull(retrieved2.getSampleData());
    assertEquals(2, retrieved2.getSampleData().getMessages().size());
  }

  @Test
  void test_searchIndexFieldValidation(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> validFields =
        List.of(
            new SearchIndexField()
                .withName("validField")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("Valid field"));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_field_validation"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(validFields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);
    assertNotNull(searchIndex.getFields());
    assertEquals(1, searchIndex.getFields().size());

    for (SearchIndexField field : searchIndex.getFields()) {
      assertNotNull(field.getFullyQualifiedName());
      assertNotNull(field.getDataType());
    }
  }

  @Test
  void patch_searchIndexUsingFqn_200_OK(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields =
        Arrays.asList(
            new SearchIndexField()
                .withName("id")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("ID field"),
            new SearchIndexField()
                .withName("firstName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("First name field"));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_patch_fqn"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);

    List<SearchIndexField> updatedFields = new ArrayList<>(fields);
    updatedFields.add(
        new SearchIndexField()
            .withName("lastName")
            .withDataType(SearchIndexDataType.TEXT)
            .withDescription("Last name field"));

    searchIndex.setFields(updatedFields);
    SearchIndex updated = patchEntity(searchIndex.getId().toString(), searchIndex);
    assertNotNull(updated);
    assertEquals(3, updated.getFields().size());
  }

  @Test
  void list_searchIndexesByService(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    for (int i = 0; i < 5; i++) {
      List<SearchIndexField> fields = createDefaultFields();
      CreateSearchIndex request = new CreateSearchIndex();
      request.setName(ns.prefix("searchindex_list_" + i));
      request.setService(service.getFullyQualifiedName());
      request.setFields(fields);
      createEntity(request);
    }

    ListParams params = new ListParams();
    params.setLimit(100);
    params.setService(service.getFullyQualifiedName());

    ListResponse<SearchIndex> response = listEntities(params);
    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 5);

    for (SearchIndex searchIndex : response.getData()) {
      assertEquals(
          service.getFullyQualifiedName(), searchIndex.getService().getFullyQualifiedName());
    }
  }

  @Test
  void test_searchIndexVersionHistory(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields = createDefaultFields();
    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_versions"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);
    request.setDescription("Version 1");

    SearchIndex searchIndex = createEntity(request);
    Double v1 = searchIndex.getVersion();

    searchIndex.setDescription("Version 2");
    SearchIndex v2SearchIndex = patchEntity(searchIndex.getId().toString(), searchIndex);
    assertTrue(v2SearchIndex.getVersion() > v1);

    EntityHistory history = getVersionHistory(searchIndex.getId());
    assertNotNull(history);
    assertTrue(history.getVersions().size() >= 2);
  }

  @Test
  void post_searchIndexWithInvalidService_4xx(TestNamespace ns) {
    String nonExistentServiceFqn = "non_existent_search_service_" + UUID.randomUUID();
    List<SearchIndexField> fields = createDefaultFields();

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_invalid_service"));
    request.setService(nonExistentServiceFqn);
    request.setFields(fields);

    assertThrows(
        Exception.class,
        () -> createEntity(request),
        "Creating search index with non-existent service should fail");
  }

  @Test
  void test_getSearchIndexWithFields(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields = createDefaultFields();
    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_with_fields_query"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);

    SearchIndex withFields = getEntityWithFields(searchIndex.getId().toString(), "fields,service");
    assertNotNull(withFields.getFields());
    assertNotNull(withFields.getService());

    SearchIndex minimal = getEntity(searchIndex.getId().toString());
    assertNotNull(minimal);
  }

  @Test
  void test_searchIndexFieldsWithTags(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    TagLabel personalDataTag = new TagLabel().withTagFQN("PII.Sensitive");

    List<SearchIndexField> fields =
        Arrays.asList(
            new SearchIndexField()
                .withName("email")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withDescription("Email field")
                .withTags(List.of(personalDataTag)),
            new SearchIndexField()
                .withName("firstName")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription("First name field"));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_field_tags"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);

    SearchIndex retrieved = getEntityWithFields(searchIndex.getId().toString(), "fields,tags");
    assertNotNull(retrieved.getFields());
    assertTrue(retrieved.getFields().size() >= 2);

    SearchIndexField emailField =
        retrieved.getFields().stream()
            .filter(f -> f.getName().equals("email"))
            .findFirst()
            .orElse(null);

    assertNotNull(emailField);
  }

  @Test
  void test_deleteAndRestoreSearchIndex(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields = createDefaultFields();
    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("searchindex_delete_restore"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    assertNotNull(searchIndex);
    String id = searchIndex.getId().toString();

    deleteEntity(id);

    SearchIndex deleted = getEntityIncludeDeleted(id);
    assertNotNull(deleted.getDeleted());
    assertTrue(deleted.getDeleted());

    restoreEntity(id);

    SearchIndex restored = getEntity(id);
    assertNotNull(restored);
    // After restore, deleted should be false (not null)
    assertNotNull(restored.getDeleted());
    assertFalse(restored.getDeleted());
  }

  // ===================================================================
  // PATCH TESTS FOR NESTED SEARCH INDEX FIELDS
  // ===================================================================

  @Test
  void patch_searchIndexFieldDescription_200(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);

    List<SearchIndexField> fields =
        Arrays.asList(
            new SearchIndexField().withName("title").withDataType(SearchIndexDataType.TEXT),
            new SearchIndexField().withName("body").withDataType(SearchIndexDataType.TEXT));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("patch_field_desc"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    SearchIndex fetched = getEntityWithFields(searchIndex.getId().toString(), "tags,fields");
    Double versionBefore = fetched.getVersion();

    fetched.getFields().get(0).setDescription("Document title");
    SearchIndex patched = patchEntity(fetched.getId().toString(), fetched);

    assertTrue(patched.getVersion() > versionBefore);

    SearchIndex verified = getEntityWithFields(patched.getId().toString(), "tags,fields");
    assertEquals("Document title", verified.getFields().get(0).getDescription());
  }

  @Test
  void patch_searchIndexFieldTags_200(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);
    SharedEntities shared = SharedEntities.get();

    List<SearchIndexField> fields =
        Arrays.asList(
            new SearchIndexField().withName("email").withDataType(SearchIndexDataType.TEXT),
            new SearchIndexField().withName("content").withDataType(SearchIndexDataType.TEXT));

    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("patch_field_tags"));
    request.setService(service.getFullyQualifiedName());
    request.setFields(fields);

    SearchIndex searchIndex = createEntity(request);
    SearchIndex fetched = getEntityWithFields(searchIndex.getId().toString(), "tags,fields");
    Double versionBefore = fetched.getVersion();

    TagLabel piiTag = shared.PII_SENSITIVE_TAG_LABEL;
    fetched.getFields().get(0).setTags(new ArrayList<>(List.of(piiTag)));
    SearchIndex patched = patchEntity(fetched.getId().toString(), fetched);

    assertTrue(patched.getVersion() > versionBefore);

    SearchIndex verified = getEntityWithFields(patched.getId().toString(), "tags,fields");
    List<TagLabel> fieldTags = verified.getFields().get(0).getTags();
    assertNotNull(fieldTags);
    assertFalse(fieldTags.isEmpty());
    assertTrue(fieldTags.stream().anyMatch(t -> t.getTagFQN().equals(piiTag.getTagFQN())));
  }

  // ===================================================================
  // FIELD DESCRIPTION CARRY-FORWARD ON dataType CHANGE (re-ingestion)
  // ===================================================================
  // Reproduces the production re-ingestion scenario: an ElasticSearch/OpenSearch
  // connector always supplies description=null from the live index mapping, and
  // when a field's dataType changes between two ingestion runs the field is
  // routed through the deleted+added carry-forward branch in
  // SearchIndexRepository.SearchIndexUpdater.updateSearchIndexFields. The user-
  // curated description on the old (deleted) field must be carried forward onto
  // the new (added) field rather than dropped to null. See the carry-forward unit
  // test in openmetadata-service for the in-process pin.
  @Test
  void put_searchIndexFieldDescriptionCarriedForwardOnDataTypeChange_200(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);
    String userDescription = "User-curated document title";

    // 1. First ingestion: field "title" with dataType=TEXT and a user-curated description.
    CreateSearchIndex firstRequest = new CreateSearchIndex();
    firstRequest.setName(ns.prefix("searchindex_datatype_change"));
    firstRequest.setService(service.getFullyQualifiedName());
    firstRequest.setFields(
        Arrays.asList(
            new SearchIndexField()
                .withName("title")
                .withDataType(SearchIndexDataType.TEXT)
                .withDescription(userDescription),
            new SearchIndexField().withName("body").withDataType(SearchIndexDataType.TEXT)));

    SearchIndex created = createEntity(firstRequest);
    SearchIndex fetched = getEntityWithFields(created.getId().toString(), "tags,fields");
    assertEquals(userDescription, fetched.getFields().get(0).getDescription());

    // 2. Simulated re-ingestion after a mapping change: "title" is now KEYWORD and, as the
    //    ES/OS parser emits, description is null (the live mapping has no description property).
    //    We send the full updated entity through the PUT (update) path — the same path the
    //    connector uses — so the field is routed through the deleted+added carry-forward branch.
    SearchIndex update = new SearchIndex();
    update.setId(fetched.getId());
    update.setName(fetched.getName());
    update.setService(fetched.getService());
    update.setUpdatedBy("admin");
    searchindexFieldsForReingest(update);
    SearchIndex reUpdated = patchEntity(fetched.getId().toString(), update);

    // 3. The re-added (KEYWORD) field must carry forward the user-curated description.
    SearchIndex verified = getEntityWithFields(reUpdated.getId().toString(), "tags,fields");
    SearchIndexField titleField =
        verified.getFields().stream()
            .filter(f -> "title".equals(f.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("title field missing after re-ingestion"));
    assertEquals(
        SearchIndexDataType.KEYWORD,
        titleField.getDataType(),
        "The re-added field must have the new dataType after re-ingestion");
    assertEquals(
        userDescription,
        titleField.getDescription(),
        "User-curated description must be carried forward from the deleted (old-datatype) "
            + "field onto the added (new-datatype) field after re-ingestion — it must NOT be "
            + "lost");
  }

  // ===================================================================
  // FIELD TAG CARRY-FORWARD ON dataType CHANGE (re-ingestion)
  // ===================================================================
  // Mirrors put_searchIndexFieldDescriptionCarriedForwardOnDataTypeChange_200 for the
  // tag branch of the same carry-forward block in
  // SearchIndexRepository.SearchIndexUpdater.updateSearchIndexFields. When a field's
  // dataType changes between two ingestion runs the field is routed through the
  // deleted+added path (EntityUtil.searchIndexFieldMatch matches on name AND dataType).
  // The re-added (new-datatype) field must carry forward the user-applied tags from the
  // deleted (old-datatype) field when the re-ingested field supplies no tags of its own —
  // otherwise deleteTagsByTarget drops the tag_usage rows and applyTags re-applies only
  // the (empty) re-ingested tags, silently losing user-applied tags. See the matching unit
  // test carryForwardPreservesUserTagsWhenDataTypeChanges in openmetadata-service.
  @Test
  void put_searchIndexFieldTagsCarriedForwardOnDataTypeChange_200(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);
    SharedEntities shared = SharedEntities.get();
    TagLabel userTag = shared.PII_SENSITIVE_TAG_LABEL;

    // 1. First ingestion: field "title" with dataType=TEXT and no tags.
    CreateSearchIndex firstRequest = new CreateSearchIndex();
    firstRequest.setName(ns.prefix("searchindex_tag_carryforward"));
    firstRequest.setService(service.getFullyQualifiedName());
    firstRequest.setFields(
        Arrays.asList(
            new SearchIndexField().withName("title").withDataType(SearchIndexDataType.TEXT),
            new SearchIndexField().withName("body").withDataType(SearchIndexDataType.TEXT)));

    SearchIndex created = createEntity(firstRequest);
    SearchIndex fetched = getEntityWithFields(created.getId().toString(), "tags,fields");

    // 2. User applies a MANUAL tag to the "title" field via the patch path.
    fetched.getFields().get(0).setTags(new ArrayList<>(List.of(userTag)));
    SearchIndex tagged = patchEntity(fetched.getId().toString(), fetched);
    SearchIndex verifiedTag = getEntityWithFields(tagged.getId().toString(), "tags,fields");
    List<TagLabel> fieldTagsBefore = verifiedTag.getFields().get(0).getTags();
    assertNotNull(fieldTagsBefore);
    assertFalse(fieldTagsBefore.isEmpty());
    assertTrue(fieldTagsBefore.stream().anyMatch(t -> t.getTagFQN().equals(userTag.getTagFQN())));

    // 3. Simulated re-ingestion after a mapping change: "title" is now KEYWORD and, as the
    //    ES/OS parser emits, carries no tags. The field is routed through the deleted+added
    //    carry-forward branch.
    SearchIndex update = new SearchIndex();
    update.setId(verifiedTag.getId());
    update.setName(verifiedTag.getName());
    update.setService(verifiedTag.getService());
    update.setUpdatedBy("admin");
    searchindexFieldsForReingest(update);
    SearchIndex reUpdated = patchEntity(verifiedTag.getId().toString(), update);

    // 4. The re-added (KEYWORD) field must carry forward the user-applied tag.
    SearchIndex verified = getEntityWithFields(reUpdated.getId().toString(), "tags,fields");
    SearchIndexField titleField =
        verified.getFields().stream()
            .filter(f -> "title".equals(f.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("title field missing after re-ingestion"));
    assertEquals(
        SearchIndexDataType.KEYWORD,
        titleField.getDataType(),
        "The re-added field must have the new dataType after re-ingestion");
    List<TagLabel> fieldTagsAfter = titleField.getTags();
    assertNotNull(fieldTagsAfter, "User-applied tags must be carried forward, not dropped to null");
    assertFalse(fieldTagsAfter.isEmpty(), "User-applied tags must survive the dataType change");
    assertTrue(
        fieldTagsAfter.stream().anyMatch(t -> t.getTagFQN().equals(userTag.getTagFQN())),
        "User-applied tag must be carried forward from the deleted (old-datatype) field onto "
            + "the added (new-datatype) field after re-ingestion — it must NOT be lost");
  }

  // Non-regression for the tag carry-forward: when the re-added field already carries its
  // own (connector-supplied) tag, the deleted field's user tags must NOT overwrite it.
  @Test
  void put_searchIndexFieldTagsNotOverwrittenByCarryForwardOnDataTypeChange_200(TestNamespace ns) {
    SearchService service = SearchServiceTestFactory.createElasticSearch(ns);
    SharedEntities shared = SharedEntities.get();
    TagLabel userTag = shared.PII_SENSITIVE_TAG_LABEL;
    TagLabel incomingTag = shared.PERSONAL_DATA_TAG_LABEL;

    // 1. First ingestion: field "title" with dataType=TEXT and a user-applied tag.
    CreateSearchIndex firstRequest = new CreateSearchIndex();
    firstRequest.setName(ns.prefix("searchindex_tag_no_overwrite"));
    firstRequest.setService(service.getFullyQualifiedName());
    firstRequest.setFields(
        Arrays.asList(
            new SearchIndexField()
                .withName("title")
                .withDataType(SearchIndexDataType.TEXT)
                .withTags(new ArrayList<>(List.of(userTag))),
            new SearchIndexField().withName("body").withDataType(SearchIndexDataType.TEXT)));

    SearchIndex created = createEntity(firstRequest);
    SearchIndex fetched = getEntityWithFields(created.getId().toString(), "tags,fields");
    List<TagLabel> tagsBefore = fetched.getFields().get(0).getTags();
    assertNotNull(tagsBefore);
    assertTrue(tagsBefore.stream().anyMatch(t -> t.getTagFQN().equals(userTag.getTagFQN())));

    // 2. Re-ingestion: "title" is now KEYWORD and carries its own (connector-supplied) tag.
    SearchIndex update = new SearchIndex();
    update.setId(fetched.getId());
    update.setName(fetched.getName());
    update.setService(fetched.getService());
    update.setUpdatedBy("admin");
    update.setFields(
        Arrays.asList(
            new SearchIndexField()
                .withName("title")
                .withDataType(SearchIndexDataType.KEYWORD)
                .withTags(new ArrayList<>(List.of(incomingTag))),
            new SearchIndexField().withName("body").withDataType(SearchIndexDataType.TEXT)));
    SearchIndex reUpdated = patchEntity(fetched.getId().toString(), update);

    // 3. The re-added field must keep the incoming tag, NOT the deleted field's user tag.
    SearchIndex verified = getEntityWithFields(reUpdated.getId().toString(), "tags,fields");
    SearchIndexField titleField =
        verified.getFields().stream()
            .filter(f -> "title".equals(f.getName()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("title field missing after re-ingestion"));
    assertEquals(SearchIndexDataType.KEYWORD, titleField.getDataType());
    List<TagLabel> fieldTags = titleField.getTags();
    assertNotNull(fieldTags);
    assertTrue(
        fieldTags.stream().anyMatch(t -> t.getTagFQN().equals(incomingTag.getTagFQN())),
        "The incoming (connector-supplied) tag must be preserved on the re-added field");
    assertFalse(
        fieldTags.stream().anyMatch(t -> t.getTagFQN().equals(userTag.getTagFQN())),
        "The deleted field's user tag must NOT overwrite the incoming tag on the re-added field");
  }

  @ParameterizedTest
  @EnumSource(SampleTagLocation.class)
  void get_sampleData_appliesPersistedTagsAndPreservesStoredMessages(
      SampleTagLocation location, TestNamespace ns) {
    User owner = UserTestFactory.createUser(ns, "sample_owner");
    User reader = UserTestFactory.createUser(ns, "sample_reader");
    SearchIndex index = createSampleIndex(ns, location, owner.getEntityReference());
    assertSampleTagPlacement(index, location);
    putSampleData(index);

    List<String> expected =
        location == SampleTagLocation.NON_SENSITIVE
            ? SAMPLE_MESSAGES
            : List.of(PIIMasker.MASKED_VALUE);
    assertSampleMessages(userClient(reader), index, expected);
    assertSampleMessages(userClient(reader), index, expected);
    assertSampleMessages(userClient(owner), index, SAMPLE_MESSAGES);
    assertSampleMessages(SdkClients.adminClient(), index, SAMPLE_MESSAGES);
  }

  @Test
  void get_sampleData_retainsOriginalsForBotAndTeamOwner(TestNamespace ns) {
    User teamMember = UserTestFactory.createUser(ns, "sample_team_member");
    Team team =
        ns.trackRoot(
            Entity.TEAM,
            SdkClients.adminClient()
                .teams()
                .create(
                    new CreateTeam()
                        .withName(ns.shortPrefix("sample_team"))
                        .withTeamType(CreateTeam.TeamType.GROUP)
                        .withUsers(List.of(teamMember.getId()))));
    SearchIndex index =
        createSampleIndex(ns, SampleTagLocation.DEEP_FIELD, team.getEntityReference());
    assertSampleTagPlacement(index, SampleTagLocation.DEEP_FIELD);
    SearchIndex ownedIndex = getEntityWithFields(index.getId().toString(), "owners");
    assertTrue(
        ownedIndex.getOwners().stream().anyMatch(owner -> owner.getId().equals(team.getId())));
    putSampleData(index);

    assertSampleMessages(userClient(teamMember), index, SAMPLE_MESSAGES);
    assertSampleMessages(SdkClients.botClient(), index, SAMPLE_MESSAGES);
  }

  @Test
  void get_sampleData_deniesExplicitlyDeniedReadersIncludingOwners(TestNamespace ns) {
    User denied = createSampleDeniedUser(ns);
    SearchIndex index =
        createSampleIndex(ns, SampleTagLocation.DEEP_FIELD, denied.getEntityReference());
    putSampleData(index);
    assertSampleDataDenied(userClient(denied), index);

    SearchIndex fetched = getEntityWithFields(index.getId().toString(), "owners");
    fetched.setOwners(List.of());
    patchEntity(index.getId().toString(), fetched);
    assertTrue(getEntityWithFields(index.getId().toString(), "owners").getOwners().isEmpty());
    assertSampleDataDenied(userClient(denied), index);
    assertSampleMessages(SdkClients.adminClient(), index, SAMPLE_MESSAGES);
  }

  @Test
  void get_sampleData_withoutStoredSampleDoesNotInventMaskedMessages(TestNamespace ns) {
    SearchIndex index = createSampleIndex(ns, SampleTagLocation.DEEP_FIELD, null);
    User reader = UserTestFactory.createUser(ns, "empty_sample_reader");

    assertNull(getSampleData(userClient(reader), index).getSampleData());
  }

  private SearchIndex createSampleIndex(
      TestNamespace ns, SampleTagLocation location, EntityReference owner) {
    CreateSearchIndex request = createRequest(ns.shortPrefix("sample_" + location.name()), ns);
    SearchIndexField email = sampleField("email", SearchIndexDataType.KEYWORD);
    SearchIndexField details =
        sampleField("details", SearchIndexDataType.OBJECT).withChildren(List.of(email));
    SearchIndexField contact =
        sampleField("contact", SearchIndexDataType.OBJECT)
            .withChildren(List.of(sampleField("city", SearchIndexDataType.KEYWORD), details));
    SearchIndexField payload =
        sampleField("payload", SearchIndexDataType.OBJECT).withChildren(List.of(contact));
    SearchIndexField publicId = sampleField("publicId", SearchIndexDataType.KEYWORD);
    request.setFields(List.of(publicId, payload));
    if (owner != null) {
      request.setOwners(List.of(owner));
    }
    TagLabel sensitive =
        new TagLabel()
            .withTagFQN(PIIMasker.SENSITIVE_PII_TAG)
            .withSource(TagLabel.TagSource.CLASSIFICATION);
    switch (location) {
      case ENTITY -> request.setTags(List.of(sensitive));
      case FIELD -> publicId.setTags(List.of(sensitive));
      case DEEP_FIELD -> email.setTags(List.of(sensitive));
      case NON_SENSITIVE -> email.setTags(
          List.of(
              new TagLabel()
                  .withTagFQN("PII.NonSensitive")
                  .withSource(TagLabel.TagSource.CLASSIFICATION)));
    }
    return createEntity(request);
  }

  private void assertSampleTagPlacement(SearchIndex index, SampleTagLocation location) {
    SearchIndex persisted = getEntityWithFields(index.getId().toString(), "fields,tags");
    SearchIndexField direct = persisted.getFields().getFirst();
    SearchIndexField leaf =
        persisted
            .getFields()
            .get(1)
            .getChildren()
            .getFirst()
            .getChildren()
            .get(1)
            .getChildren()
            .getFirst();
    List<TagLabel> tags =
        switch (location) {
          case ENTITY -> persisted.getTags();
          case FIELD -> direct.getTags();
          case DEEP_FIELD, NON_SENSITIVE -> leaf.getTags();
        };
    String expectedTag =
        location == SampleTagLocation.NON_SENSITIVE
            ? "PII.NonSensitive"
            : PIIMasker.SENSITIVE_PII_TAG;
    assertTrue(tags.stream().anyMatch(tag -> expectedTag.equals(tag.getTagFQN())));
    if (location != SampleTagLocation.ENTITY) {
      assertTrue(persisted.getTags().isEmpty(), "Field tags must not become entity tags");
    }
  }

  private static SearchIndexField sampleField(String name, SearchIndexDataType dataType) {
    return new SearchIndexField().withName(name).withDataType(dataType);
  }

  private static OpenMetadataClient userClient(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static SearchIndex getSampleData(OpenMetadataClient client, SearchIndex index) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/searchIndexes/" + index.getId() + "/sampleData",
            null,
            SearchIndex.class);
  }

  private static void putSampleData(SearchIndex index) {
    SearchIndex response =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/searchIndexes/" + index.getId() + "/sampleData",
                new SearchIndexSampleData().withMessages(SAMPLE_MESSAGES),
                SearchIndex.class);
    assertEquals(SAMPLE_MESSAGES, response.getSampleData().getMessages());
  }

  private static void assertSampleMessages(
      OpenMetadataClient client, SearchIndex index, List<String> expected) {
    assertEquals(expected, getSampleData(client, index).getSampleData().getMessages());
  }

  private static void assertSampleDataDenied(OpenMetadataClient client, SearchIndex index) {
    OpenMetadataException denied =
        assertThrows(OpenMetadataException.class, () -> getSampleData(client, index));
    assertEquals(403, denied.getStatusCode());
    assertFalse(denied.toString().contains("SAMPLE_SECRET_A"));
    assertFalse(denied.toString().contains("SAMPLE_SECRET_B"));
  }

  private static User createSampleDeniedUser(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.shortPrefix("sample_deny_policy"))
                        .withRules(
                            List.of(
                                new Rule()
                                    .withName("denySampleData")
                                    .withResources(List.of(Entity.SEARCH_INDEX))
                                    .withOperations(List.of(MetadataOperation.VIEW_SAMPLE_DATA))
                                    .withEffect(Rule.Effect.DENY)))));
    Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.shortPrefix("sample_deny_role"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    return ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(ns.shortPrefix("sample_denied"))
                    .withEmail(ns.shortPrefix("sample_denied") + "@test.om.org")
                    .withRoles(List.of(role.getId()))));
  }

  private void searchindexFieldsForReingest(SearchIndex update) {
    // Mirror what the ES/OS parser emits on re-ingest after the index is recreated with a
    // different mapping for "title" (TEXT -> KEYWORD): description is None for every field.
    update.setFields(
        Arrays.asList(
            new SearchIndexField().withName("title").withDataType(SearchIndexDataType.KEYWORD),
            new SearchIndexField().withName("body").withDataType(SearchIndexDataType.TEXT)));
  }

  // ===================================================================
  // BULK API SUPPORT
  // ===================================================================

  @Override
  protected BulkOperationResult executeBulkCreate(List<CreateSearchIndex> createRequests) {
    return SdkClients.adminClient().searchIndexes().bulkCreateOrUpdate(createRequests);
  }

  @Override
  protected BulkOperationResult executeBulkCreateAsync(List<CreateSearchIndex> createRequests) {
    return SdkClients.adminClient().searchIndexes().bulkCreateOrUpdateAsync(createRequests);
  }

  @Override
  protected CreateSearchIndex createInvalidRequestForBulk(TestNamespace ns) {
    CreateSearchIndex request = new CreateSearchIndex();
    request.setName(ns.prefix("invalid_search_index"));
    return request;
  }

  @Test
  void patch_rejectedRenameKeepsFieldFqns(TestNamespace ns) {
    SearchIndex created = createEntity(createMinimalRequest(ns));
    SearchIndex patch = getEntity(created.getId().toString());
    patch.setName(created.getName() + "_renamed");

    SearchIndex updated = patchEntity(created.getId().toString(), patch);

    String fqn = created.getFullyQualifiedName();
    List<String> fieldFqns =
        updated.getFields().stream().map(SearchIndexField::getFullyQualifiedName).toList();
    assertEquals(fqn, updated.getFullyQualifiedName());
    assertFalse(fieldFqns.isEmpty());
    assertTrue(fieldFqns.stream().allMatch(f -> f.startsWith(fqn + ".")), fieldFqns::toString);
  }
}
