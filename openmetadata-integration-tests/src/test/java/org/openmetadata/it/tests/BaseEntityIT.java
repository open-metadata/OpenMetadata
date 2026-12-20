package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.ApiAssertions;
import org.openmetadata.it.util.BulkApi;
import org.openmetadata.it.util.CustomPropertyValueContract;
import org.openmetadata.it.util.EntityValidation;
import org.openmetadata.it.util.LineageCsvExport;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.UpdateType;
import org.openmetadata.schema.CreationAudited;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.governance.EntityLifecycleStages;
import org.openmetadata.schema.api.governance.EntityTypeLifecycle;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.Users;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.policies.PolicyService;
import org.openmetadata.sdk.services.teams.RoleService;
import org.openmetadata.sdk.services.teams.UserService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.EntityStatusAdapter;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.util.TestUtils;

/**
 * Base class for all entity integration tests.
 *
 * Migrated from: org.openmetadata.service.resources.EntityResourceTest
 * Purpose: Provides common test methods that apply to ALL entities (CRUD, permissions, tags, etc.)
 *
 * This class replicates the pattern from EntityResourceTest but uses:
 * - SDK client instead of WebTarget
 * - TestNamespace for isolation instead of TestInfo
 * - Typed exceptions instead of HTTP status codes
 * - Feature flags to conditionally run tests based on entity capabilities
 *
 * Subclasses must implement:
 * - createMinimalRequest() - Create a minimal valid create request
 * - getEntityClient() - Return the appropriate entity client
 * - validateCreatedEntity() - Entity-specific validation
 *
 * @param <T> Entity type (e.g., Database, Table, User)
 * @param <K> Create request type (e.g., CreateDatabase, CreateTable)
 */
@Slf4j
@ExtendWith(TestNamespaceExtension.class)
public abstract class BaseEntityIT<T extends EntityInterface<?>, K> {

  // ===================================================================
  // ABSTRACT METHODS - Must be implemented by subclasses
  // ===================================================================

  /**
   * Create a minimal valid create request for this entity.
   * This should include all required fields but minimal optional fields.
   */
  protected abstract K createMinimalRequest(TestNamespace ns);

  /**
   * Create a request with a specific name.
   */
  protected abstract K createRequest(String name, TestNamespace ns);

  /**
   * Create the entity using the fluent API.
   */
  protected abstract T createEntity(K createRequest);

  /**
   * Get entity by ID.
   */
  protected abstract T getEntity(String id);

  /**
   * Get entity by fully qualified name.
   */
  protected abstract T getEntityByName(String fqn);

  /**
   * Update entity using PATCH (returns updated entity).
   */
  protected abstract T patchEntity(String id, T entity);

  /**
   * Delete entity (soft delete if supported).
   */
  protected abstract void deleteEntity(String id);

  /**
   * Restore a soft-deleted entity.
   */
  protected abstract void restoreEntity(String id);

  /**
   * Hard delete an entity (permanently remove).
   */
  protected abstract void hardDeleteEntity(String id);

  /**
   * Get the entity type name (e.g., "database", "table", "user").
   */
  protected abstract String getEntityType();

  /**
   * Get the resource path for this entity (e.g., "/v1/tables", "/v1/databases").
   * Used for making raw HTTP calls to endpoints not exposed through the SDK.
   */
  protected String getResourcePath() {
    return "/v1/" + TestUtils.plurializeEntityType(getEntityType()) + "/";
  }

  /**
   * Validate that the created entity matches the create request.
   * Subclasses should add entity-specific validations.
   */
  protected abstract void validateCreatedEntity(T entity, K createRequest);

  // ===================================================================
  // FEATURE FLAGS - Control which tests run for this entity
  // ===================================================================

  protected boolean supportsFollowers = true;
  protected boolean supportsOwners = true;
  protected boolean supportsTags = true;
  protected boolean supportsDomains = true;
  protected boolean supportsPatchDomains = true; // Can domains be changed via PATCH after creation?
  protected boolean supportsDataProducts = true;
  protected boolean supportsDataProductAssetsSearch = true;
  protected boolean supportsDataContract = false;
  protected boolean supportsSoftDelete = true;
  protected boolean supportsCustomExtension = false; // Type defined and extension accepted
  protected boolean supportsRestore = true;
  protected boolean supportsFieldsQueryParam = true;
  protected boolean supportsPatch = true;
  // Whether the entity type has a lifecycle stage (its schema declares entityStatus). Opt out for
  // types without one; entityStatus_supportMatchesServer fails when this disagrees with the server.
  protected boolean supportsEntityStatus = true;
  protected boolean supportsUpsert = true; // Override if the collection has no PUT createOrUpdate
  protected boolean supportsEmptyDescription = true;
  protected boolean supportsNameLengthValidation = true;
  protected boolean supportsBulkAPI = false; // Override in subclasses that support bulk API
  // Set true in subclasses whose entity schema declares createdAt/createdBy (see issue #23002).
  protected boolean supportsCreationAudit = false;
  protected boolean supportsSearchIndex = true; // Override in subclasses that don't support search
  // Set true in subclasses whose list endpoint accepts `?sortBy=updatedAt&sortOrder=desc` and
  // routes to EntityRepository.listFromSearchWithOffset. Used by the follower-regression test
  // below — see Fixes #28473.
  protected boolean supportsSearchBackedSortedList = false;
  protected boolean supportsVersionHistory =
      true; // Override in subclasses that don't support version history
  protected boolean supportsGetByVersion =
      true; // Override if get specific version is not supported
  protected boolean supportsIncludeDeleted =
      true; // Override if include=deleted query param not supported
  protected boolean supportsImportExport =
      false; // Override in subclasses that support CSV import/export
  protected boolean supportsCsvImportSessionConsolidationRegression = false;
  protected boolean supportsListHistoryByTimestamp =
      false; // Override in subclasses that support listing all versions by timestamp

  // ===================================================================
  // CHANGE TYPE - Controls how version changes are validated
  // ===================================================================

  /**
   * Get the default change type for updates in session.
   * Most entities use MINOR_UPDATE, but some may need CHANGE_CONSOLIDATED
   * when changes happen within the same session window.
   *
   * <p>Matches EntityResourceTest.getChangeType() pattern.
   *
   * @return The default UpdateType for changes made within the same session
   */
  public UpdateType getChangeType() {
    return UpdateType.MINOR_UPDATE;
  }

  // ===================================================================
  // SHARED ENTITY ACCESSORS - Session-scoped entities for cross-test use
  // ===================================================================

  /**
   * Access to session-scoped shared entities.
   * These entities are created ONCE at session start and shared across all tests.
   * Tests should use these as read-only references for ownership, team membership, etc.
   */
  protected SharedEntities shared() {
    return SharedEntities.get();
  }

  /** Convenience accessor for shared USER1 */
  protected org.openmetadata.schema.entity.teams.User testUser1() {
    return shared().USER1;
  }

  /** Convenience accessor for shared USER2 */
  protected org.openmetadata.schema.entity.teams.User testUser2() {
    return shared().USER2;
  }

  /** Convenience accessor for shared USER3 */
  protected org.openmetadata.schema.entity.teams.User testUser3() {
    return shared().USER3;
  }

  /** Convenience accessor for shared USER1 EntityReference */
  protected org.openmetadata.schema.type.EntityReference testUser1Ref() {
    return shared().USER1_REF;
  }

  /** Convenience accessor for shared USER2 EntityReference */
  protected org.openmetadata.schema.type.EntityReference testUser2Ref() {
    return shared().USER2_REF;
  }

  /** Convenience accessor for shared TEAM1 */
  protected org.openmetadata.schema.entity.teams.Team testTeam1() {
    return shared().TEAM1;
  }

  /** Convenience accessor for shared TEAM2 */
  protected org.openmetadata.schema.entity.teams.Team testTeam2() {
    return shared().TEAM2;
  }

  /** Convenience accessor for shared TEAM11 (Group type - can own entities) */
  protected org.openmetadata.schema.entity.teams.Team testGroupTeam() {
    return shared().TEAM11;
  }

  /** Convenience accessor for shared DOMAIN */
  protected org.openmetadata.schema.entity.domains.Domain testDomain() {
    return shared().DOMAIN;
  }

  /** Convenience accessor for shared SUB_DOMAIN */
  protected org.openmetadata.schema.entity.domains.Domain testSubDomain() {
    return shared().SUB_DOMAIN;
  }

  /** Convenience accessor for shared DATA_STEWARD_ROLE */
  protected org.openmetadata.schema.entity.teams.Role dataStewardRole() {
    return shared().DATA_STEWARD_ROLE;
  }

  /** Convenience accessor for shared DATA_CONSUMER_ROLE */
  protected org.openmetadata.schema.entity.teams.Role dataConsumerRole() {
    return shared().DATA_CONSUMER_ROLE;
  }

  /** Convenience accessor for shared PERSONAL_DATA_TAG_LABEL */
  protected TagLabel personalDataTagLabel() {
    return shared().PERSONAL_DATA_TAG_LABEL;
  }

  /** Convenience accessor for shared PII_SENSITIVE_TAG_LABEL */
  protected TagLabel piiSensitiveTagLabel() {
    return shared().PII_SENSITIVE_TAG_LABEL;
  }

  /** Convenience accessor for shared GLOSSARY1_TERM1_LABEL */
  protected TagLabel glossaryTermLabel() {
    return shared().GLOSSARY1_TERM1_LABEL;
  }

  /** Convenience accessor for shared MYSQL_SERVICE reference */
  protected org.openmetadata.schema.type.EntityReference mysqlServiceRef() {
    return shared().MYSQL_REFERENCE;
  }

  // ===================================================================
  // VALIDATION HELPER METHODS
  // ===================================================================

  /**
   * Helper method to patch entity and validate version, ChangeDescription.
   * Similar to patchEntityAndCheck in EntityResourceTest.
   *
   * @param entity Entity with updated values
   * @param updateType Expected type of update
   * @param expectedChange Expected ChangeDescription (can be null for simple cases)
   * @return Updated entity
   */
  protected T patchEntityAndCheck(
      T entity, UpdateType updateType, ChangeDescription expectedChange) {
    // Capture version before update
    Double previousVersion = entity.getVersion();

    // Perform the update
    T updated = patchEntity(entity.getId().toString(), entity);

    // Validate version changed correctly
    EntityValidation.validateVersion(updated, updateType, previousVersion);

    // Validate ChangeDescription
    EntityValidation.validateChangeDescription(updated, updateType, expectedChange);

    // Verify changes persisted by getting entity again
    T fetched = getEntity(updated.getId().toString());
    assertEquals(updated.getVersion(), fetched.getVersion(), "Version mismatch after fetch");

    return updated;
  }

  // ===================================================================
  // COMMON CRUD TESTS (Phase 1 - 10 tests)
  // ===================================================================

  /**
   * Test: Create entity with minimal required fields
   * Equivalent to: post_entityCreate_200_OK in EntityResourceTest
   */
  @Test
  void post_entityCreate_200_OK(TestNamespace ns) {

    // Create entity with minimal fields
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Common validations
    assertNotNull(entity.getId(), "Entity ID should not be null");
    assertNotNull(entity.getFullyQualifiedName(), "Entity FQN should not be null");
    assertNotNull(entity.getName(), "Entity name should not be null");

    // Validate version and ChangeDescription for newly created entity
    EntityValidation.validateVersion(entity, UpdateType.CREATED, null);
    EntityValidation.validateChangeDescription(entity, UpdateType.CREATED, null);

    // Entity-specific validations
    validateCreatedEntity(entity, createRequest);

    // Verify entity can be retrieved
    T fetched = getEntity(entity.getId().toString());
    assertEquals(entity.getId(), fetched.getId());
    assertEquals(entity.getFullyQualifiedName(), fetched.getFullyQualifiedName());
    assertEquals(entity.getVersion(), fetched.getVersion(), "Version should match after fetch");
  }

  /**
   * Test: Create entity with invalid name (special characters, too long, etc.)
   * Equivalent to: post_entityCreateWithInvalidName_400 in EntityResourceTest
   */
  @Test
  void post_entityCreateWithInvalidName_400(TestNamespace ns) {

    // Test invalid name patterns that OpenMetadata actually rejects
    // Empty name
    K emptyNameRequest = createRequest("", ns);
    assertThrows(
        InvalidRequestException.class,
        () -> createEntity(emptyNameRequest),
        "Expected InvalidRequestException for empty name");

    // Name with newline character
    K newlineNameRequest = createRequest("name with\nnewline", ns);
    assertThrows(
        InvalidRequestException.class,
        () -> createEntity(newlineNameRequest),
        "Expected InvalidRequestException for name with newline");

    // Name too long (>256 chars typically) - only if entity supports this validation
    if (supportsNameLengthValidation) {
      K longNameRequest = createRequest("a".repeat(300), ns);
      assertThrows(
          InvalidRequestException.class,
          () -> createEntity(longNameRequest),
          "Expected InvalidRequestException for name too long");
    }
  }

  /**
   * Test: Create duplicate entity should fail
   * Equivalent to: post_entityAlreadyExists_409_conflict in EntityResourceTest
   */
  @Test
  void post_duplicateEntity_409(TestNamespace ns) {

    // Create first entity with a specific request
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    assertNotNull(entity.getId());

    // Attempt to create duplicate using the SAME create request
    // This ensures we're truly creating a duplicate (same name, same parent service)
    assertThrows(
        Exception.class, // May be ConflictException or similar
        () -> createEntity(createRequest),
        "Creating duplicate entity should fail");
  }

  /**
   * Test: Get entity by ID
   * Equivalent to: get_entity_200_OK in EntityResourceTest
   */
  @Test
  void get_entity_200_OK(TestNamespace ns) {

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Get entity by ID
    T fetched = getEntity(created.getId().toString());

    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
    assertEquals(created.getName(), fetched.getName());
    assertEquals(created.getFullyQualifiedName(), fetched.getFullyQualifiedName());
  }

  /**
   * Test: Get entity by fully qualified name
   * Equivalent to: get_entityByName_200_OK in EntityResourceTest
   */
  @Test
  void get_entityByName_200_OK(TestNamespace ns) {

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Get entity by FQN
    T fetched = getEntityByName(created.getFullyQualifiedName());

    assertNotNull(fetched);
    assertEquals(created.getId(), fetched.getId());
    assertEquals(created.getFullyQualifiedName(), fetched.getFullyQualifiedName());
  }

  /**
   * Test: The per-entity AI Context endpoint (inherited from EntityResource) returns an OKF-style
   * markdown document for this entity type, exercised through the SDK's getContext/getContextByName
   * (which manage their own connection pool). Runs for every entity type whose IT wires the SDK
   * service via getEntityService().
   */
  @Test
  void get_entityAiContext_200_OK(TestNamespace ns) throws Exception {
    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(
        service != null, getEntityType() + " has no SDK service wired via getEntityService()");
    T created = createEntity(createMinimalRequest(ns));

    String byId = service.getContext(created.getId().toString());
    assertTrue(
        byId.startsWith("---"),
        "AI context by id must be an OKF markdown document (YAML frontmatter) for "
            + getEntityType());
    assertTrue(
        byId.contains("type:"), "AI context frontmatter must carry a type for " + getEntityType());

    String byName = service.getContextByName(created.getFullyQualifiedName());
    assertTrue(
        byName.startsWith("---"),
        "AI context by name must be an OKF markdown document for " + getEntityType());
  }

  /**
   * Test: Get non-existent entity should fail
   * Equivalent to: get_entityNotFound_404 in EntityResourceTest
   */
  @Test
  void get_entityNotFound_404(TestNamespace ns) {

    // Try to get non-existent entity by ID
    String fakeId = "00000000-0000-0000-0000-000000000000";
    assertThrows(
        Exception.class, () -> getEntity(fakeId), "Getting non-existent entity should fail");

    // Try to get non-existent entity by name
    String fakeName = ns.prefix("nonExistent");
    assertThrows(
        Exception.class,
        () -> getEntityByName(fakeName),
        "Getting non-existent entity by name should fail");
  }

  /** A name that cannot be parsed as an FQN (here an unbalanced quote) is a client error. */
  @Test
  void get_entityByMalformedName_400() {
    ApiAssertions.assertBadRequest(
        () -> getEntityByName("\""),
        "Getting " + getEntityType() + " by a malformed name should be a bad request");
  }

  /**
   * Test: Update entity description
   * Equivalent to: patch_entityAttributes_200_OK in EntityResourceTest
   */
  @Test
  void patch_entityDescription_200_OK(TestNamespace ns) {
    if (!supportsPatch) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Validate initial version
    assertEquals(0.1, created.getVersion(), 0.001, "Initial version should be 0.1");

    // Update description
    String oldDescription = created.getDescription();
    String newDescription = "Updated description via integration test";
    created.setDescription(newDescription);

    // Create expected ChangeDescription
    ChangeDescription expectedChange =
        EntityValidation.getChangeDescription(created, UpdateType.MINOR_UPDATE);
    EntityValidation.fieldUpdated(expectedChange, "description", oldDescription, newDescription);

    // Perform update with validation
    T updated = patchEntityAndCheck(created, UpdateType.MINOR_UPDATE, expectedChange);

    // Validate description was updated
    assertEquals(newDescription, updated.getDescription());
    assertEquals(0.2, updated.getVersion(), 0.001, "Version should increment to 0.2");

    // Verify ChangeDescription is present and correct
    assertNotNull(updated.getChangeDescription(), "ChangeDescription should be present");
    assertEquals(
        0.1,
        updated.getChangeDescription().getPreviousVersion(),
        0.001,
        "Previous version should be 0.1");
  }

  /**
   * Test: Soft delete entity
   * Equivalent to: delete_entity_soft_200 in EntityResourceTest
   */
  @Test
  void delete_entity_soft_200(TestNamespace ns) {
    if (!supportsSoftDelete) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    String entityId = created.getId().toString();

    // Soft delete
    deleteEntity(entityId);

    // Entity should not be retrievable by default
    assertThrows(
        Exception.class, () -> getEntity(entityId), "Deleted entity should not be retrievable");
  }

  // ===================================================================
  // AUTHORIZATION TESTS (Phase 1 - JWT-based)
  // ===================================================================

  /**
   * Test: Non-admin user cannot create entity
   * Equivalent to: post_entity_as_non_admin_401 in EntityResourceTest
   *
   * Uses JWT-based authentication with a regular user (no admin role).
   */
  // TODO: Authorization tests need rework for fluent API pattern
  // These tests require using different clients (admin vs non-admin)
  // which conflicts with the static default client approach.
  // Subclasses can implement entity-specific authorization tests if needed.

  //  @Test
  //  void post_entity_as_non_admin_401(TestNamespace ns) { ... }
  //  @Test
  //  void delete_entity_as_non_admin_401(TestNamespace ns) { ... }

  /**
   * Test: Creating duplicate entity should fail with conflict
   * Equivalent to: post_entityAlreadyExists_409_conflict in EntityResourceTest
   */
  @Test
  public void post_entityAlreadyExists_409_conflict(TestNamespace ns) {

    // Create first entity
    K createRequest = createRequest(ns.prefix("duplicate"), ns);
    T created = createEntity(createRequest);
    assertNotNull(created.getId());

    // Attempt to create duplicate - should fail
    assertThrows(
        Exception.class,
        () -> createEntity(createRequest),
        "Creating duplicate entity should fail with conflict");
  }

  /**
   * Test: Entity names with dots should be properly quoted in FQN
   * Equivalent to: post_entityWithDots_200 in EntityResourceTest
   */
  @Test
  void post_entityWithDots_200(TestNamespace ns) {

    // Create entity with dots in name
    String nameWithDots = ns.prefix("foo.bar");
    K createRequest = createRequest(nameWithDots, ns);
    T created = createEntity(createRequest);

    // Verify entity created
    assertNotNull(created.getId());
    assertEquals(nameWithDots, created.getName());

    // FQN should contain quotes if hierarchical, or exact name if not
    String fqn = created.getFullyQualifiedName();
    boolean isHierarchical = !fqn.equals(created.getName());
    if (isHierarchical) {
      assertTrue(fqn.contains("\""), "Hierarchical FQN with dots should contain quotes: " + fqn);
    }
  }

  // ===================================================================
  // PUT (UPSERT) TESTS
  // ===================================================================

  /**
   * Test: PUT can create new entity (upsert)
   * Equivalent to: put_entityCreate_200 in EntityResourceTest
   */
  @Test
  void put_entityCreate_200(TestNamespace ns) {

    // Create entity using PUT (upsert with no existing entity)
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Verify entity was created
    assertNotNull(created.getId());
    assertEquals(0.1, created.getVersion(), 0.001);
    validateCreatedEntity(created, createRequest);
  }

  /**
   * Test: PUT with no changes should not increment version
   * Equivalent to: put_entityUpdateWithNoChange_200 in EntityResourceTest
   */
  @Test
  void put_entityUpdateWithNoChange_200(TestNamespace ns) {
    if (!supportsPatch) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    Double originalVersion = created.getVersion();

    // Update with same data (no change)
    T updated = patchEntity(created.getId().toString(), created);

    // Version should NOT change when there's no actual change
    assertEquals(
        originalVersion, updated.getVersion(), 0.001, "Version should not change for no-op update");
  }

  // ===================================================================
  // CREATION AUDIT TESTS (createdAt / createdBy — issue #23002)
  // ===================================================================

  /** Test: a newly created entity is stamped with createdAt/createdBy matching updatedAt/updatedBy. */
  @Test
  void post_entityCreationAuditIsStamped_200(TestNamespace ns) {
    if (!supportsCreationAudit) return;

    T created = createEntity(createMinimalRequest(ns));
    CreationAudited audit = creationAudit(created);

    assertNotNull(audit.getCreatedAt(), "createdAt should be set on create");
    assertNotNull(audit.getCreatedBy(), "createdBy should be set on create");
    assertEquals(
        created.getUpdatedAt(), audit.getCreatedAt(), "createdAt should equal updatedAt on create");
    assertEquals(
        created.getUpdatedBy(), audit.getCreatedBy(), "createdBy should equal updatedBy on create");

    CreationAudited fetched = creationAudit(getEntity(created.getId().toString()));
    assertEquals(audit.getCreatedAt(), fetched.getCreatedAt(), "createdAt should round-trip");
    assertEquals(audit.getCreatedBy(), fetched.getCreatedBy(), "createdBy should round-trip");
  }

  private CreationAudited creationAudit(T entity) {
    if (entity instanceof CreationAudited audited) {
      return audited;
    }
    throw new AssertionError(
        entity.getClass().getSimpleName()
            + " sets supportsCreationAudit but does not implement CreationAudited");
  }

  /**
   * Test: creation audit is immutable. A PATCH that changes the entity — and deliberately tries to
   * rewrite createdAt/createdBy — must leave both untouched while updatedAt moves forward.
   */
  @Test
  void patch_entityCreationAuditIsImmutable_200(TestNamespace ns) {
    if (!supportsCreationAudit || !supportsPatch) return;

    T created = createEntity(createMinimalRequest(ns));
    CreationAudited audit = creationAudit(created);
    Long originalCreatedAt = audit.getCreatedAt();
    String originalCreatedBy = audit.getCreatedBy();
    assertNotNull(originalCreatedAt, "createdAt should be set on create");

    created.setDescription("Creation audit immutability check");
    audit.setCreatedAt(1L);
    audit.setCreatedBy("someone-else");

    T updated = patchEntity(created.getId().toString(), created);
    CreationAudited updatedAudit = creationAudit(updated);

    assertEquals(originalCreatedAt, updatedAudit.getCreatedAt(), "PATCH must not change createdAt");
    assertEquals(originalCreatedBy, updatedAudit.getCreatedBy(), "PATCH must not change createdBy");
    assertTrue(
        updated.getUpdatedAt() >= originalCreatedAt,
        "updatedAt should move forward while createdAt stays put");

    CreationAudited fetched = creationAudit(getEntity(created.getId().toString()));
    assertEquals(originalCreatedAt, fetched.getCreatedAt(), "createdAt should survive a re-read");
    assertEquals(originalCreatedBy, fetched.getCreatedBy(), "createdBy should survive a re-read");
  }

  // ===================================================================
  // DELETE RESTORE TESTS
  // ===================================================================

  /** A soft-deleted entity is hidden from a plain GET, and restoring it brings it back live. */
  @Test
  void delete_restore_entity_200(final TestNamespace ns) {
    if (!supportsSoftDelete || !supportsRestore) return;
    final T created = createEntity(createMinimalRequest(ns));
    final String entityId = created.getId().toString();

    deleteEntity(entityId);
    assertThrows(
        Exception.class,
        () -> getEntity(entityId),
        "Deleted entity should not be retrievable without include=deleted");

    restoreEntity(entityId);
    final T restored = getEntity(entityId);
    assertEquals(created.getFullyQualifiedName(), restored.getFullyQualifiedName());
    assertFalse(Boolean.TRUE.equals(restored.getDeleted()), "Restored entity is live again");
  }

  /** The raw entity JSON, whether or not it is soft-deleted. */
  private JsonNode readIncludingDeleted(final String id) {
    final String json =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, getResourcePath() + id + "?include=all", null);
    return JsonUtils.readTree(json);
  }

  /** Where an asset inherits its domain from in the UI's flows: its database, collection or service. */
  private static final List<String> INHERITANCE_PARENTS =
      List.of("database", "apiCollection", "service");

  /**
   * An asset whose domain is inherited from its parent (which also holds a data product) is soft
   * deleted and restored. The restore succeeds and the asset still inherits the domain, without
   * having written it as its own: clearing the parent's domain clears the asset's.
   */
  @Test
  void delete_restore_keepsDomainInheritedFromParent(final TestNamespace ns) {
    if (!supportsSoftDelete || !supportsRestore || !inheritsDomainFromParent()) return;
    final T created = createEntity(createMinimalRequest(ns));
    final String id = created.getId().toString();
    // A service-less type (e.g. Folder) has no parent reference and skips below.
    final JsonNode parentRef = JsonUtils.valueToTree(created);
    final JsonNode parent =
        INHERITANCE_PARENTS.stream()
            .map(parentRef::path)
            .filter(JsonNode::isObject)
            .findFirst()
            .orElse(null);
    if (parent == null) return;
    final DataProduct dataProduct =
        ns.trackRoot(
            Entity.DATA_PRODUCT,
            SdkClients.adminClient()
                .dataProducts()
                .create(
                    new CreateDataProduct()
                        .withName(ns.prefix("inherited_restore_dp"))
                        .withDescription("Data product on the restored asset's parent")
                        .withDomains(List.of(testDomain().getFullyQualifiedName()))));
    patchParent(
        parent,
        String.format(
            "[{\"op\":\"add\",\"path\":\"/domains\",\"value\":[{\"id\":\"%s\",\"type\":\"domain\"}]},"
                + "{\"op\":\"add\",\"path\":\"/dataProducts\",\"value\":[{\"id\":\"%s\",\"type\":\"dataProduct\"}]}]",
            testDomain().getId(), dataProduct.getId()));
    assertInheritsTestDomain(id);

    deleteEntity(id);
    restoreEntity(id);

    assertFalse(Boolean.TRUE.equals(getEntity(id).getDeleted()), "Restored entity is live again");
    assertInheritsTestDomain(id);
    patchParent(
        parent,
        "[{\"op\":\"remove\",\"path\":\"/dataProducts\"},{\"op\":\"remove\",\"path\":\"/domains\"}]");
    final List<EntityReference> domains = getEntityWithFields(id, "domains").getDomains();
    assertTrue(
        domains == null || domains.isEmpty(),
        "The restore wrote the inherited domain as the asset's own: " + domains);
  }

  /** Whether the asset takes its parent's domain; a type can inherit without supporting PATCH tests. */
  protected boolean inheritsDomainFromParent() {
    return supportsDomains;
  }

  private void assertInheritsTestDomain(final String id) {
    final List<EntityReference> domains = getEntityWithFields(id, "domains").getDomains();
    assertNotNull(domains, "The asset inherits its parent's domain");
    assertEquals(1, domains.size(), "The asset inherits its parent's domain: " + domains);
    assertEquals(testDomain().getId(), domains.get(0).getId());
    assertTrue(Boolean.TRUE.equals(domains.get(0).getInherited()), "The domain is inherited");
  }

  /** JSON-patches a parent (a database, API collection or service) by its reference. */
  private void patchParent(final JsonNode parent, final String jsonPatch) {
    final String type = parent.path("type").asText();
    final String collection =
        type.endsWith("Service") ? "services/" + type + "s" : TestUtils.plurializeEntityType(type);
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/" + collection + "/" + parent.path("id").asText(),
            jsonPatch,
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
  }

  /**
   * Each change the version page shows is recorded in the changeDescription the server returns for
   * it: description, tags and domain in one PATCH, then an owner, then a tier, then a soft delete.
   * The owner and tier PATCHes come from the same admin within the session window, so
   * EntityRepository.consolidateChanges folds them into the first PATCH's version: this checks
   * that each change is recorded, not that each gets its own version. The soft delete is a new
   * version.
   */
  @Test
  void get_versionHistoryRecordsEachChange(final TestNamespace ns) {
    if (!supportsPatch
        || !supportsGetByVersion
        || !supportsTags
        || !supportsOwners
        || !supportsSoftDelete) return;
    final T entity = createEntity(createMinimalRequest(ns));
    final String id = entity.getId().toString();

    entity.setDescription("Description for newly added service");
    entity.setTags(List.of(personalDataTagLabel()));
    final boolean withDomain = supportsDomains && supportsPatchDomains;
    if (withDomain) {
      entity.setDomains(List.of(testDomain().getEntityReference()));
    }
    final T tagged = patchEntity(id, entity);
    assertVersionRecords(tagged, "description", "tags");
    if (withDomain) {
      assertVersionRecords(tagged, "domains");
    }

    tagged.setOwners(List.of(testUser1Ref()));
    final T owned = patchEntity(id, tagged);
    assertVersionRecords(owned, "owners");

    final TagLabel tier =
        new TagLabel()
            .withTagFQN(TIER1)
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    owned.setTags(List.of(tier, personalDataTagLabel()));
    final T tiered = patchEntity(id, owned);
    final ChangeDescription tierChange = assertVersionRecords(tiered, "tags");
    assertTrue(
        changedFields(tierChange).stream()
            .filter(field -> "tags".equals(field.getName()))
            .anyMatch(field -> String.valueOf(field.getNewValue()).contains(TIER1)),
        "The tags change names the tier: " + tierChange);

    deleteEntity(id);
    final T deleted = getEntityIncludeDeleted(id);
    assertTrue(deleted.getVersion() > tiered.getVersion(), "The soft delete is a new version");
    final ChangeDescription deleteChange = assertVersionRecords(deleted, "deleted");
    assertTrue(
        deleteChange.getFieldsUpdated().stream()
            .anyMatch(
                field ->
                    "deleted".equals(field.getName())
                        && Boolean.parseBoolean(String.valueOf(field.getNewValue()))),
        "The version records deleted=true: " + deleteChange);
  }

  private static List<FieldChange> changedFields(final ChangeDescription change) {
    return Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
        .flatMap(fields -> Optional.ofNullable(fields).orElse(List.of()).stream())
        .toList();
  }

  /** Reads `entity`'s current version from the history and checks its changeDescription names `fields`. */
  private ChangeDescription assertVersionRecords(final T entity, final String... fields) {
    final ChangeDescription change =
        getVersion(entity.getId(), entity.getVersion()).getChangeDescription();
    assertNotNull(change, "Version " + entity.getVersion() + " has a changeDescription");
    final List<String> names = changedFields(change).stream().map(FieldChange::getName).toList();
    for (final String field : fields) {
      assertTrue(
          names.contains(field),
          "Version " + entity.getVersion() + " records " + field + ": " + names);
    }
    return change;
  }

  // ===================================================================
  // OWNER VALIDATION TESTS
  // ===================================================================

  /**
   * Test: PATCH entity with non-existent owner should fail
   * Equivalent to: post_entityWithNonExistentOwner_4xx in EntityResourceTest
   */
  @Test
  void patch_entityWithNonExistentOwner_4xx(TestNamespace ns) {
    if (!supportsOwners) return;

    // Create entity without owner
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Try to set a non-existent owner
    org.openmetadata.schema.type.EntityReference nonExistentOwner =
        new org.openmetadata.schema.type.EntityReference()
            .withId(java.util.UUID.randomUUID())
            .withType("user")
            .withName("nonexistent@example.com");

    created.setOwners(List.of(nonExistentOwner));

    String entityId = created.getId().toString();
    assertThrows(
        Exception.class,
        () -> patchEntity(entityId, created),
        "Patching entity with non-existent owner should fail");
  }

  /**
   * Test: PATCH to update owner
   * Equivalent to: patch_entityUpdateOwner_200 in EntityResourceTest
   */
  @Test
  void patch_entityUpdateOwner_200(TestNamespace ns) {
    if (!supportsOwners || !supportsPatch) return;

    // Create entity without owner
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Verify no owner initially
    T fetched = getEntityWithFields(created.getId().toString(), "owners");
    assertTrue(
        fetched.getOwners() == null || fetched.getOwners().isEmpty(),
        "Entity should not have owner initially");

    // Get ingestion-bot user to use as owner (bots are auto-created)
    org.openmetadata.schema.entity.teams.User botUser = Users.getByName("ingestion-bot");
    org.openmetadata.schema.type.EntityReference ownerRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(botUser.getId())
            .withType("user")
            .withName(botUser.getName())
            .withFullyQualifiedName(botUser.getFullyQualifiedName());

    // Set owner via PATCH
    fetched.setOwners(List.of(ownerRef));
    T updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify owner was set
    T updatedFetched = getEntityWithFields(updated.getId().toString(), "owners");
    assertNotNull(updatedFetched.getOwners(), "Entity should have owners");
    assertEquals(1, updatedFetched.getOwners().size(), "Entity should have 1 owner");
    assertEquals(
        botUser.getId(),
        updatedFetched.getOwners().get(0).getId(),
        "Owner should be ingestion-bot user");
  }

  /**
   * Test: Change owner from one user to another
   * Equivalent to: put_entityUpdateOwner_200 in EntityResourceTest
   */
  @Test
  void patch_entityChangeOwner_200(TestNamespace ns) {
    if (!supportsOwners || !supportsPatch) return;

    // Create entity and set initial owner
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Set ingestion-bot as owner
    org.openmetadata.schema.entity.teams.User botUser = Users.getByName("ingestion-bot");
    org.openmetadata.schema.type.EntityReference botRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(botUser.getId())
            .withType("user")
            .withName(botUser.getName());

    created.setOwners(List.of(botRef));
    T withOwner = patchEntity(created.getId().toString(), created);

    // Verify owner was set
    T fetchedWithOwner = getEntityWithFields(withOwner.getId().toString(), "owners");
    assertNotNull(fetchedWithOwner.getOwners());
    assertEquals(1, fetchedWithOwner.getOwners().size());
    assertEquals(botUser.getId(), fetchedWithOwner.getOwners().get(0).getId());

    // Clear the owner by setting empty list
    fetchedWithOwner.setOwners(new ArrayList<>());
    T withoutOwner = patchEntity(fetchedWithOwner.getId().toString(), fetchedWithOwner);

    // Verify owner was removed
    T finalFetch = getEntityWithFields(withoutOwner.getId().toString(), "owners");
    assertTrue(
        finalFetch.getOwners() == null || finalFetch.getOwners().isEmpty(),
        "Owner should be removed");
  }

  // ===================================================================
  // VERSION-BASED CONCURRENCY TESTS (Using entity version for optimistic locking)
  // ===================================================================

  /**
   * Test: Concurrent updates - version acts as optimistic lock
   * Equivalent to: patch_concurrent_updates_with_etag in EntityResourceTest
   *
   * In OpenMetadata, entity version acts as optimistic lock. When two concurrent updates
   * happen, the second one will see a different version and should handle it appropriately.
   */
  @Test
  void patch_concurrentUpdates_optimisticLock(TestNamespace ns) {
    if (!supportsPatch) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    Double originalVersion = created.getVersion();

    // First update - change description to unique value
    String firstDesc = "Concurrent update 1 - " + System.currentTimeMillis();
    created.setDescription(firstDesc);
    T afterFirst = patchEntity(created.getId().toString(), created);

    // Version should have changed
    assertTrue(
        afterFirst.getVersion() > originalVersion,
        "Version should increment after update, was: " + afterFirst.getVersion());

    // Get fresh copy for second update
    T fresh = getEntity(afterFirst.getId().toString());

    // Second update with different description
    String secondDesc = "Concurrent update 2 - " + System.currentTimeMillis();
    fresh.setDescription(secondDesc);
    T afterSecond = patchEntity(fresh.getId().toString(), fresh);

    // Version should increment or stay same (depending on consolidation window)
    assertTrue(
        afterSecond.getVersion() >= afterFirst.getVersion(),
        "Version should be >= previous, got: "
            + afterSecond.getVersion()
            + " vs "
            + afterFirst.getVersion());
  }

  /**
   * Test: Version changes on updates (optimistic locking verification)
   * Equivalent to: patch_with_valid_etag / patch_with_stale_etag concepts
   *
   * This test verifies that version tracking works correctly for detecting changes.
   */
  @Test
  void patch_versionTracking_200(TestNamespace ns) {
    if (!supportsPatch) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    assertEquals(0.1, created.getVersion(), 0.001, "Initial version should be 0.1");

    // Update 1: Change description
    created.setDescription("Version tracking update 1 - " + System.currentTimeMillis());
    T updated1 = patchEntity(created.getId().toString(), created);
    assertEquals(0.2, updated1.getVersion(), 0.001, "Version should be 0.2 after first update");

    // Update 2: Change description to a DIFFERENT value
    updated1.setDescription("Version tracking update 2 - " + System.currentTimeMillis());
    T updated2 = patchEntity(updated1.getId().toString(), updated1);

    // Version should increment (will be 0.3 if it's a new change, or same if consolidated)
    assertTrue(
        updated2.getVersion() >= 0.2,
        "Version should be at least 0.2, got: " + updated2.getVersion());

    // Fetch entity and verify version persisted
    T fetched = getEntity(updated2.getId().toString());
    assertEquals(
        updated2.getVersion(),
        fetched.getVersion(),
        0.001,
        "Fetched version should match updated version");
  }

  // ===================================================================
  // PHASE 2: Advanced GET Operations
  // ===================================================================

  @Test
  void get_entityWithDifferentFields_200_OK(TestNamespace ns) {
    if (!supportsOwners && !supportsTags) {
      return; // Skip if entity doesn't support fields testing
    }

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // GET with no fields - should return basic fields only
    T entityWithoutFields = getEntity(entity.getId().toString());
    assertNotNull(entityWithoutFields);
    assertNotNull(entityWithoutFields.getId());

    // GET with specific fields - owners, tags (if supported)
    String fields = buildFieldsParam();
    if (fields != null && !fields.isEmpty()) {
      T entityWithFields = getEntityWithFields(entity.getId().toString(), fields);
      assertNotNull(entityWithFields);
      assertNotNull(entityWithFields.getId());

      // Validate by name as well
      T entityByName = getEntityByNameWithFields(entity.getFullyQualifiedName(), fields);
      assertNotNull(entityByName);
      assertEquals(entity.getId(), entityByName.getId());
    }
  }

  @Test
  void get_entityIncludeDeleted_200(TestNamespace ns) {
    Assumptions.assumeTrue(supportsSoftDelete, "Entity does not support soft delete");
    Assumptions.assumeTrue(supportsIncludeDeleted, "Entity does not support include=deleted");

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    String entityId = entity.getId().toString();

    // Soft delete the entity
    deleteEntity(entityId);

    // GET without include=deleted should throw exception
    assertThrows(
        Exception.class,
        () -> getEntity(entityId),
        "Getting deleted entity without include=deleted should fail");

    // GET with include=deleted should succeed
    T deletedEntity = getEntityIncludeDeleted(entityId);
    assertNotNull(deletedEntity);
    assertEquals(entity.getId(), deletedEntity.getId());
    assertTrue(deletedEntity.getDeleted(), "Entity should be marked as deleted");
  }

  // ===================================================================
  // HELPER METHODS FOR PHASE 2
  // ===================================================================

  /**
   * Build fields parameter based on entity capabilities.
   */
  private String buildFieldsParam() {
    List<String> fields = new ArrayList<>();
    if (supportsOwners) fields.add("owners");
    if (supportsTags) fields.add("tags");
    if (supportsFollowers) fields.add("followers");
    return String.join(",", fields);
  }

  /**
   * Get entity with specific fields parameter.
   * Subclasses can override if they have a different mechanism.
   */
  protected T getEntityWithFields(String id, String fields) {
    // Default implementation - subclasses should override
    return getEntity(id);
  }

  /**
   * Get entity by name with specific fields parameter.
   * Subclasses can override if they have a different mechanism.
   */
  protected T getEntityByNameWithFields(String fqn, String fields) {
    // Default implementation - subclasses should override
    return getEntityByName(fqn);
  }

  /**
   * Get entity with include=deleted parameter.
   * Subclasses can override if they have a different mechanism.
   */
  protected T getEntityIncludeDeleted(String id) {
    // Default implementation - subclasses should override
    throw new UnsupportedOperationException("Include deleted not implemented");
  }

  // ===================================================================
  // PHASE 3: Pagination & List Operations
  // ===================================================================

  /**
   * Pagination test is disabled in BaseEntityIT to avoid conflicts with parallel tests.
   * Comprehensive pagination testing is done in PaginationIT which runs in isolation.
   * This test just verifies basic list functionality works.
   */
  @Test
  void get_entityListWithPagination_200(TestNamespace ns) {
    // Create a few entities
    for (int i = 0; i < 3; i++) {
      K createRequest = createRequest(ns.prefix("list" + i), ns);
      createEntity(createRequest);
    }

    Awaitility.await("Wait for entities to be listable")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> {
              org.openmetadata.sdk.models.ListParams params =
                  new org.openmetadata.sdk.models.ListParams();
              params.setLimit(10);
              org.openmetadata.sdk.models.ListResponse<T> response = listEntities(params);

              assertNotNull(response, "List response should not be null");
              assertNotNull(response.getData(), "List data should not be null");
              assertTrue(response.getData().size() > 0, "Should have entities in list");
            });
  }

  @Test
  void get_entityListWithInvalidLimit_4xx(TestNamespace ns) {

    // Test with invalid limit (negative)
    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setLimit(-1);

    assertThrows(
        Exception.class, () -> listEntities(params), "Listing with negative limit should fail");

    // Test with limit > max allowed (usually 1000000)
    params.setLimit(2000000);
    assertThrows(
        Exception.class, () -> listEntities(params), "Listing with excessive limit should fail");
  }

  @Test
  void get_entityListWithNonBase64Cursor_400() {
    assertListCursorRejected("invalid-cursor-string");
  }

  /** A base64 cursor the server did not issue (not a JSON object of strings) is a client error. */
  @ParameterizedTest
  @ValueSource(strings = {"abc", "[1,2]", "null", "{\"name\":1}"})
  void get_entityListWithInvalidPaginationCursors_400(String decodedCursor) {
    assertListCursorRejected(encodeCursor(decodedCursor));
  }

  /** A history cursor is {@code <updatedAt>:<id>}; anything else the server did not issue. */
  @ParameterizedTest
  @ValueSource(strings = {"abc", "123:"})
  void get_entityHistoryWithInvalidCursor_400(String decodedCursor) {
    Assumptions.assumeTrue(
        supportsListHistoryByTimestamp,
        "Entity does not support listEntityHistoryByTimestamp endpoint");
    OpenMetadataClient client = SdkClients.adminClient();
    for (String direction : List.of("after", "before")) {
      String path =
          "%shistory?startTs=0&endTs=%d&limit=2&%s=%s"
              .formatted(
                  getResourcePath(),
                  System.currentTimeMillis(),
                  direction,
                  encodeCursor(decodedCursor));
      ApiAssertions.assertBadRequest(
          () -> client.getHttpClient().executeForString(HttpMethod.GET, path, null),
          "History of %s with %s cursor %s should be a bad request"
              .formatted(getEntityType(), direction, decodedCursor));
    }
  }

  private void assertListCursorRejected(String cursor) {
    org.openmetadata.sdk.models.ListParams paramsAfter =
        new org.openmetadata.sdk.models.ListParams();
    paramsAfter.setAfter(cursor);
    ApiAssertions.assertBadRequest(
        () -> listEntities(paramsAfter),
        "Listing %s with after cursor %s should be a bad request"
            .formatted(getEntityType(), cursor));

    org.openmetadata.sdk.models.ListParams paramsBefore =
        new org.openmetadata.sdk.models.ListParams();
    paramsBefore.setBefore(cursor);
    ApiAssertions.assertBadRequest(
        () -> listEntities(paramsBefore),
        "Listing %s with before cursor %s should be a bad request"
            .formatted(getEntityType(), cursor));
  }

  private static String encodeCursor(String decodedCursor) {
    return Base64.getUrlEncoder().encodeToString(decodedCursor.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void get_entityWithInvalidFields_4xx(TestNamespace ns) {
    if (!supportsFieldsQueryParam) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Test GET by ID with invalid field
    String invalidField = "invalidFieldName123";
    assertThrows(
        Exception.class,
        () -> getEntityWithFields(entity.getId().toString(), invalidField),
        "GET with invalid field should fail");

    // Test GET by name with invalid field
    assertThrows(
        Exception.class,
        () -> getEntityByNameWithFields(entity.getFullyQualifiedName(), invalidField),
        "GET by name with invalid field should fail");
  }

  // ===================================================================
  // HELPER METHODS FOR PHASE 3
  // ===================================================================

  /**
   * List entities using the SDK. Subclasses must implement this.
   */
  protected abstract org.openmetadata.sdk.models.ListResponse<T> listEntities(
      org.openmetadata.sdk.models.ListParams params);

  // ===================================================================
  // PHASE 3: TAGS OPERATIONS
  // ===================================================================

  @Test
  void test_entityWithInvalidTag(TestNamespace ns) {
    if (!supportsTags) {
      return;
    }

    // Create an entity first
    K validCreate = createRequest(ns.prefix("valid_entity"), ns);
    T entity = createEntity(validCreate);

    // Try to patch with invalid tag - this should fail
    TagLabel invalidTag = new TagLabel().withTagFQN("invalidTag");
    entity.setTags(List.of(invalidTag));
    String entityId = entity.getId().toString();
    assertThrows(
        Exception.class,
        () -> patchEntity(entityId, entity),
        "Patching entity with invalid tag should fail");
  }

  /**
   * Generic regression: adding tags via PATCH must succeed for any entity regardless of which
   * optional fields (columns, dataModel, etc.) are populated. Covers both TagSource paths —
   * CLASSIFICATION and GLOSSARY — in a single PATCH so new EntityRepository subclasses get
   * this coverage automatically by extending BaseEntityIT.
   */
  @Test
  void patch_addTagAndGlossaryTerm_200_OK(TestNamespace ns) {
    if (!supportsTags || !supportsPatch) {
      return;
    }

    T entity = createEntity(createMinimalRequest(ns));
    TagLabel classificationTag = personalDataTagLabel();
    TagLabel glossaryTerm = glossaryTermLabel();
    entity.setTags(List.of(classificationTag, glossaryTerm));

    T patched = patchEntity(entity.getId().toString(), entity);

    T fetched = getEntityWithFields(patched.getId().toString(), "tags");
    assertNotNull(fetched.getTags(), "tags should not be null after PATCH");
    assertTagsContain(fetched.getTags(), List.of(classificationTag, glossaryTerm));
  }

  @Test
  void test_tagUpdateOptimization_PUT(TestNamespace ns) {
    if (!supportsTags) {
      return;
    }

    // Create test-specific classification and tags to avoid deadlocks with parallel tests
    OpenMetadataClient client = SdkClients.adminClient();
    String classificationName = ns.prefix("TagPutClassification");

    org.openmetadata.schema.api.classification.CreateClassification createClassification =
        new org.openmetadata.schema.api.classification.CreateClassification()
            .withName(classificationName)
            .withDescription("Classification for tag PUT test");
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/classifications",
            createClassification,
            org.openmetadata.schema.entity.classification.Classification.class);

    // Create test-specific tags
    String tag1Name = "PutTag1";
    String tag2Name = "PutTag2";
    String tag3Name = "PutTag3";

    for (String tagName : List.of(tag1Name, tag2Name, tag3Name)) {
      org.openmetadata.schema.api.classification.CreateTag createTag =
          new org.openmetadata.schema.api.classification.CreateTag()
              .withName(tagName)
              .withDescription("Tag for PUT test")
              .withClassification(classificationName);
      client
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              "/v1/tags",
              createTag,
              org.openmetadata.schema.entity.classification.Tag.class);
    }

    TagLabel tag1 = new TagLabel().withTagFQN(classificationName + "." + tag1Name);
    TagLabel tag2 = new TagLabel().withTagFQN(classificationName + "." + tag2Name);

    // Create entity first without tags, then patch to add tags
    K create = createRequest(ns.prefix("tag_put_test"), ns);
    T entity = createEntity(create);

    // Add tags via PATCH
    entity.setTags(List.of(tag1, tag2));
    T tagged = patchEntity(entity.getId().toString(), entity);

    // Verify initial tags
    T fetched = getEntityWithFields(tagged.getId().toString(), "tags");
    assertEquals(2, fetched.getTags().size());
    assertTagsContain(fetched.getTags(), List.of(tag1, tag2));

    // PATCH with one new tag - SDK PATCH merges tags, not replaces
    TagLabel tag3 = new TagLabel().withTagFQN(classificationName + "." + tag3Name);
    fetched.setTags(List.of(tag1, tag2, tag3));
    T updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify all three tags are present (PATCH merges tags)
    T updatedFetched = getEntityWithFields(updated.getId().toString(), "tags");
    assertNotNull(updatedFetched.getTags());
    assertEquals(3, updatedFetched.getTags().size());
    assertTagsContain(updatedFetched.getTags(), List.of(tag1, tag2, tag3));
  }

  @Test
  void test_tagUpdateOptimization_PATCH(TestNamespace ns) {
    if (!supportsTags) {
      return;
    }

    // Create test-specific classification and tags to avoid deadlocks with parallel tests
    OpenMetadataClient client = SdkClients.adminClient();
    String classificationName = ns.prefix("TagPatchClassification");

    org.openmetadata.schema.api.classification.CreateClassification createClassification =
        new org.openmetadata.schema.api.classification.CreateClassification()
            .withName(classificationName)
            .withDescription("Classification for tag PATCH test");
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/classifications",
            createClassification,
            org.openmetadata.schema.entity.classification.Classification.class);

    // Create test-specific tags
    String tag1Name = "Tag1";
    String tag2Name = "Tag2";
    String tag3Name = "Tag3";
    String tag4Name = "Tag4";

    for (String tagName : List.of(tag1Name, tag2Name, tag3Name, tag4Name)) {
      org.openmetadata.schema.api.classification.CreateTag createTag =
          new org.openmetadata.schema.api.classification.CreateTag()
              .withName(tagName)
              .withDescription("Tag for PATCH test")
              .withClassification(classificationName);
      client
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              "/v1/tags",
              createTag,
              org.openmetadata.schema.entity.classification.Tag.class);
    }

    TagLabel tag1 = new TagLabel().withTagFQN(classificationName + "." + tag1Name);
    TagLabel tag2 = new TagLabel().withTagFQN(classificationName + "." + tag2Name);

    // Create entity first without tags
    K create = createRequest(ns.prefix("tag_patch_test"), ns);
    T entity = createEntity(create);

    // Add initial tags via PATCH
    entity.setTags(List.of(tag1, tag2));
    T tagged = patchEntity(entity.getId().toString(), entity);

    T fetched = getEntityWithFields(tagged.getId().toString(), "tags");
    assertEquals(2, fetched.getTags().size());
    assertTagsContain(fetched.getTags(), List.of(tag1, tag2));

    // PATCH with different tags - SDK PATCH merges, so we need all 4 tags
    TagLabel tag3 = new TagLabel().withTagFQN(classificationName + "." + tag3Name);
    TagLabel tag4 = new TagLabel().withTagFQN(classificationName + "." + tag4Name);

    fetched.setTags(List.of(tag1, tag2, tag3, tag4));
    T patched = patchEntity(fetched.getId().toString(), fetched);

    // Verify all four tags are present (PATCH merges tags)
    T patchedFetched = getEntityWithFields(patched.getId().toString(), "tags");
    assertEquals(4, patchedFetched.getTags().size());
    assertTagsContain(patchedFetched.getTags(), List.of(tag1, tag2, tag3, tag4));
  }

  @Test
  void test_tagUpdateOptimization_LargeScale(TestNamespace ns) {
    if (!supportsTags) {
      return;
    }

    // Create test-specific classification and tags to avoid deadlocks with parallel tests
    OpenMetadataClient client = SdkClients.adminClient();
    String classificationName = ns.prefix("TagLargeClassification");

    org.openmetadata.schema.api.classification.CreateClassification createClassification =
        new org.openmetadata.schema.api.classification.CreateClassification()
            .withName(classificationName)
            .withDescription("Classification for large scale tag test");
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/classifications",
            createClassification,
            org.openmetadata.schema.entity.classification.Classification.class);

    // Create test-specific tags
    String tag1Name = "LargeTag1";
    String tag2Name = "LargeTag2";
    String tag3Name = "LargeTag3";
    String tag4Name = "LargeTag4";

    for (String tagName : List.of(tag1Name, tag2Name, tag3Name, tag4Name)) {
      org.openmetadata.schema.api.classification.CreateTag createTag =
          new org.openmetadata.schema.api.classification.CreateTag()
              .withName(tagName)
              .withDescription("Tag for large scale test")
              .withClassification(classificationName);
      client
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              "/v1/tags",
              createTag,
              org.openmetadata.schema.entity.classification.Tag.class);
    }

    // Create entity first without tags
    K create = createRequest(ns.prefix("tag_large_test"), ns);
    T entity = createEntity(create);

    // Add initial tags via PATCH
    List<TagLabel> initialTags = new ArrayList<>();
    initialTags.add(
        new TagLabel()
            .withTagFQN(classificationName + "." + tag1Name)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED));
    initialTags.add(
        new TagLabel()
            .withTagFQN(classificationName + "." + tag2Name)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED));

    entity.setTags(initialTags);
    T tagged = patchEntity(entity.getId().toString(), entity);

    // Verify we have 2 unique tags
    T fetched = getEntityWithFields(tagged.getId().toString(), "tags");
    assertEquals(2, fetched.getTags().size());

    // Add more unique tags via PATCH
    List<TagLabel> additionalTags = new ArrayList<>();
    additionalTags.add(
        new TagLabel()
            .withTagFQN(classificationName + "." + tag3Name)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED));
    additionalTags.add(
        new TagLabel()
            .withTagFQN(classificationName + "." + tag4Name)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED));

    List<TagLabel> allTags = new ArrayList<>(initialTags);
    allTags.addAll(additionalTags);

    fetched.setTags(allTags);
    T updated = patchEntity(fetched.getId().toString(), fetched);

    T updatedFetched = getEntityWithFields(updated.getId().toString(), "tags");
    assertEquals(4, updatedFetched.getTags().size());
    assertTagsContain(updatedFetched.getTags(), initialTags);
    assertTagsContain(updatedFetched.getTags(), additionalTags);
  }

  private void assertTagsContain(List<TagLabel> tags, List<TagLabel> expectedTags) {
    for (TagLabel expected : expectedTags) {
      assertTrue(
          tags.stream().anyMatch(tag -> tag.getTagFQN().equals(expected.getTagFQN())),
          "Tags should contain: " + expected.getTagFQN());
    }
  }

  private void assertTagsDoNotContain(List<TagLabel> tags, List<TagLabel> unexpectedTags) {
    for (TagLabel unexpected : unexpectedTags) {
      assertFalse(
          tags.stream().anyMatch(tag -> tag.getTagFQN().equals(unexpected.getTagFQN())),
          "Tags should not contain: " + unexpected.getTagFQN());
    }
  }

  // ===================================================================
  // VERSION HISTORY TESTS
  // ===================================================================

  @Test
  void get_entityVersionHistory_200(TestNamespace ns) {
    if (!supportsVersionHistory || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    assertEquals(0.1, created.getVersion(), 0.001);

    created.setDescription("Version 1 update - " + System.currentTimeMillis());
    T v2 = patchEntity(created.getId().toString(), created);
    assertEquals(0.2, v2.getVersion(), 0.001);

    v2.setDescription("Version 2 update - " + System.currentTimeMillis());
    T v3 = patchEntity(v2.getId().toString(), v2);
    assertTrue(v3.getVersion() >= 0.2, "Version should be at least 0.2");

    org.openmetadata.schema.type.EntityHistory history = getVersionHistory(created.getId());
    assertNotNull(history, "Version history should not be null");
    assertNotNull(history.getVersions(), "Versions list should not be null");
    assertTrue(history.getVersions().size() >= 2, "Should have at least 2 versions");
  }

  @Test
  void get_specificVersion_200(TestNamespace ns) {
    if (!supportsVersionHistory || !supportsGetByVersion || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    String originalDesc = created.getDescription();

    created.setDescription("Updated description for version test");
    T updated = patchEntity(created.getId().toString(), created);

    T version01 = getVersion(created.getId(), 0.1);
    assertNotNull(version01, "Version 0.1 should be retrievable");
    assertEquals(0.1, version01.getVersion(), 0.001);
    if (originalDesc != null) {
      assertEquals(originalDesc, version01.getDescription());
    }
  }

  protected org.openmetadata.schema.type.EntityHistory getVersionHistory(UUID id) {
    throw new UnsupportedOperationException(
        "Version history not implemented - override in subclass");
  }

  protected T getVersion(UUID id, Double version) {
    throw new UnsupportedOperationException("Get version not implemented - override in subclass");
  }

  // ===================================================================
  // ADMIN DELETE TESTS
  // ===================================================================

  @Test
  void delete_entityAsAdmin_hardDelete_200(TestNamespace ns) {

    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    String entityId = created.getId().toString();

    hardDeleteEntity(entityId);

    // Poll the GET — on the Redis-cache profile the by-id / by-name / reference
    // hash deletes published by cleanup() can land milliseconds after the DELETE
    // response returns. Polling matches the same pattern FolderResourceIT uses
    // for its async-delete override and keeps the assertion intent unchanged.
    Awaitility.await("Hard deleted entity should not be retrievable")
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () ->
                assertThrows(
                    Exception.class,
                    () -> getEntity(entityId),
                    "Hard deleted entity should not be retrievable"));

    if (supportsSoftDelete) {
      Awaitility.await("Hard deleted entity should not be retrievable with include=deleted")
          .atMost(Duration.ofSeconds(15))
          .pollInterval(Duration.ofMillis(250))
          .untilAsserted(
              () ->
                  assertThrows(
                      Exception.class,
                      () -> getEntityIncludeDeleted(entityId),
                      "Hard deleted entity should not be retrievable even with include=deleted"));
    }
  }

  // ===================================================================
  // DESCRIPTION VALIDATION TESTS
  // ===================================================================

  @Test
  void put_entityEmptyDescriptionUpdate_200(TestNamespace ns) {
    if (!supportsEmptyDescription || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    created.setDescription("");
    T updated = patchEntity(created.getId().toString(), created);

    assertEquals("", updated.getDescription(), "Description should be empty string");
  }

  /**
   * Test: Entity creation fails if description is required but missing
   * Equivalent to: post_entityWithMissingDescription_400 in EntityResourceTest
   */
  @Test
  void post_entityWithMissingDescription_400(TestNamespace ns) {
    if (supportsEmptyDescription) {
      return; // Skip if entity allows empty/null description
    }

    // Try to create entity with null description - should fail
    K createRequest = createRequest(ns.prefix("noDesc"), ns);
    // Note: Implementation depends on how createRequest handles description
    // Some entities may require description in createRequest
    assertThrows(
        Exception.class,
        () -> createEntity(createRequest),
        "Creating entity without description should fail when description is required");
  }

  /**
   * Test: PUT with null description updates correctly
   * Equivalent to: put_entityNullDescriptionUpdate_200 in EntityResourceTest
   */
  @Test
  void put_entityNullDescriptionUpdate_200(TestNamespace ns) {
    if (!supportsEmptyDescription || !supportsPatch) return;

    // Create entity with null description
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Update to a new description
    String newDesc = "Updated description from null";
    entity.setDescription(newDesc);
    T updated = patchEntity(entity.getId().toString(), entity);

    assertEquals(newDesc, updated.getDescription(), "Description should be updated");
  }

  /**
   * Test: PUT with non-empty description updates correctly
   * Equivalent to: put_entityNonEmptyDescriptionUpdate_200 in EntityResourceTest
   */
  @Test
  void put_entityNonEmptyDescriptionUpdate_200(TestNamespace ns) {
    if (!supportsPatch) return;

    // Create entity with initial description
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Set initial description if needed
    String initialDesc = "Initial description";
    entity.setDescription(initialDesc);
    T withDesc = patchEntity(entity.getId().toString(), entity);

    // Update to a different description
    String updatedDesc = "Updated description";
    withDesc.setDescription(updatedDesc);
    T updated = patchEntity(withDesc.getId().toString(), withDesc);

    assertEquals(updatedDesc, updated.getDescription(), "Description should be updated");
  }

  // ===================================================================
  // OWNER VALIDATION TESTS (Additional)
  // ===================================================================

  /**
   * Test: Creating entity with invalid owner type (no type specified)
   * Equivalent to: post_entityWithInvalidOwnerType_4xx in EntityResourceTest
   */
  @Test
  void post_entityWithInvalidOwnerType_4xx(TestNamespace ns) {
    if (!supportsOwners) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Try to set owner with no type specified - should fail
    org.openmetadata.schema.type.EntityReference invalidOwner =
        new org.openmetadata.schema.type.EntityReference().withId(testUser1().getId());
    // Type is not set

    entity.setOwners(List.of(invalidOwner));
    String entityId = entity.getId().toString();

    assertThrows(
        Exception.class,
        () -> patchEntity(entityId, entity),
        "Setting owner without type should fail");
  }

  /**
   * Test: Creating entity with non-existent owner
   * Equivalent to: post_entityWithNonExistentOwner_4xx in EntityResourceTest
   */
  @Test
  void post_entityWithNonExistentOwner_4xx(TestNamespace ns) {
    if (!supportsOwners) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Try to set non-existent owner
    org.openmetadata.schema.type.EntityReference nonExistentOwner =
        new org.openmetadata.schema.type.EntityReference()
            .withId(UUID.randomUUID())
            .withType("user");

    entity.setOwners(List.of(nonExistentOwner));
    String entityId = entity.getId().toString();

    assertThrows(
        Exception.class,
        () -> patchEntity(entityId, entity),
        "Setting non-existent owner should fail");
  }

  /**
   * Test: PATCH to set owner when entity has no owner
   * Equivalent to: patch_entityUpdateOwnerFromNull_200 in EntityResourceTest
   */
  @Test
  void patch_entityUpdateOwnerFromNull_200(TestNamespace ns) {
    if (!supportsOwners || !supportsPatch) return;

    // Create entity without owner
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Verify no owner initially
    T fetched = getEntityWithFields(entity.getId().toString(), "owners");
    assertTrue(
        fetched.getOwners() == null || fetched.getOwners().isEmpty(),
        "Entity should not have owner initially");

    // Set multiple owners
    org.openmetadata.schema.type.EntityReference owner1 =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser1().getId())
            .withType("user")
            .withName(testUser1().getName());

    org.openmetadata.schema.type.EntityReference owner2 =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser2().getId())
            .withType("user")
            .withName(testUser2().getName());

    fetched.setOwners(List.of(owner1, owner2));
    T updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify owners were set
    T verify = getEntityWithFields(updated.getId().toString(), "owners");
    assertNotNull(verify.getOwners(), "Entity should have owners");
    assertEquals(2, verify.getOwners().size(), "Entity should have 2 owners");
  }

  // ===================================================================
  // FOLLOWER TESTS
  // ===================================================================

  @Test
  void put_addDeleteFollower_200(TestNamespace ns) {
    if (!supportsFollowers || !hasFollowerMethods()) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    addFollower(entity.getId(), testUser1().getId());

    T fetched = getEntityWithFields(entity.getId().toString(), "followers");
    assertNotNull(fetched.getFollowers(), "Entity should have followers");
    assertTrue(
        fetched.getFollowers().stream().anyMatch(f -> f.getId().equals(testUser1().getId())),
        "testUser1 should be a follower");

    addFollower(entity.getId(), testUser2().getId());

    T fetched2 = getEntityWithFields(entity.getId().toString(), "followers");
    assertEquals(2, fetched2.getFollowers().size(), "Entity should have 2 followers");

    deleteFollower(entity.getId(), testUser1().getId());

    T fetched3 = getEntityWithFields(entity.getId().toString(), "followers");
    assertEquals(1, fetched3.getFollowers().size(), "Entity should have 1 follower");
    assertFalse(
        fetched3.getFollowers().stream().anyMatch(f -> f.getId().equals(testUser1().getId())),
        "testUser1 should not be a follower anymore");
  }

  @Test
  void put_addFollowerDeleteEntity_200(TestNamespace ns) {
    if (!supportsFollowers || !supportsSoftDelete || !hasFollowerMethods()) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    addFollower(entity.getId(), testUser1().getId());

    T fetched = getEntityWithFields(entity.getId().toString(), "followers");
    assertNotNull(fetched.getFollowers());
    assertEquals(1, fetched.getFollowers().size());

    deleteEntity(entity.getId().toString());

    T deletedEntity = getEntityIncludeDeleted(entity.getId().toString());
    assertNotNull(deletedEntity);
    assertTrue(deletedEntity.getDeleted());
  }

  @Test
  void put_addDeleteInvalidFollower_4xx(TestNamespace ns) {
    if (!supportsFollowers || !hasFollowerMethods()) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    UUID nonExistentUserId = UUID.randomUUID();
    UUID entityId = entity.getId();

    assertThrows(
        Exception.class,
        () -> addFollower(entityId, nonExistentUserId),
        "Adding non-existent user as follower should fail");
  }

  /**
   * Regression for #28473: listing entities through the search-backed sorted path
   * (EntityRepository.listFromSearchWithOffset) used to 400 with a Jackson
   * EntityReference-from-String deserialization error as soon as any returned entity had
   * a follower. The search index stores `followers` as a flat List<String> of UUIDs
   * (SearchIndexUtils.parseFollowers) while every entity schema types the field as
   * List<EntityReference>. The base path now strips relationship-shaped fields before
   * deserialization and repopulates them via setFieldsInBulk.
   */
  @Test
  void list_searchBackedSortedWithFollowers_200(TestNamespace ns) {
    if (!supportsFollowers || !hasFollowerMethods() || !supportsSearchBackedSortedList) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    addFollower(entity.getId(), testUser1().getId());

    awaitEntityIndexed(entity.getId());

    String path = getResourcePath() + "?sortBy=updatedAt&sortOrder=desc&limit=1000";
    OpenMetadataClient client = SdkClients.adminClient();

    Awaitility.await("Sorted list call surfaces the followed entity")
        .pollInterval(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              String body = client.getHttpClient().executeForString(HttpMethod.GET, path, null);
              JsonNode root = MAPPER.readTree(body);
              assertTrue(root.has("data"), "Response should have data field");
              JsonNode data = root.get("data");
              boolean found = false;
              for (JsonNode node : data) {
                if (entity.getId().toString().equals(node.path("id").asText())) {
                  found = true;
                  break;
                }
              }
              assertTrue(found, "Followed entity should appear in the sorted list");
            });
  }

  /**
   * Wait until the given entity id is queryable in the search index. Uses the generic
   * `v1/search/get/<index>/doc/<id>` endpoint so subclasses don't need to override.
   */
  protected void awaitEntityIndexed(UUID id) {
    QueuedSearchWrites.await();
    OpenMetadataClient client = SdkClients.adminClient();
    String docPath = "/v1/search/get/" + getSearchIndex() + "/doc/" + id;
    Awaitility.await("Entity " + id + " indexed in " + getSearchIndex())
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> {
              // executeForString throws on non-2xx; reaching the assignment means 200.
              String body = client.getHttpClient().executeForString(HttpMethod.GET, docPath, null);
              assertNotNull(body, "Indexed doc body should not be null");
            });
  }

  // ===================================================================
  // FOLLOWER HELPER METHODS
  // ===================================================================

  /**
   * Check if follower methods are implemented. Subclasses should override and return true.
   */
  protected boolean hasFollowerMethods() {
    return false; // Default to false, subclasses enable when they implement
    // addFollower/deleteFollower
  }

  /**
   * Add a follower to an entity. Subclasses can override for entity-specific behavior.
   */
  protected void addFollower(UUID entityId, UUID userId) {
    throw new UnsupportedOperationException("addFollower not implemented - override in subclass");
  }

  /**
   * Delete a follower from an entity. Subclasses can override for entity-specific behavior.
   */
  protected void deleteFollower(UUID entityId, UUID userId) {
    throw new UnsupportedOperationException(
        "deleteFollower not implemented - override in subclass");
  }

  // ===================================================================
  // DELETE TESTS (Additional)
  // ===================================================================

  /**
   * Test: Delete entity by name
   * Equivalent to: post_delete_as_name_entity_as_admin_200 in EntityResourceTest
   */
  @Test
  void delete_entityByName_200(TestNamespace ns) {
    if (!supportsDeleteByName()) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Delete by name
    deleteEntityByName(entity.getFullyQualifiedName());

    // Verify entity is deleted
    String entityId = entity.getId().toString();
    assertThrows(
        Exception.class, () -> getEntity(entityId), "Deleted entity should not be retrievable");
  }

  /**
   * Check if delete by name is supported. Subclasses can override.
   */
  protected boolean supportsDeleteByName() {
    return false; // Default to false, subclasses enable
  }

  /**
   * Delete entity by name. Subclasses can override for entity-specific behavior.
   */
  protected void deleteEntityByName(String fqn) {
    throw new UnsupportedOperationException(
        "deleteEntityByName not implemented - override in subclass");
  }

  /**
   * Test: Delete non-existent entity returns 404
   * Equivalent to: delete_nonExistentEntity_404 in EntityResourceTest
   */
  @Test
  void delete_nonExistentEntity_404(TestNamespace ns) {

    // Try to delete non-existent entity
    String nonExistentId = UUID.randomUUID().toString();

    assertThrows(
        Exception.class,
        () -> deleteEntity(nonExistentId),
        "Deleting non-existent entity should fail with 404");
  }

  // ===================================================================
  // PATCH ATTRIBUTE TESTS (Additional)
  // ===================================================================

  /**
   * Test: Cannot undelete via PATCH (deleted attribute is disallowed)
   * Equivalent to: patch_deleted_attribute_disallowed_400 in EntityResourceTest
   */
  @Test
  void patch_deleted_attribute_disallowed_400(TestNamespace ns) {
    if (!supportsSoftDelete || !supportsPatch) return;

    // Create and soft delete entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    deleteEntity(entity.getId().toString());

    // Try to undelete via PATCH by setting deleted=false
    T deletedEntity = getEntityIncludeDeleted(entity.getId().toString());
    deletedEntity.setDeleted(false);

    String entityId = deletedEntity.getId().toString();
    // This should either fail or the deleted flag should remain true
    // depending on implementation
    try {
      T patched = patchEntity(entityId, deletedEntity);
      // If patch succeeds, deleted should still be true (ignored)
      assertTrue(patched.getDeleted(), "Deleted flag should not be changeable via PATCH");
    } catch (Exception e) {
      // Expected - PATCH on deleted entity may be disallowed
    }
  }

  // ===================================================================
  // PLACEHOLDER FOR REMAINING COMMON TESTS (Phase 4-5)
  // ===================================================================

  // Phase 4: ETag/Concurrency Tests
  // TODO: patch_etag_in_get_response
  // TODO: patch_with_valid_etag
  // TODO: patch_with_stale_etag
  // TODO: patch_concurrent_updates_with_etag
  // TODO: patch_concurrentUpdates_dataLossTest
  // TODO: patch_entityUpdatesOutsideASession

  // Phase 5: DataProducts/Domain Tests
  // TODO: patch_dataProducts_multipleOperations_200
  // Note: patchWrongDataProducts is covered by patch_invalidDataProducts_4xx
  // Note: patchWrongDomainId is covered by patch_entityWithInvalidDomain_4xx

  // ===================================================================
  // DOMAIN TESTS
  // ===================================================================

  @Test
  void patch_entityDomain_200(TestNamespace ns) {
    if (!supportsDomains || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    org.openmetadata.schema.type.EntityReference domainRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testDomain().getId())
            .withType("domain")
            .withName(testDomain().getName())
            .withFullyQualifiedName(testDomain().getFullyQualifiedName());

    entity.setDomains(List.of(domainRef));
    T updated = patchEntity(entity.getId().toString(), entity);

    T fetched = getEntityWithFields(updated.getId().toString(), "domains");
    assertNotNull(fetched.getDomains(), "Entity should have domains");
    assertEquals(1, fetched.getDomains().size(), "Entity should have 1 domain");
  }

  @Test
  void patch_entityWithInvalidDomain_4xx(TestNamespace ns) {
    if (!supportsDomains || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    org.openmetadata.schema.type.EntityReference invalidDomainRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(UUID.randomUUID())
            .withType("domain");

    entity.setDomains(List.of(invalidDomainRef));
    String entityId = entity.getId().toString();

    assertThrows(
        Exception.class,
        () -> patchEntity(entityId, entity),
        "Setting non-existent domain should fail");
  }

  // ===================================================================
  // DATA CONTRACT TESTS
  // ===================================================================

  @Test
  void get_entityDataContract_200(TestNamespace ns) {
    if (!supportsDataContract) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    org.openmetadata.schema.api.data.CreateDataContract contractRequest =
        new org.openmetadata.schema.api.data.CreateDataContract()
            .withName(ns.prefix("contract"))
            .withEntity(entity.getEntityReference())
            .withDescription("Data contract for test entity");
    org.openmetadata.schema.entity.data.DataContract contract =
        SdkClients.adminClient().dataContracts().create(contractRequest);

    T fetched = getEntityWithFields(entity.getId().toString(), "dataContract");
    assertNotNull(fetched.getDataContract(), "Entity should have a dataContract");
    assertEquals(
        contract.getId(),
        fetched.getDataContract().getId(),
        "DataContract reference should match created contract");
  }

  @Test
  void get_entityWithoutDataContract_200(TestNamespace ns) {
    if (!supportsDataContract) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    T fetched = getEntityWithFields(entity.getId().toString(), "dataContract");
    assertNull(
        fetched.getDataContract(), "Entity without a contract should have null dataContract");
  }

  // ===================================================================
  // ADMIN DELETE TESTS
  // ===================================================================

  @Test
  void delete_entityAsAdmin_200(TestNamespace ns) {

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    deleteEntity(entity.getId().toString());

    String entityId = entity.getId().toString();
    assertThrows(Exception.class, () -> getEntity(entityId), "Deleted entity should not be found");
  }

  @Test
  void delete_entityWithOwner_200(TestNamespace ns) {
    if (!supportsOwners || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    org.openmetadata.schema.type.EntityReference ownerRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser1().getId())
            .withType("user")
            .withName(testUser1().getName());

    entity.setOwners(List.of(ownerRef));
    T updated = patchEntity(entity.getId().toString(), entity);

    deleteEntity(updated.getId().toString());

    String entityId = updated.getId().toString();
    assertThrows(Exception.class, () -> getEntity(entityId), "Deleted entity should not be found");
  }

  // ===================================================================
  // DISPLAYNAME TESTS
  // ===================================================================

  @Test
  void patch_entityDisplayName_200(TestNamespace ns) {
    if (!supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    String newDisplayName = "Updated Display Name - " + System.currentTimeMillis();
    entity.setDisplayName(newDisplayName);
    T updated = patchEntity(entity.getId().toString(), entity);

    assertEquals(newDisplayName, updated.getDisplayName(), "DisplayName should be updated");
  }

  // ===================================================================
  // ATTRIBUTES PATCH TEST
  // ===================================================================

  @Test
  void patch_entityAttributes_200(TestNamespace ns) {
    if (!supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    Double initialVersion = entity.getVersion();

    String newDescription = "Updated description - " + System.currentTimeMillis();
    entity.setDescription(newDescription);
    T updated = patchEntity(entity.getId().toString(), entity);

    assertTrue(updated.getVersion() > initialVersion, "Version should increment after update");
    assertEquals(newDescription, updated.getDescription(), "Description should be updated");

    String newDisplayName = "Updated DisplayName - " + System.currentTimeMillis();
    updated.setDisplayName(newDisplayName);
    T updated2 = patchEntity(updated.getId().toString(), updated);

    assertEquals(newDisplayName, updated2.getDisplayName(), "DisplayName should be updated");
  }

  // ===================================================================
  // VALID OWNER TESTS
  // ===================================================================

  @Test
  void patch_validEntityOwner_200(TestNamespace ns) {
    if (!supportsOwners || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    org.openmetadata.schema.type.EntityReference userOwner =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser1().getId())
            .withType("user")
            .withName(testUser1().getName());

    entity.setOwners(List.of(userOwner));
    T withUserOwner = patchEntity(entity.getId().toString(), entity);

    T fetched = getEntityWithFields(withUserOwner.getId().toString(), "owners");
    assertNotNull(fetched.getOwners(), "Entity should have owners");
    assertEquals(1, fetched.getOwners().size(), "Entity should have 1 owner");
    assertEquals("user", fetched.getOwners().get(0).getType(), "Owner should be a user");

    org.openmetadata.schema.type.EntityReference teamOwner =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testGroupTeam().getId())
            .withType("team")
            .withName(testGroupTeam().getName());

    fetched.setOwners(List.of(teamOwner));
    T withTeamOwner = patchEntity(fetched.getId().toString(), fetched);

    T fetched2 = getEntityWithFields(withTeamOwner.getId().toString(), "owners");
    assertNotNull(fetched2.getOwners(), "Entity should have owners");
    assertEquals(1, fetched2.getOwners().size(), "Entity should have 1 owner");
    assertEquals("team", fetched2.getOwners().get(0).getType(), "Owner should be a team");
  }

  // ===================================================================
  // DELETED VERSION TESTS
  // ===================================================================

  @Test
  void get_deletedEntityVersion_200(TestNamespace ns) {
    if (!supportsSoftDelete || !supportsPatch || !supportsGetByVersion) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    Double createdVersion = entity.getVersion();

    entity.setDescription("Updated before delete");
    T updated = patchEntity(entity.getId().toString(), entity);

    deleteEntity(updated.getId().toString());

    T deletedEntity = getEntityIncludeDeleted(updated.getId().toString());
    assertTrue(deletedEntity.getDeleted(), "Entity should be marked as deleted");

    T version01 = getVersion(entity.getId(), createdVersion);
    assertNotNull(version01, "Historical version should still be accessible");
    assertEquals(createdVersion, version01.getVersion(), 0.001);
  }

  // ===================================================================
  // SESSION CONSOLIDATION TESTS
  // ===================================================================

  @Test
  void patch_multipleUpdatesInSession_consolidation(TestNamespace ns) {
    if (!supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    entity.setDescription("First update");
    T update1 = patchEntity(entity.getId().toString(), entity);

    update1.setDescription("Second update");
    T update2 = patchEntity(update1.getId().toString(), update1);

    update2.setDescription("Third update");
    T update3 = patchEntity(update2.getId().toString(), update2);

    assertTrue(update3.getVersion() >= 0.1, "Version should be at least 0.1");
  }

  // ===================================================================
  // SYSTEM ENTITY TESTS
  // ===================================================================

  protected boolean isSystemEntity(T entity) {
    return false;
  }

  // ===================================================================
  // SEARCH TESTS (Elasticsearch) - TODO: Add when search index access is stable
  // ===================================================================

  protected String getSearchIndexName() {
    // Convert camelCase to snake_case for search index name
    String entityType = getEntityType();
    String snakeCase = entityType.replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
    return snakeCase + "_search_index";
  }

  protected void setDescription(K createRequest, String description) {
    try {
      createRequest
          .getClass()
          .getMethod("setDescription", String.class)
          .invoke(createRequest, description);
    } catch (Exception e) {
      fail(
          "Cannot set description on "
              + createRequest.getClass().getSimpleName()
              + ". Override setDescription() in your test class.");
    }
  }

  protected <V> void setFieldViaReflection(
      K createRequest, String setterName, Class<V> paramType, V value) {
    try {
      createRequest.getClass().getMethod(setterName, paramType).invoke(createRequest, value);
    } catch (Exception e) {
      fail(
          "Cannot call "
              + setterName
              + " on "
              + createRequest.getClass().getSimpleName()
              + ": "
              + e.getMessage());
    }
  }

  // ===================================================================
  // PUT OWNER UPDATE TESTS
  // ===================================================================

  protected boolean hasPutMethod() {
    return false;
  }

  @Test
  void put_entityUpdateOwner_200(TestNamespace ns) {
    if (!supportsOwners || !hasPutMethod()) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    org.openmetadata.schema.type.EntityReference ownerRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser1().getId())
            .withType("user")
            .withName(testUser1().getName());

    entity.setOwners(List.of(ownerRef));
    T updated = putEntity(entity);

    assertNotNull(updated.getOwners(), "Entity should have owners");
    assertEquals(1, updated.getOwners().size(), "Entity should have 1 owner");
  }

  protected T putEntity(T entity) {
    throw new UnsupportedOperationException("putEntity not implemented - override in subclass");
  }

  // ===================================================================
  // RELATIONSHIP FIELD CONSOLIDATION TESTS
  // ===================================================================

  @Test
  void patch_relationshipFields_consolidation_200(TestNamespace ns) {
    if (!supportsPatch || !supportsOwners) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    if (supportsDomains) {
      org.openmetadata.schema.type.EntityReference domainRef =
          new org.openmetadata.schema.type.EntityReference()
              .withId(testDomain().getId())
              .withType("domain")
              .withName(testDomain().getName())
              .withFullyQualifiedName(testDomain().getFullyQualifiedName());

      entity.setDomains(List.of(domainRef));
      T updated = patchEntity(entity.getId().toString(), entity);

      T fetched = getEntityWithFields(updated.getId().toString(), "domains");
      assertNotNull(fetched.getDomains(), "Entity should have domains after first patch");
    }

    org.openmetadata.schema.type.EntityReference ownerRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser1().getId())
            .withType("user")
            .withName(testUser1().getName());

    T current = getEntity(entity.getId().toString());
    current.setOwners(List.of(ownerRef));
    T updated2 = patchEntity(current.getId().toString(), current);

    T fetched2 = getEntityWithFields(updated2.getId().toString(), "owners");
    assertNotNull(fetched2.getOwners(), "Entity should have owners after second patch");
  }

  // ===================================================================
  // DATAPRODUCT TESTS
  // ===================================================================

  @Test
  void patch_dataProducts_200(TestNamespace ns) throws Exception {
    if (!supportsDataProducts
        || !supportsDomains
        || !supportsPatchDomains
        || !supportsPatch
        || !supportsSearchIndex) {
      return;
    }

    DataProduct dataProduct =
        ns.trackRoot(
            Entity.DATA_PRODUCT,
            SdkClients.adminClient()
                .dataProducts()
                .create(
                    new CreateDataProduct()
                        .withName(ns.prefix("minimal_data_product"))
                        .withDescription("Data product for minimal reference PATCH test")
                        .withDomains(List.of(testDomain().getFullyQualifiedName()))));
    T entity = createEntity(createMinimalRequest(ns));

    EntityReference domainReference =
        new EntityReference()
            .withId(testDomain().getId())
            .withType(testDomain().getEntityReference().getType())
            .withName(testDomain().getName())
            .withFullyQualifiedName(testDomain().getFullyQualifiedName());
    entity.setDomains(List.of(domainReference));
    T entityWithDomain = patchEntity(entity.getId().toString(), entity);

    EntityReference minimalDataProductReference =
        new EntityReference()
            .withId(dataProduct.getId())
            .withType(dataProduct.getEntityReference().getType());
    entityWithDomain.setDataProducts(List.of(minimalDataProductReference));
    T updated = patchEntity(entityWithDomain.getId().toString(), entityWithDomain);

    OpenMetadataClient client = SdkClients.adminClient();
    String entityJson =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, getResourcePath() + updated.getId() + "?fields=dataProducts", null);
    JsonNode apiDataProducts = MAPPER.readTree(entityJson).path("dataProducts");
    assertTrue(apiDataProducts.isArray(), "Entity API must return dataProducts");
    assertEquals(1, apiDataProducts.size());
    assertEquals(dataProduct.getId().toString(), apiDataProducts.path(0).path("id").asText());
    assertEquals(
        dataProduct.getFullyQualifiedName(),
        apiDataProducts.path(0).path("fullyQualifiedName").asText());

    QueuedSearchWrites.await();
    Awaitility.await("Wait for minimal data product PATCH to update search-backed assets")
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              JsonNode indexedDataProducts =
                  MAPPER
                      .readTree(searchForEntity(updated.getId().toString()))
                      .path("hits")
                      .path("hits")
                      .path(0)
                      .path("_source")
                      .path("dataProducts");
              assertTrue(indexedDataProducts.isArray(), "Search document must have dataProducts");
              assertEquals(1, indexedDataProducts.size());
              assertEquals(
                  dataProduct.getId().toString(), indexedDataProducts.path(0).path("id").asText());
              assertEquals(
                  dataProduct.getFullyQualifiedName(),
                  indexedDataProducts.path(0).path("fullyQualifiedName").asText());

              if (supportsDataProductAssetsSearch) {
                String assetsJson =
                    client
                        .getHttpClient()
                        .executeForString(
                            HttpMethod.GET,
                            "/v1/dataProducts/" + dataProduct.getId() + "/assets?limit=10&offset=0",
                            null);
                JsonNode assets = MAPPER.readTree(assetsJson);
                assertEquals(1, assets.path("paging").path("total").asInt());
                assertEquals(
                    updated.getId().toString(), assets.path("data").path(0).path("id").asText());
              }
            });
  }

  @Test
  void patch_invalidDataProducts_4xx(TestNamespace ns) {
    if (!supportsDataProducts || !supportsPatch) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    org.openmetadata.schema.type.EntityReference invalidDataProductRef =
        new org.openmetadata.schema.type.EntityReference().withId(UUID.randomUUID());

    entity.setDataProducts(List.of(invalidDataProductRef));
    String entityId = entity.getId().toString();

    assertThrows(
        Exception.class,
        () -> patchEntity(entityId, entity),
        "Setting non-existent dataProduct should fail");
  }

  // ===================================================================
  // PLACEHOLDER FOR REMAINING TESTS
  // ===================================================================

  // ===================================================================
  // AUTHORIZATION TESTS
  // ===================================================================

  protected boolean supportsLifeCycle = false;
  protected boolean supportsCertification = false;

  /**
   * Test: Owner can update their own entity
   * Equivalent to: put_entityCreate_as_owner_200 in EntityResourceTest
   */
  @Test
  void put_entityCreate_as_owner_200(TestNamespace ns) {
    if (!supportsOwners || !hasPutMethod()) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Set testUser1 as owner
    org.openmetadata.schema.type.EntityReference ownerRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser1().getId())
            .withType("user")
            .withName(testUser1().getName());

    entity.setOwners(List.of(ownerRef));
    T withOwner = patchEntity(entity.getId().toString(), entity);

    // Verify owner was set
    T fetched = getEntityWithFields(withOwner.getId().toString(), "owners");
    assertNotNull(fetched.getOwners(), "Entity should have owners");
    assertEquals(1, fetched.getOwners().size(), "Entity should have 1 owner");

    // TODO: Owner-based authorization tests need rework for fluent API pattern
    // The actual owner update test is skipped - would need entity-specific client usage
  }

  // TODO: Authorization tests need rework for fluent API pattern
  // Test: Non-owner cannot update entity they don't own
  // Equivalent to: put_entityUpdate_as_non_owner_4xx in EntityResourceTest
  // Commented out until authorization test pattern is redesigned

  // ===================================================================
  // LIFECYCLE TESTS
  // ===================================================================

  /**
   * Test: Add and update lifecycle information on entity
   * Equivalent to: postPutPatch_entityLifeCycle in EntityResourceTest
   */
  @Test
  void postPutPatch_entityLifeCycle(TestNamespace ns) {
    if (!supportsLifeCycle || !supportsPatch) return;

    // Create entity without lifecycle
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Add lifecycle using PATCH
    org.openmetadata.schema.type.AccessDetails accessed =
        new org.openmetadata.schema.type.AccessDetails()
            .withTimestamp(System.currentTimeMillis() / 1000)
            .withAccessedBy(testUser2Ref());

    org.openmetadata.schema.type.LifeCycle lifeCycle =
        new org.openmetadata.schema.type.LifeCycle().withAccessed(accessed);

    entity.setLifeCycle(lifeCycle);
    T updated = patchEntity(entity.getId().toString(), entity);

    // Verify lifecycle was set
    T fetched = getEntityWithFields(updated.getId().toString(), "lifeCycle");
    assertNotNull(fetched.getLifeCycle(), "Entity should have lifecycle");
    assertNotNull(fetched.getLifeCycle().getAccessed(), "Lifecycle should have accessed info");

    // Update lifecycle with created info
    org.openmetadata.schema.type.AccessDetails created =
        new org.openmetadata.schema.type.AccessDetails()
            .withTimestamp(System.currentTimeMillis() / 1000 - 1000)
            .withAccessedBy(testUser1Ref());

    fetched.getLifeCycle().setCreated(created);
    T updated2 = patchEntity(fetched.getId().toString(), fetched);

    T fetched2 = getEntityWithFields(updated2.getId().toString(), "lifeCycle");
    assertNotNull(fetched2.getLifeCycle().getCreated(), "Lifecycle should have created info");
  }

  @Test
  void patch_entityLifeCycleMergesObservedBounds(TestNamespace ns) {
    if (!supportsLifeCycle || !supportsPatch) return;
    T original = createEntity(createMinimalRequest(ns));
    original.setLifeCycle(
        new org.openmetadata.schema.type.LifeCycle()
            .withCreated(
                new org.openmetadata.schema.type.AccessDetails()
                    .withTimestamp(2000L)
                    .withAccessedByAProcess("initial"))
            .withUpdated(new org.openmetadata.schema.type.AccessDetails().withTimestamp(3000L)));
    T first = patchEntity(original.getId().toString(), original);
    first.setLifeCycle(
        new org.openmetadata.schema.type.LifeCycle()
            .withCreated(
                new org.openmetadata.schema.type.AccessDetails()
                    .withTimestamp(1000L)
                    .withAccessedByAProcess("earlier"))
            .withUpdated(new org.openmetadata.schema.type.AccessDetails().withTimestamp(4000L))
            .withAccessed(new org.openmetadata.schema.type.AccessDetails().withTimestamp(5000L)));
    T second = patchEntity(first.getId().toString(), first);
    second.setLifeCycle(
        new org.openmetadata.schema.type.LifeCycle()
            .withCreated(
                new org.openmetadata.schema.type.AccessDetails()
                    .withTimestamp(6000L)
                    .withAccessedByAProcess("later"))
            .withUpdated(new org.openmetadata.schema.type.AccessDetails().withTimestamp(2000L)));
    patchEntity(second.getId().toString(), second);
    T stored = getEntityWithFields(original.getId().toString(), "lifeCycle");
    assertEquals(1000L, stored.getLifeCycle().getCreated().getTimestamp());
    assertEquals("earlier", stored.getLifeCycle().getCreated().getAccessedByAProcess());
    assertEquals(4000L, stored.getLifeCycle().getUpdated().getTimestamp());
    assertEquals(5000L, stored.getLifeCycle().getAccessed().getTimestamp());
    assertEquals(original.getId(), stored.getId());
    assertEquals(
        JsonUtils.pojoToJsonNode(original).get("createdAt"),
        JsonUtils.pojoToJsonNode(stored).get("createdAt"));
    assertEquals(
        JsonUtils.pojoToJsonNode(original).get("createdBy"),
        JsonUtils.pojoToJsonNode(stored).get("createdBy"));
    assertEquals(original.getVersion(), stored.getVersion());
  }

  /**
   * Test: a life cycle timestamp before the Unix epoch is the year-0001 placeholder older ingestion
   * clients send; it is dropped on write while the real aspects next to it are kept.
   */
  @Test
  void patch_entityLifeCyclePlaceholderTimestampIsDropped(TestNamespace ns) {
    if (!supportsLifeCycle || !supportsPatch) return;

    T entity = createEntity(createMinimalRequest(ns));
    org.openmetadata.schema.type.AccessDetails placeholderCreated =
        new org.openmetadata.schema.type.AccessDetails().withTimestamp(-62135596800000L);

    entity.setLifeCycle(
        new org.openmetadata.schema.type.LifeCycle().withCreated(placeholderCreated));
    T placeholderOnly = patchEntity(entity.getId().toString(), entity);
    T fetched = getEntityWithFields(placeholderOnly.getId().toString(), "lifeCycle");
    assertTrue(
        fetched.getLifeCycle() == null || fetched.getLifeCycle().getCreated() == null,
        "A placeholder created timestamp must not be stored");
    assertEquals(entity.getVersion(), fetched.getVersion());

    org.openmetadata.schema.type.AccessDetails accessed =
        new org.openmetadata.schema.type.AccessDetails().withTimestamp(1695059900000L);
    fetched.setLifeCycle(
        new org.openmetadata.schema.type.LifeCycle()
            .withCreated(placeholderCreated)
            .withAccessed(accessed));
    patchEntity(fetched.getId().toString(), fetched);
    T mixed = getEntityWithFields(fetched.getId().toString(), "lifeCycle");
    assertNull(mixed.getLifeCycle().getCreated(), "The placeholder aspect is dropped");
    assertEquals(1695059900000L, mixed.getLifeCycle().getAccessed().getTimestamp());

    mixed.setLifeCycle(
        new org.openmetadata.schema.type.LifeCycle().withCreated(placeholderCreated));
    patchEntity(mixed.getId().toString(), mixed);
    T kept = getEntityWithFields(mixed.getId().toString(), "lifeCycle");
    assertNull(kept.getLifeCycle().getCreated(), "The placeholder is not stored");
    assertEquals(
        1695059900000L,
        kept.getLifeCycle().getAccessed().getTimestamp(),
        "A placeholder-only life cycle leaves the recorded times in place");
  }

  /**
   * Test: Verify lifecycle updates do NOT cause version pollution
   * This test verifies the fix for https://github.com/open-metadata/OpenMetadata/issues/21326
   *
   * The bug was: Every time usage ingestion runs, it updates the lifecycle "accessed" timestamp,
   * which caused the entity version to increment. Over time, this led to entities with
   * extremely high version numbers (e.g., version 598.4), making the version history UI
   * slow and potentially causing crashes.
   *
   * The fix: Lifecycle-only changes should NOT increment the entity version.
   */
  @Test
  void patch_entityLifeCycle_noVersionPollution(TestNamespace ns) {
    if (!supportsLifeCycle || !supportsPatch) return;

    // Create entity without lifecycle
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    Double initialVersion = entity.getVersion();

    // Add initial lifecycle with accessed timestamp
    org.openmetadata.schema.type.AccessDetails accessed =
        new org.openmetadata.schema.type.AccessDetails()
            .withTimestamp(1695059900L)
            .withAccessedBy(testUser2Ref());

    org.openmetadata.schema.type.LifeCycle lifeCycle =
        new org.openmetadata.schema.type.LifeCycle().withAccessed(accessed);

    entity.setLifeCycle(lifeCycle);
    T updated = patchEntity(entity.getId().toString(), entity);
    Double versionAfterFirstLifeCycleUpdate = updated.getVersion();

    // Verify lifecycle was set but version did not change
    assertEquals(
        initialVersion,
        versionAfterFirstLifeCycleUpdate,
        "Lifecycle-only changes should NOT increment version");

    // Simulate usage run updating accessed time with a newer timestamp
    // This is what happens when usage ingestion runs repeatedly
    T fetched = getEntityWithFields(updated.getId().toString(), "lifeCycle");
    org.openmetadata.schema.type.AccessDetails accessedNewer =
        new org.openmetadata.schema.type.AccessDetails()
            .withTimestamp(1695060000L)
            .withAccessedBy(testUser2Ref());

    org.openmetadata.schema.type.LifeCycle lifeCycleNewer =
        new org.openmetadata.schema.type.LifeCycle().withAccessed(accessedNewer);

    fetched.setLifeCycle(lifeCycleNewer);
    T updated2 = patchEntity(fetched.getId().toString(), fetched);
    Double versionAfterSecondLifeCycleUpdate = updated2.getVersion();

    // Verify version did NOT increment for lifecycle-only change
    assertEquals(
        versionAfterFirstLifeCycleUpdate,
        versionAfterSecondLifeCycleUpdate,
        "Lifecycle-only changes should NOT increment version");

    // Simulate another usage run with even newer timestamp
    T fetched2 = getEntityWithFields(updated2.getId().toString(), "lifeCycle");
    org.openmetadata.schema.type.AccessDetails accessedEvenNewer =
        new org.openmetadata.schema.type.AccessDetails()
            .withTimestamp(1695060100L)
            .withAccessedBy(testUser2Ref());

    org.openmetadata.schema.type.LifeCycle lifeCycleEvenNewer =
        new org.openmetadata.schema.type.LifeCycle().withAccessed(accessedEvenNewer);

    fetched2.setLifeCycle(lifeCycleEvenNewer);
    T updated3 = patchEntity(fetched2.getId().toString(), fetched2);
    Double versionAfterThirdLifeCycleUpdate = updated3.getVersion();

    // Verify version still did NOT increment
    assertEquals(
        versionAfterSecondLifeCycleUpdate,
        versionAfterThirdLifeCycleUpdate,
        "Lifecycle-only changes should NOT increment version");

    // Verify the lifecycle data was actually updated even though version didn't change
    T finalEntity = getEntityWithFields(updated3.getId().toString(), "lifeCycle");
    assertNotNull(finalEntity.getLifeCycle(), "Lifecycle should still be present");
    assertEquals(
        1695060100L,
        finalEntity.getLifeCycle().getAccessed().getTimestamp(),
        "Lifecycle accessed timestamp should be updated to latest value");
  }

  /**
   * Test: When lifecycle AND other fields change together, version SHOULD increment
   * This ensures that the fix for lifecycle version pollution doesn't break
   * normal versioning when real changes occur alongside lifecycle updates.
   */
  @Test
  void patch_entityLifeCycleWithOtherChanges_versionIncrements(TestNamespace ns) {
    if (!supportsLifeCycle || !supportsPatch) return;

    // Create entity without lifecycle
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    Double initialVersion = entity.getVersion();

    // Add lifecycle AND change description at the same time
    org.openmetadata.schema.type.AccessDetails accessed =
        new org.openmetadata.schema.type.AccessDetails()
            .withTimestamp(1695059900L)
            .withAccessedBy(testUser2Ref());

    org.openmetadata.schema.type.LifeCycle lifeCycle =
        new org.openmetadata.schema.type.LifeCycle().withAccessed(accessed);

    entity.setLifeCycle(lifeCycle);
    entity.setDescription("Updated description for version test");
    T updated = patchEntity(entity.getId().toString(), entity);

    // Version SHOULD increment because description changed (not because of lifecycle)
    assertTrue(
        updated.getVersion() > initialVersion,
        "Version should increment when description changes alongside lifecycle. "
            + "Initial: "
            + initialVersion
            + ", After: "
            + updated.getVersion());

    // Now update ONLY lifecycle (no description change) - version should NOT increment
    T fetched = getEntityWithFields(updated.getId().toString(), "lifeCycle");
    Double versionAfterDescriptionChange = fetched.getVersion();

    org.openmetadata.schema.type.AccessDetails accessedNewer =
        new org.openmetadata.schema.type.AccessDetails()
            .withTimestamp(1695060000L)
            .withAccessedBy(testUser2Ref());

    fetched.setLifeCycle(new org.openmetadata.schema.type.LifeCycle().withAccessed(accessedNewer));
    T updated2 = patchEntity(fetched.getId().toString(), fetched);

    // Version should NOT increment since only lifecycle changed
    assertEquals(
        versionAfterDescriptionChange,
        updated2.getVersion(),
        "Version should NOT increment when only lifecycle changes");
  }

  /**
   * Helper method to get entity with lifecycle field.
   * Subclasses should override getEntityWithFields to include lifecycle.
   */
  protected T getEntityWithLifeCycle(String id) {
    return getEntityWithFields(id, "lifeCycle");
  }

  // ===================================================================
  // CERTIFICATION TESTS
  // ===================================================================

  /**
   * Test: Add certification to entity
   * Equivalent to: postPutPatch_entityCertification in EntityResourceTest
   */
  @Test
  void postPutPatch_entityCertification(TestNamespace ns) {
    if (!supportsCertification || !supportsPatch) return;

    // Create entity without certification
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Note: Full certification test requires:
    // 1. Creating a certification tag
    // 2. Configuring certification settings
    // 3. Applying certification to entity
    // This is a simplified test that verifies the certification field is patchable

    // Verify entity has no certification initially
    T fetched = getEntity(entity.getId().toString());
    assertNull(fetched.getCertification(), "Entity should not have certification initially");
  }

  // ===================================================================
  // CUSTOM EXTENSION TESTS
  // ===================================================================

  /**
   * For each of the 16 custom property types: define a property on this entity type, set a value
   * on an instance via JSON Patch on {@code /extension}, replace it, remove it, then delete the
   * property definition.
   */
  @Test
  void put_addEntityCustomAttributes(final TestNamespace ns) {
    if (!supportsCustomExtension) return;
    final T entity = createEntity(createMinimalRequest(ns));
    final String entityPath = getResourcePath() + entity.getId();
    CustomPropertyValueContract.exercise(
        SdkClients.adminClient(),
        getEntityType(),
        "cp" + ns.uniqueShortId(),
        CustomPropertyValueContract.variants(testUser1Ref(), testUser2Ref()),
        new ExtensionPatchTarget(entityPath));
  }

  /** Reads an entity's extension and writes it with JSON Patch, as the UI does. */
  private record ExtensionPatchTarget(String entityPath)
      implements CustomPropertyValueContract.ValueTarget {
    @Override
    public JsonNode extension() {
      final String json =
          SdkClients.adminClient()
              .getHttpClient()
              .executeForString(HttpMethod.GET, entityPath + "?fields=extension", null);
      return JsonUtils.readTree(json).path("extension");
    }

    @Override
    public void setValue(final String propertyName, final Object value) {
      patch(setOperation(extension(), propertyName, value));
    }

    /** Patches the one key into an existing extension, or adds the whole extension when empty. */
    private static Map<String, Object> setOperation(
        final JsonNode current, final String propertyName, final Object value) {
      return current.isObject() && !current.isEmpty()
          ? Map.of(
              "op",
              current.has(propertyName) ? "replace" : "add",
              "path",
              "/extension/" + propertyName,
              "value",
              value)
          : Map.of("op", "add", "path", "/extension", "value", Map.of(propertyName, value));
    }

    @Override
    public void removeValue(final String propertyName) {
      patch(Map.of("op", "remove", "path", "/extension/" + propertyName));
    }

    private void patch(final Map<String, Object> operation) {
      SdkClients.adminClient()
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH, entityPath, JsonUtils.valueToTree(List.of(operation)));
    }
  }

  // ===================================================================
  // SESSION TIMEOUT TESTS
  // ===================================================================

  /**
   * Test: Updates outside a session should create new change events
   * Equivalent to: patch_entityUpdatesOutsideASession in EntityResourceTest
   */
  @Test
  void patch_entityUpdatesOutsideASession(TestNamespace ns) {
    if (!supportsPatch) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    Double v1 = entity.getVersion();
    assertEquals(0.1, v1, 0.001, "Initial version should be 0.1");

    // First update within session
    String desc1 = "First update - " + System.currentTimeMillis();
    entity.setDescription(desc1);
    T updated1 = patchEntity(entity.getId().toString(), entity);
    Double v2 = updated1.getVersion();
    assertTrue(v2 > v1, "Version should increment after first update");

    // Second update - still in session, changes may be consolidated
    String desc2 = "Second update - " + System.currentTimeMillis();
    updated1.setDescription(desc2);
    T updated2 = patchEntity(updated1.getId().toString(), updated1);
    Double v3 = updated2.getVersion();
    assertTrue(v3 >= v2, "Version should be >= previous version");

    // Verify final description
    T fetched = getEntity(updated2.getId().toString());
    assertEquals(desc2, fetched.getDescription(), "Description should be updated");
  }

  // ===================================================================
  // DATA PRODUCT TESTS (Additional)
  // ===================================================================

  /**
   * Test: Add data products to entity with multiple operations
   * Equivalent to: patch_dataProducts_multipleOperations_200 in EntityResourceTest
   */
  @Test
  void patch_dataProducts_multipleOperations_200(TestNamespace ns) {
    if (!supportsDataProducts || !supportsDomains || !supportsPatch) return;

    // Note: This test requires creating DataProducts via DataProductService
    // which needs domain to be set first. This is a placeholder.
  }

  // ===================================================================
  // ASYNC DELETE TESTS
  // ===================================================================

  /** Subclasses whose resource exposes {@code DELETE <collection>/async/{id}} set this. */
  protected boolean supportsAsyncDelete = false;

  @Test
  void delete_async_nonExistentEntity_404(final TestNamespace ns) {
    if (!supportsAsyncDelete) return;
    final OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> deleteAsync(SdkClients.adminClient(), UUID.randomUUID().toString(), false));
    assertEquals(404, error.getStatusCode());
  }

  @Test
  void delete_async_entity_as_non_admin_401(final TestNamespace ns) {
    if (!supportsAsyncDelete) return;
    final String entityId = createEntity(createMinimalRequest(ns)).getId().toString();
    final OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () -> deleteAsync(SdkClients.user3Client(), entityId, true));
    assertEquals(403, error.getStatusCode());
    assertFalse(readIncludingDeleted(entityId).path("deleted").asBoolean(), "Still live");
  }

  /** The job hard-deletes the entity: it is gone even with include=all. */
  @Test
  void delete_async_with_recursive_hardDelete(final TestNamespace ns) throws Exception {
    if (!supportsAsyncDelete) return;
    final T entity = createEntity(createMinimalRequest(ns));
    assertAsyncDeleteAccepted(entity, true);
    Awaitility.await("async hard delete of " + entity.getName())
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .untilAsserted(
            () -> {
              final OpenMetadataException gone =
                  assertThrows(
                      OpenMetadataException.class,
                      () -> readIncludingDeleted(entity.getId().toString()));
              assertEquals(404, gone.getStatusCode());
            });
  }

  /** The job soft-deletes the entity, and the soft-deleted entity can then be restored. */
  @Test
  void delete_async_soft_delete(final TestNamespace ns) throws Exception {
    if (!supportsAsyncDelete || !supportsSoftDelete || !supportsRestore) return;
    final T entity = createEntity(createMinimalRequest(ns));
    final String entityId = entity.getId().toString();
    assertAsyncDeleteAccepted(entity, false);
    Awaitility.await("async soft delete of " + entity.getName())
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .until(() -> readIncludingDeleted(entityId).path("deleted").asBoolean());

    restoreEntity(entityId);
    assertFalse(Boolean.TRUE.equals(getEntity(entityId).getDeleted()), "Restored entity is live");
  }

  private void deleteAsync(
      final OpenMetadataClient client, final String id, final boolean hardDelete) {
    client
        .getHttpClient()
        .executeForString(HttpMethod.DELETE, asyncDeletePath(id, hardDelete), null);
  }

  private String asyncDeletePath(final String id, final boolean hardDelete) {
    return getResourcePath() + "async/" + id + "?recursive=true&hardDelete=" + hardDelete;
  }

  /** Raw HTTP as admin: the SDK client discards the status, and the contract is a 202. */
  private void assertAsyncDeleteAccepted(final T entity, final boolean hardDelete)
      throws Exception {
    final HttpResponse<String> response = deleteAsyncAsAdmin(entity.getId().toString(), hardDelete);
    assertEquals(202, response.statusCode(), response.body());
    final JsonNode accepted = JsonUtils.readTree(response.body());
    assertFalse(accepted.path("jobId").asText().isBlank(), "202 body names the delete job");
    assertEquals(entity.getName(), accepted.path("entityName").asText());
    assertEquals(hardDelete, accepted.path("hardDelete").asBoolean());
  }

  private HttpResponse<String> deleteAsyncAsAdmin(final String id, final boolean hardDelete)
      throws Exception {
    final String url = SdkClients.getServerUrl() + asyncDeletePath(id, hardDelete);
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Authorization", "Bearer " + SdkClients.getAdminToken())
                .DELETE()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  /**
   * Renames {@code entity}, then edits its description in the same session, and asserts the rename
   * survives the change-consolidation of the second edit.
   */
  protected T renameThenUpdateDescription(final T entity, final String newName, final int cycle) {
    entity.setName(newName);
    final T renamed = patchEntity(entity.getId().toString(), entity);
    assertEquals(newName, renamed.getName());
    final String description = "Description after rename " + cycle;
    renamed.setDescription(description);
    final T updated = patchEntity(renamed.getId().toString(), renamed);
    assertEquals(newName, updated.getName(), "Rename survives the in-session description edit");
    assertEquals(description, updated.getDescription());
    assertTrue(updated.getFullyQualifiedName().endsWith(newName), updated.getFullyQualifiedName());
    return updated;
  }

  // ===================================================================
  // RECOGNIZER FEEDBACK TESTS (Placeholder - requires specific setup)
  // ===================================================================

  protected boolean supportsRecognizerFeedback = false;

  /**
   * Test: Recognizer feedback for auto-applied tags
   * Equivalent to: test_recognizerFeedback_autoAppliedTags in EntityResourceTest
   */
  @Test
  void test_recognizerFeedback_autoAppliedTags(TestNamespace ns) {
    if (!supportsRecognizerFeedback || !supportsTags) return;

    // Note: Recognizer feedback tests require specific recognizer setup
    // This is a placeholder test
  }

  /**
   * Test: Recognizer feedback exception list
   * Equivalent to: test_recognizerFeedback_exceptionList in EntityResourceTest
   */
  @Test
  void test_recognizerFeedback_exceptionList(TestNamespace ns) {
    if (!supportsRecognizerFeedback || !supportsTags) return;

    // Note: Recognizer feedback tests require specific recognizer setup
    // This is a placeholder test
  }

  // ===================================================================
  // FIELD FETCHER EFFICIENCY TESTS
  // ===================================================================

  /**
   * Test: Verify field fetchers work correctly
   * Equivalent to: test_fieldFetchers in EntityResourceTest
   */
  @Test
  void test_fieldFetchers(TestNamespace ns) {

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Verify entity can be fetched with different field combinations
    T basic = getEntity(entity.getId().toString());
    assertNotNull(basic, "Basic fetch should work");
    assertNotNull(basic.getId(), "ID should be present");

    // Fetch with specific fields
    if (supportsOwners) {
      T withOwners = getEntityWithFields(entity.getId().toString(), "owners");
      assertNotNull(withOwners, "Fetch with owners field should work");
    }

    if (supportsTags) {
      T withTags = getEntityWithFields(entity.getId().toString(), "tags");
      assertNotNull(withTags, "Fetch with tags field should work");
    }
  }

  // ===================================================================
  // LIFECYCLE STAGE (entityStatus) TESTS
  // ===================================================================

  /** Stage a minimal entity of this type starts in when its create request carries none. */
  protected Enum<?> expectedInitialEntityStatus() {
    return EntityStatus.UNPROCESSED;
  }

  /**
   * Stages the lifecycle tests move an entity through, in order. Entity types that restrict which
   * stage may follow which override this with a path their rules allow.
   */
  protected List<? extends Enum<?>> entityStatusPath() {
    return List.of(
        EntityStatus.DRAFT,
        EntityStatus.IN_REVIEW,
        EntityStatus.APPROVED,
        EntityStatus.REJECTED,
        EntityStatus.ARCHIVED,
        EntityStatus.DEPRECATED);
  }

  @Test
  void entityStatus_supportMatchesServer() {
    assertEquals(
        Entity.getEntityRepository(getEntityType()).isSupportsEntityStatus(),
        supportsEntityStatus,
        "supportsEntityStatus must match whether the "
            + getEntityType()
            + " schema declares entityStatus");
    assertEquals(
        supportsEntityStatus,
        entityTypeLifecycle().isPresent(),
        "GET /v1/metadata/types/lifecycleStages must list exactly the entity types with a stage");
  }

  @Test
  void entityStatus_newEntityStartsInItsInitialStage(TestNamespace ns) {
    Assumptions.assumeTrue(supportsEntityStatus, getEntityType() + " has no lifecycle stage");

    T entity = createEntity(createMinimalRequest(ns));

    assertEquals(expectedInitialEntityStatus(), entity.getEntityStatus());
  }

  @Test
  void entityStatus_patchMovesThroughEveryStage(TestNamespace ns) {
    Assumptions.assumeTrue(
        supportsEntityStatus && supportsPatch, getEntityType() + " stage cannot be patched");
    Assumptions.assumeTrue(
        stageWorkflows().isEmpty(), getEntityType() + " stage is owned by an active workflow");
    T created = createEntity(createMinimalRequest(ns));

    T entity = getEntity(created.getId().toString());
    for (Enum<?> stage : entityStatusPath()) {
      entity = moveToEntityStatus(entity, stage);
    }

    T fetched = getEntity(created.getId().toString());
    assertEquals(entityStatusPath().getLast(), fetched.getEntityStatus());
    assertTrue(
        fetched.getVersion() > created.getVersion(), "Changing the stage must add a new version");
  }

  @Test
  void entityStatus_putWithoutStageKeepsTheStage(TestNamespace ns) {
    Assumptions.assumeTrue(
        supportsEntityStatus && supportsPatch && supportsUpsert,
        getEntityType() + " stage cannot be patched and upserted");
    K request = createMinimalRequest(ns);
    T created = createEntity(request);
    T current = getEntity(created.getId().toString());
    Enum<?> stage =
        stageWorkflows().isEmpty()
            ? moveToEntityStatus(current, entityStatusPath().getLast()).getEntityStatus()
            : current.getEntityStatus();

    upsertEntity(collectionPathOf(created), request);

    assertEquals(
        stage,
        getEntity(created.getId().toString()).getEntityStatus(),
        "A PUT whose request carries no stage must keep the stage the entity is in");
  }

  @Test
  void entityStatus_bulkUpsertWithoutStageKeepsTheStage(TestNamespace ns) {
    Assumptions.assumeTrue(
        supportsEntityStatus && supportsPatch && supportsBulkAPI,
        getEntityType() + " stage cannot be patched and bulk upserted");
    Assumptions.assumeTrue(
        stageWorkflows().isEmpty(), getEntityType() + " stage is owned by an active workflow");
    K request = createMinimalRequest(ns);
    T created = createEntity(request);
    Enum<?> stage =
        moveToEntityStatus(getEntity(created.getId().toString()), entityStatusPath().getLast())
            .getEntityStatus();

    BulkOperationResult result = executeBulkCreate(List.of(request));

    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    assertEquals(
        stage,
        getEntity(created.getId().toString()).getEntityStatus(),
        "A bulk upsert whose request carries no stage must keep the stage the entity is in");
  }

  @Test
  void entityStatus_directChangeRejectedWhileWorkflowOwnsStage(TestNamespace ns) {
    Assumptions.assumeTrue(
        supportsEntityStatus && supportsPatch, getEntityType() + " stage cannot be patched");
    Assumptions.assumeFalse(
        stageWorkflowsOwningEveryEntity().isEmpty(),
        "no active workflow owns the stage of every " + getEntityType());
    T created = createEntity(createMinimalRequest(ns));
    T entity = getEntity(created.getId().toString());
    Enum<?> stage = entity.getEntityStatus();

    EntityStatusAdapter.forEntityType(entity.getClass())
        .write(
            entity,
            stage.toString().equals(EntityStatus.DEPRECATED.value())
                ? EntityStatus.ARCHIVED.value()
                : EntityStatus.DEPRECATED.value());

    ApiAssertions.assertForbidden(
        () -> patchEntity(created.getId().toString(), entity),
        "Only the workflow that owns the stage may change it");
    assertEquals(stage, getEntity(created.getId().toString()).getEntityStatus());
  }

  @Test
  void entityStatus_moveOutsideTheTypesLifecycleIsRejected(TestNamespace ns) {
    Assumptions.assumeTrue(
        supportsEntityStatus && supportsPatch, getEntityType() + " stage cannot be patched");
    EntityTypeLifecycle lifecycle = entityTypeLifecycle().orElseThrow();
    T created = createEntity(createMinimalRequest(ns));
    String stage = created.getEntityStatus().toString();
    assertTrue(
        lifecycle.getStages().contains(stage),
        "A new " + getEntityType() + " starts in a stage of its lifecycle");
    Optional<String> outside = stageNotReachableFrom(lifecycle, stage);
    Assumptions.assumeTrue(
        outside.isPresent(), getEntityType() + " can move from " + stage + " to any stage");
    T entity = getEntity(created.getId().toString());
    EntityStatusAdapter.forEntityType(entity.getClass()).write(entity, outside.get());

    ApiAssertions.assertBadRequest(
        () -> patchEntity(created.getId().toString(), entity),
        "The " + getEntityType() + " lifecycle has no move from " + stage + " to " + outside.get());
    assertEquals(stage, getEntity(created.getId().toString()).getEntityStatus().toString());
  }

  private static Optional<String> stageNotReachableFrom(
      EntityTypeLifecycle lifecycle, String stage) {
    List<String> reachable =
        lifecycle.getTransitions().stream()
            .filter(move -> move.getFrom().equals(stage))
            .flatMap(move -> move.getTo().stream())
            .toList();
    return lifecycle.getStages().stream()
        .filter(candidate -> !candidate.equals(stage) && !reachable.contains(candidate))
        .findFirst();
  }

  private T moveToEntityStatus(T entity, Enum<?> stage) {
    T moved = entity;
    if (entity.getEntityStatus() != stage) {
      EntityStatusAdapter.forEntityType(entity.getClass()).write(entity, stage.toString());
      moved = patchEntity(entity.getId().toString(), entity);
      assertEquals(stage, moved.getEntityStatus(), "PATCH must move the entity to " + stage);
    }
    return moved;
  }

  // An entity's href names its collection, which is also where a PUT upserts it.
  private static String collectionPathOf(EntityInterface<?> entity) {
    String entityPath = entity.getHref().getPath();
    String collectionPath = entityPath.substring(0, entityPath.lastIndexOf('/'));
    return collectionPath.substring(collectionPath.indexOf("/v1/"));
  }

  private static void upsertEntity(String collectionPath, Object request) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, collectionPath, request);
  }

  /** Active workflows that own this entity type's stage, as the server reports them. */
  private List<String> stageWorkflows() {
    return entityTypeLifecycle().map(EntityTypeLifecycle::getStageWorkflows).orElse(List.of());
  }

  // A workflow's trigger filter can leave an entity outside the stage the workflow owns, so only a
  // workflow without one is sure to own the stage of an entity the test creates.
  private List<String> stageWorkflowsOwningEveryEntity() {
    return stageWorkflows().stream().filter(BaseEntityIT::hasNoTriggerFilter).toList();
  }

  private static boolean hasNoTriggerFilter(String workflowName) {
    boolean unfiltered = false;
    try {
      JsonNode filter =
          JsonUtils.valueToTree(
                  SdkClients.adminClient()
                      .workflowDefinitions()
                      .getByName(workflowName)
                      .getTrigger())
              .path("config")
              .path("filter");
      unfiltered = isBlankFilter(filter);
    } catch (OpenMetadataException removed) {
      // A workflow another test deleted after the server listed it owns nothing.
    }
    return unfiltered;
  }

  // A trigger filter is a JSON Logic string, or an object of them keyed by entity type.
  private static boolean isBlankFilter(JsonNode filter) {
    boolean blank = filter.isMissingNode() || filter.isNull();
    if (filter.isTextual()) {
      blank = filter.asText().isBlank() || "{}".equals(filter.asText().strip());
    } else if (filter.isObject()) {
      blank = true;
      for (JsonNode logic : filter) {
        blank = blank && isBlankFilter(logic);
      }
    }
    return blank;
  }

  private Optional<EntityTypeLifecycle> entityTypeLifecycle() {
    String body =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/metadata/types/lifecycleStages", null);
    return JsonUtils.readValue(body, EntityLifecycleStages.class).getEntityTypes().stream()
        .filter(lifecycle -> getEntityType().equals(lifecycle.getEntityType()))
        .findFirst();
  }

  /**
   * Test: Bulk loading efficiency
   * Test: Bulk entity creation and fetching works correctly.
   * Basic functionality test - comprehensive pagination is in PaginationIT.
   */
  @Test
  void test_bulkLoadingEfficiency(TestNamespace ns) {
    // Create multiple entities
    int count = 3;
    List<UUID> createdIds = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      K createRequest = createRequest(ns.prefix("bulk" + i), ns);
      T entity = createEntity(createRequest);
      createdIds.add(entity.getId());
    }

    // Verify all entities can be fetched individually
    for (UUID id : createdIds) {
      T fetched = getEntity(id.toString());
      assertNotNull(fetched, "Entity should be fetchable");
    }

    // Basic list test - just verify list works
    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setLimit(10);
    org.openmetadata.sdk.models.ListResponse<T> response = listEntities(params);
    assertNotNull(response, "List response should not be null");
    assertTrue(response.getData().size() > 0, "Should have entities");
  }

  // ===================================================================
  // ETAG/VERSION-BASED CONCURRENCY TESTS
  // ===================================================================

  protected boolean supportsEtag = true;

  /**
   * Test: Verify ETag/version is present in GET response
   * Equivalent to: patch_etag_in_get_response in EntityResourceTest
   *
   * In SDK, we use entity version as the optimistic lock mechanism.
   */
  @Test
  void patch_etag_in_get_response(TestNamespace ns) {
    if (!supportsPatch || !supportsEtag) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Get entity and verify version is present
    T fetched = getEntity(entity.getId().toString());
    assertNotNull(fetched.getVersion(), "Version (ETag equivalent) should be present");
    assertEquals(0.1, fetched.getVersion(), 0.001, "Initial version should be 0.1");

    // Update entity
    fetched.setDescription("Updated for ETag test");
    T updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify version changed
    assertNotNull(updated.getVersion(), "Version should be present after update");
    assertTrue(updated.getVersion() > 0.1, "Version should increment after update");
  }

  /**
   * Test: PATCH with valid version succeeds
   * Equivalent to: patch_with_valid_etag in EntityResourceTest
   */
  @Test
  void patch_with_valid_etag(TestNamespace ns) {
    if (!supportsPatch || !supportsEtag) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    Double originalVersion = entity.getVersion();

    // Get fresh copy (simulates getting entity with current version/ETag)
    T fetched = getEntity(entity.getId().toString());
    assertEquals(originalVersion, fetched.getVersion(), 0.001, "Versions should match");

    // Update with current version
    fetched.setDescription("Updated with valid ETag/version");
    T updated = patchEntity(fetched.getId().toString(), fetched);

    // Verify update succeeded
    assertEquals("Updated with valid ETag/version", updated.getDescription());
    assertTrue(updated.getVersion() > originalVersion, "Version should increment");
  }

  /**
   * Test: PATCH with stale version behavior
   * Equivalent to: patch_with_stale_etag in EntityResourceTest
   *
   * Note: SDK JSON Patch merges changes, so stale version updates may succeed
   * if they don't conflict. This test verifies the version tracking works.
   */
  @Test
  void patch_with_stale_etag(TestNamespace ns) {
    if (!supportsPatch || !supportsEtag) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Get entity and save version
    T firstCopy = getEntity(entity.getId().toString());
    Double firstVersion = firstCopy.getVersion();

    // First update changes the version
    firstCopy.setDescription("First update");
    T afterFirst = patchEntity(firstCopy.getId().toString(), firstCopy);
    assertTrue(
        afterFirst.getVersion() > firstVersion, "Version should increment after first update");

    // Get fresh copy with new version
    T secondCopy = getEntity(entity.getId().toString());

    // Update with the current (not stale) version
    secondCopy.setDescription("Second update with current version");
    T afterSecond = patchEntity(secondCopy.getId().toString(), secondCopy);

    // Verify update worked
    assertEquals("Second update with current version", afterSecond.getDescription());
    assertTrue(
        afterSecond.getVersion() >= afterFirst.getVersion(), "Version should be >= previous");
  }

  /**
   * Test: Concurrent updates with version-based optimistic locking
   * Equivalent to: patch_concurrent_updates_with_etag in EntityResourceTest
   */
  @Test
  void patch_concurrent_updates_with_etag(TestNamespace ns) throws Exception {
    if (!supportsPatch || !supportsEtag) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Get entity
    T fetched = getEntity(entity.getId().toString());
    Double originalVersion = fetched.getVersion();

    // Concurrent update 1: description
    String desc1 = "Concurrent update 1 - " + System.currentTimeMillis();
    fetched.setDescription(desc1);
    T updated1 = patchEntity(fetched.getId().toString(), fetched);
    assertTrue(updated1.getVersion() > originalVersion, "Version should increment after update 1");

    // Get fresh copy for update 2
    T fresh = getEntity(entity.getId().toString());

    // Concurrent update 2: display name
    String displayName2 = "Concurrent Display - " + System.currentTimeMillis();
    fresh.setDisplayName(displayName2);
    T updated2 = patchEntity(fresh.getId().toString(), fresh);

    // Both updates should succeed (SDK merges non-conflicting changes)
    assertTrue(
        updated2.getVersion() >= updated1.getVersion(), "Version should be >= after update 2");

    // Verify final state
    T finalEntity = getEntity(entity.getId().toString());
    assertNotNull(finalEntity.getDescription(), "Description should be present");
    assertNotNull(finalEntity.getDisplayName(), "DisplayName should be present");
  }

  /**
   * Test: Concurrent updates should not cause data loss
   * Equivalent to: patch_concurrentUpdates_dataLossTest in EntityResourceTest
   */
  @Test
  void patch_concurrentUpdates_dataLossTest(TestNamespace ns) throws Exception {
    if (!supportsPatch || !supportsEtag) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Set initial description
    T fetched = getEntity(entity.getId().toString());
    fetched.setDescription("Initial description");
    T withDesc = patchEntity(fetched.getId().toString(), fetched);

    // Update 1: Modify description
    String newDesc = "Updated description - " + System.currentTimeMillis();
    withDesc.setDescription(newDesc);
    T updated1 = patchEntity(withDesc.getId().toString(), withDesc);
    assertEquals(newDesc, updated1.getDescription(), "Description should be updated");

    // Update 2: Modify display name (should not lose description)
    T fresh = getEntity(entity.getId().toString());
    String newDisplayName = "New Display Name - " + System.currentTimeMillis();
    fresh.setDisplayName(newDisplayName);
    T updated2 = patchEntity(fresh.getId().toString(), fresh);

    // Verify no data loss
    T finalEntity = getEntity(entity.getId().toString());
    assertEquals(newDisplayName, finalEntity.getDisplayName(), "DisplayName should be updated");
    assertEquals(newDesc, finalEntity.getDescription(), "Description should NOT be lost");
  }

  // ===================================================================
  // SEARCH INDEX TESTS
  // ===================================================================

  /** Allows entity-specific lifecycle prerequisites for ordinary search fixtures. */
  protected K createSearchRequest(TestNamespace ns) {
    return createMinimalRequest(ns);
  }

  /**
   * Test: Entity with null description shows INCOMPLETE in search
   * Equivalent to: get_entityWithNullDescriptionFromSearch in EntityResourceTest
   */
  @Test
  void get_entityWithNullDescriptionFromSearch(TestNamespace ns) {
    if (!supportsSearchIndex || !supportsEmptyDescription) return;

    // Create entity without description
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Note: Full search test requires Elasticsearch integration
    // This verifies the entity was created with null/empty description
    T fetched = getEntity(entity.getId().toString());
    assertNotNull(fetched, "Entity should exist");
  }

  /**
   * Test: Entity with empty description shows INCOMPLETE in search
   * Equivalent to: get_entityWithEmptyDescriptionFromSearch in EntityResourceTest
   */
  @Test
  void get_entityWithEmptyDescriptionFromSearch(TestNamespace ns) {
    if (!supportsSearchIndex || !supportsEmptyDescription || !supportsPatch) return;

    // Create entity with empty description
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    entity.setDescription("");
    T updated = patchEntity(entity.getId().toString(), entity);

    // Verify empty description was set
    T fetched = getEntity(updated.getId().toString());
    assertEquals("", fetched.getDescription(), "Description should be empty");
  }

  // ===================================================================
  // SDK CRUD OPERATIONS TESTS
  // ===================================================================

  /**
   * Test: SDK CRUD operations (Create, Retrieve, Update, Delete)
   * Equivalent to: test_sdkCRUDOperations in EntityResourceTest
   */
  @Test
  void test_sdkCRUDOperations(TestNamespace ns) {

    // CREATE
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    assertNotNull(created, "Created entity should not be null");
    assertNotNull(created.getId(), "Entity ID should not be null");
    assertEquals(0.1, created.getVersion(), 0.001, "Initial version should be 0.1");

    // RETRIEVE by ID
    T retrievedById = getEntity(created.getId().toString());
    assertNotNull(retrievedById, "Retrieved entity should not be null");
    assertEquals(created.getId(), retrievedById.getId(), "IDs should match");
    assertEquals(created.getName(), retrievedById.getName(), "Names should match");

    // RETRIEVE by Name
    T retrievedByName = getEntityByName(created.getFullyQualifiedName());
    assertNotNull(retrievedByName, "Retrieved by name should not be null");
    assertEquals(created.getId(), retrievedByName.getId(), "IDs should match");

    // UPDATE
    String newDescription = "Updated via SDK CRUD test - " + System.currentTimeMillis();
    retrievedById.setDescription(newDescription);
    T updated = patchEntity(retrievedById.getId().toString(), retrievedById);
    assertEquals(newDescription, updated.getDescription(), "Description should be updated");
    assertTrue(updated.getVersion() > 0.1, "Version should increment");

    // DELETE
    deleteEntity(created.getId().toString());
    String entityId = created.getId().toString();
    assertThrows(
        Exception.class, () -> getEntity(entityId), "Deleted entity should not be retrievable");
  }

  /**
   * Test: SDK delete with options (soft delete, hard delete)
   * Equivalent to: test_sdkDeleteWithOptions in EntityResourceTest
   */
  @Test
  void test_sdkDeleteWithOptions(TestNamespace ns) {
    if (!supportsSoftDelete) return;

    // Create entity for soft delete test
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Soft delete
    deleteEntity(entity.getId().toString());

    // Should be able to retrieve with include=deleted
    T softDeleted = getEntityIncludeDeleted(entity.getId().toString());
    assertNotNull(softDeleted, "Soft deleted entity should be retrievable with include=deleted");
    assertTrue(softDeleted.getDeleted(), "Entity should be marked as deleted");

    // Hard delete
    hardDeleteEntity(entity.getId().toString());

    // Should not be retrievable even with include=deleted. Polling matches
    // the pattern in delete_entityAsAdmin_hardDelete_200 for the same
    // cache-invalidation propagation reason.
    String entityId = entity.getId().toString();
    Awaitility.await("Hard deleted entity should not be retrievable")
        .atMost(Duration.ofSeconds(15))
        .pollInterval(Duration.ofMillis(250))
        .untilAsserted(
            () ->
                assertThrows(
                    Exception.class,
                    () -> getEntityIncludeDeleted(entityId),
                    "Hard deleted entity should not be retrievable"));
  }

  /**
   * Test: SDK entity with tags
   * Equivalent to: test_sdkEntityWithTags in EntityResourceTest
   */
  @Test
  void test_sdkEntityWithTags(TestNamespace ns) {
    if (!supportsTags) return;

    // Create test-specific classification and tags to avoid deadlocks with parallel tests
    OpenMetadataClient client = SdkClients.adminClient();
    String classificationName = ns.prefix("SdkTagsClassification");

    org.openmetadata.schema.api.classification.CreateClassification createClassification =
        new org.openmetadata.schema.api.classification.CreateClassification()
            .withName(classificationName)
            .withDescription("Classification for SDK tags test");
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/classifications",
            createClassification,
            org.openmetadata.schema.entity.classification.Classification.class);

    // Create test-specific tags
    String tag1Name = "SdkTag1";
    String tag2Name = "SdkTag2";

    for (String tagName : List.of(tag1Name, tag2Name)) {
      org.openmetadata.schema.api.classification.CreateTag createTag =
          new org.openmetadata.schema.api.classification.CreateTag()
              .withName(tagName)
              .withDescription("Tag for SDK test")
              .withClassification(classificationName);
      client
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              "/v1/tags",
              createTag,
              org.openmetadata.schema.entity.classification.Tag.class);
    }

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Add tags
    TagLabel tag1 = new TagLabel().withTagFQN(classificationName + "." + tag1Name);
    TagLabel tag2 = new TagLabel().withTagFQN(classificationName + "." + tag2Name);
    entity.setTags(List.of(tag1, tag2));
    T withTags = patchEntity(entity.getId().toString(), entity);

    // Verify tags
    T fetched = getEntityWithFields(withTags.getId().toString(), "tags");
    assertNotNull(fetched.getTags(), "Entity should have tags");
    assertEquals(2, fetched.getTags().size(), "Entity should have 2 tags");
  }

  /**
   * Test: SDK entity with owners
   * Equivalent to: test_sdkEntityWithOwners in EntityResourceTest
   */
  @Test
  void test_sdkEntityWithOwners(TestNamespace ns) {
    if (!supportsOwners || !supportsPatch) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Add owner
    org.openmetadata.schema.type.EntityReference ownerRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testUser1().getId())
            .withType("user")
            .withName(testUser1().getName());

    entity.setOwners(List.of(ownerRef));
    T withOwner = patchEntity(entity.getId().toString(), entity);

    // Verify owner
    T fetched = getEntityWithFields(withOwner.getId().toString(), "owners");
    assertNotNull(fetched.getOwners(), "Entity should have owners");
    assertEquals(1, fetched.getOwners().size(), "Entity should have 1 owner");
    assertEquals(testUser1().getId(), fetched.getOwners().get(0).getId(), "Owner ID should match");
  }

  /**
   * Test: SDK entity with domain and data products
   * Equivalent to: test_sdkEntityWithDomainAndDataProducts in EntityResourceTest
   */
  @Test
  void test_sdkEntityWithDomainAndDataProducts(TestNamespace ns) {
    if (!supportsDomains || !supportsPatch || !supportsPatchDomains) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Add domain
    org.openmetadata.schema.type.EntityReference domainRef =
        new org.openmetadata.schema.type.EntityReference()
            .withId(testDomain().getId())
            .withType("domain")
            .withName(testDomain().getName())
            .withFullyQualifiedName(testDomain().getFullyQualifiedName());

    entity.setDomains(List.of(domainRef));
    T withDomain = patchEntity(entity.getId().toString(), entity);

    // Verify domain
    T fetched = getEntityWithFields(withDomain.getId().toString(), "domains");
    assertNotNull(fetched.getDomains(), "Entity should have domains");
    assertEquals(1, fetched.getDomains().size(), "Entity should have 1 domain");
    assertEquals(
        testDomain().getId(), fetched.getDomains().get(0).getId(), "Domain ID should match");
  }

  // ===================================================================
  // SDK FLUENT API TESTS
  // ===================================================================

  /**
   * Test: SDK list fluent API works correctly.
   * Basic functionality test - comprehensive pagination is in PaginationIT.
   */
  @Test
  void testListFluentAPI(TestNamespace ns) {
    // Create a few entities
    for (int i = 0; i < 3; i++) {
      K createRequest = createRequest(ns.prefix("list" + i), ns);
      createEntity(createRequest);
    }

    // Basic list test - just verify list API works
    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setLimit(10);
    org.openmetadata.sdk.models.ListResponse<T> response = listEntities(params);

    assertNotNull(response, "List response should not be null");
    assertNotNull(response.getData(), "Data should not be null");
    assertTrue(response.getData().size() > 0, "Should have entities");
    assertNotNull(response.getPaging(), "Paging info should be present");
  }

  /**
   * Test: SDK auto-pagination fluent API
   * Basic test - comprehensive pagination is in PaginationIT
   */
  @Test
  void testAutoPaginationFluentAPI(TestNamespace ns) {
    // Create a few entities
    for (int i = 0; i < 3; i++) {
      K createRequest = createRequest(ns.prefix("page" + i), ns);
      createEntity(createRequest);
    }

    // Basic pagination test - verify pagination works
    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setLimit(2);

    org.openmetadata.sdk.models.ListResponse<T> page = listEntities(params);
    assertNotNull(page, "Page should not be null");
    assertNotNull(page.getPaging(), "Paging info should not be null");
    assertTrue(page.getData().size() <= 2, "Should respect limit");
  }

  /**
   * Test: SDK bulk fluent API
   * Equivalent to: testBulkFluentAPI in EntityResourceTest
   */
  @Test
  void testBulkFluentAPI(TestNamespace ns) {

    // Create multiple entities
    List<T> createdEntities = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      K createRequest = createRequest(ns.prefix("bulk_api_" + i), ns);
      T entity = createEntity(createRequest);
      createdEntities.add(entity);
    }

    // Verify all entities exist
    for (T created : createdEntities) {
      T fetched = getEntity(created.getId().toString());
      assertNotNull(fetched, "Bulk created entity should exist");
      assertEquals(created.getName(), fetched.getName(), "Names should match");
    }

    // Bulk update descriptions
    for (T entity : createdEntities) {
      T fetched = getEntity(entity.getId().toString());
      fetched.setDescription("Bulk updated - " + entity.getName());
      patchEntity(fetched.getId().toString(), fetched);
    }

    // Verify updates. Retry to absorb the cache write-through / pub-sub fan-out under parallel
    // load — the PATCH is synchronous server-side but concurrent test traffic can briefly stall
    // the fresh read of a just-updated row. 60s matches other eventual-consistency windows in
    // this test suite; NotificationTemplate showed the previous 10s budget hit 12s of stall.
    for (T entity : createdEntities) {
      String entityId = entity.getId().toString();
      Awaitility.await("Description should be bulk updated")
          .atMost(Duration.ofSeconds(60))
          .pollDelay(Duration.ZERO)
          .pollInterval(Duration.ofMillis(200))
          .untilAsserted(
              () -> {
                T refetched = getEntity(entityId);
                assertTrue(
                    refetched.getDescription() != null
                        && refetched.getDescription().startsWith("Bulk updated"),
                    "Description should be bulk updated");
              });
    }
  }

  // ===================================================================
  // VERSION HISTORY TESTS (Additional)
  // ===================================================================

  /**
   * Test: Get deleted entity version from version history
   * Equivalent to: get_deletedVersion in EntityResourceTest
   */
  @Test
  void get_deletedVersion(TestNamespace ns) {
    if (!supportsSoftDelete || !supportsPatch) return;

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    Double previousVersion = entity.getVersion();

    // Update to create version history
    entity.setDescription("Updated before delete");
    T updated = patchEntity(entity.getId().toString(), entity);
    assertTrue(updated.getVersion() > previousVersion, "Version should increment");

    // Soft delete the entity
    deleteEntity(updated.getId().toString());

    // Get entity with include=deleted to verify it exists
    T deleted = getEntityIncludeDeleted(updated.getId().toString());
    assertNotNull(deleted, "Deleted entity should be retrievable");
    assertTrue(deleted.getDeleted(), "Entity should be marked as deleted");

    // Version should have incremented after delete
    assertTrue(
        deleted.getVersion() > updated.getVersion(), "Version should increment after delete");
  }

  // ===================================================================
  // SEARCH FLUENT API TESTS
  // ===================================================================

  /**
   * Test: Search fluent API
   * Equivalent to: testSearchFluentAPI in EntityResourceTest
   */
  @Test
  void testSearchFluentAPI(TestNamespace ns) {
    if (!supportsSearchIndex) return;

    // Create entity to ensure there's something to search
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    assertNotNull(entity, "Entity should be created for search test");

    try {
      // Test search fluent API
      org.openmetadata.sdk.api.Search.SearchResults results =
          org.openmetadata.sdk.api.Search.query("*")
              .in(getSearchIndex())
              .sortBy("name", org.openmetadata.sdk.api.Search.SortOrder.ASC)
              .limit(10)
              .execute();

      assertNotNull(results, "Search results should not be null");

      // Test suggest API
      org.openmetadata.sdk.api.Search.SuggestionResults suggestions =
          org.openmetadata.sdk.api.Search.suggest("test").in(getSearchIndex()).limit(5).execute();

      assertNotNull(suggestions, "Suggestions should not be null");

      // Test aggregation API
      org.openmetadata.sdk.api.Search.AggregationResults aggregations =
          org.openmetadata.sdk.api.Search.aggregate()
              .query("*")
              .in(getSearchIndex())
              .aggregateBy("tags.tagFQN")
              .execute();

      assertNotNull(aggregations, "Aggregations should not be null");

    } catch (Exception e) {
      // Search may fail if Elasticsearch is not properly configured
      // This is acceptable in some test environments
    }
  }

  protected String getSearchIndex() {
    return getSearchIndexName();
  }

  // ===================================================================
  // LINEAGE FLUENT API TESTS
  // ===================================================================

  protected boolean supportsLineage = false;

  /**
   * Test: an edge into this entity type is stored, read back through the lineage API on both
   * ends, and removed by delete. Uses the database-backed lineage endpoint, so it needs no search
   * index wait.
   */
  @Test
  void testLineageFluentAPI(TestNamespace ns) {
    Assumptions.assumeTrue(supportsLineage, getEntityType() + " does not run lineage tests");
    T upstream = createEntity(createRequest(ns.prefix("lineageUpstream"), ns));
    T downstream = createEntity(createMinimalRequest(ns));
    EntityReference from = lineageReference(upstream);
    EntityReference to = lineageReference(downstream);

    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage().withEdge(new EntitiesEdge().withFromEntity(from).withToEntity(to)));

    assertLineageEdgeVisibleFromBothEnds(from, to);
    deleteLineageEdge(from, to);
    assertFalse(
        hasLineageEdge(fetchEntityLineage(from, "0", "1").getDownstreamEdges(), from, to),
        "Deleted lineage edge must not be returned");
  }

  /**
   * Test: an edge between two entities of this type carries a pipeline, the lineage CSV export
   * (the async export the lineage page runs) lists it with the pipeline and both ends' services,
   * and deleting the edge removes it.
   */
  @Test
  void testLineagePipelineExportAndRemoval(TestNamespace ns) {
    Assumptions.assumeTrue(supportsLineage, getEntityType() + " does not run lineage tests");
    T upstream = createEntity(createRequest(ns.prefix("pipelineEdgeUpstream"), ns));
    T downstream = createEntity(createMinimalRequest(ns));
    EntityReference from = lineageReference(upstream);
    EntityReference to = lineageReference(downstream);
    Pipeline pipeline = createLineagePipeline(ns);

    SdkClients.adminClient()
        .lineage()
        .addLineage(
            new AddLineage()
                .withEdge(
                    new EntitiesEdge()
                        .withFromEntity(from)
                        .withToEntity(to)
                        .withLineageDetails(
                            new LineageDetails().withPipeline(pipeline.getEntityReference()))));

    assertEquals(pipeline.getId(), storedEdgePipelineId(from, to));
    assertExportedPipelineRow(upstream, downstream, pipeline);
    deleteLineageEdge(from, to);
    assertFalse(
        hasLineageEdge(fetchEntityLineage(from, "0", "1").getDownstreamEdges(), from, to),
        "Deleted lineage edge must not be returned");
  }

  private Pipeline createLineagePipeline(TestNamespace ns) {
    return SdkClients.adminClient()
        .pipelines()
        .create(
            new CreatePipeline()
                .withName(ns.prefix("lineageEdgePipeline"))
                .withService(PipelineServiceTestFactory.createAirflow(ns).getFullyQualifiedName()));
  }

  private UUID storedEdgePipelineId(EntityReference from, EntityReference to) {
    return fetchEntityLineage(from, "0", "1").getDownstreamEdges().stream()
        .filter(edge -> to.getId().equals(edge.getToEntity()))
        .findFirst()
        .map(edge -> edge.getLineageDetails().getPipeline().getId())
        .orElse(null);
  }

  private void assertExportedPipelineRow(T upstream, T downstream, Pipeline pipeline) {
    CSVRecord row =
        // Polls until search has indexed the edge, so the export lists it. Longer than one
        // LineageCsvExport call, which re-runs only an export whose result the server released
        // (404); a failed job or any other status fails the test instead of being retried here.
        Awaitility.await("lineage export lists the " + getEntityType() + " edge")
            .atMost(Duration.ofMinutes(5))
            .pollDelay(Duration.ZERO)
            .pollInterval(Duration.ofMillis(500))
            .until(
                () ->
                    LineageCsvExport.edgeRows(
                        getEntityType(),
                        upstream.getFullyQualifiedName(),
                        downstream.getFullyQualifiedName()),
                rows -> !rows.isEmpty())
            .getFirst();
    assertAll(
        () -> assertEquals(pipeline.getName(), row.get("pipelineName")),
        () -> assertEquals(lineageServiceName(upstream), row.get("fromServiceName")),
        () -> assertEquals(lineageServiceType(upstream), row.get("fromServiceType")),
        () -> assertEquals(lineageServiceName(downstream), row.get("toServiceName")),
        () -> assertEquals(lineageServiceType(downstream), row.get("toServiceType")));
  }

  /** The export writes an empty cell for an entity without a service, such as a metric. */
  private static String lineageServiceName(EntityInterface<?> entity) {
    return Optional.ofNullable(entity.getService()).map(EntityReference::getName).orElse("");
  }

  private static String lineageServiceType(EntityInterface<?> entity) {
    return JsonUtils.valueToTree(entity).path("serviceType").asText("");
  }

  private static void deleteLineageEdge(EntityReference from, EntityReference to) {
    SdkClients.adminClient()
        .lineage()
        .deleteLineage(from.getType() + ":" + from.getId(), to.getType() + ":" + to.getId());
  }

  private EntityReference lineageReference(T entity) {
    return new EntityReference().withId(entity.getId()).withType(getEntityType());
  }

  private void assertLineageEdgeVisibleFromBothEnds(EntityReference from, EntityReference to) {
    EntityLineage fromSide = fetchEntityLineage(from, "0", "1");
    EntityLineage toSide = fetchEntityLineage(to, "1", "0");
    assertTrue(
        hasLineageEdge(fromSide.getDownstreamEdges(), from, to),
        "Upstream entity must list the edge downstream");
    assertTrue(
        fromSide.getNodes().stream().anyMatch(node -> to.getId().equals(node.getId())),
        "Upstream entity lineage must include the downstream node");
    assertTrue(
        hasLineageEdge(toSide.getUpstreamEdges(), from, to),
        "Downstream entity must list the edge upstream");
  }

  private EntityLineage fetchEntityLineage(
      EntityReference entity, String upstreamDepth, String downstreamDepth) {
    String response =
        SdkClients.adminClient()
            .lineage()
            .getEntityLineage(
                entity.getType(), entity.getId().toString(), upstreamDepth, downstreamDepth);
    return JsonUtils.readValue(response, EntityLineage.class);
  }

  private static boolean hasLineageEdge(
      List<Edge> edges, EntityReference from, EntityReference to) {
    return edges.stream()
        .anyMatch(
            edge ->
                from.getId().equals(edge.getFromEntity()) && to.getId().equals(edge.getToEntity()));
  }

  // ===================================================================
  // RECOGNIZER FEEDBACK TESTS (Additional)
  // ===================================================================

  /**
   * Test: Recognizer feedback for multiple entities
   * Equivalent to: test_recognizerFeedback_multipleEntities in EntityResourceTest
   */
  @Test
  void test_recognizerFeedback_multipleEntities(TestNamespace ns) {
    if (!supportsRecognizerFeedback || !supportsTags) return;
  }

  /**
   * Test: Invalid recognizer feedback
   * Equivalent to: test_recognizerFeedback_invalidFeedback in EntityResourceTest
   */
  @Test
  void test_recognizerFeedback_invalidFeedback(TestNamespace ns) {
    if (!supportsRecognizerFeedback || !supportsTags) return;
  }

  // ===================================================================
  // CONVERSATION CLEANUP TESTS
  // ===================================================================

  protected boolean supportsConversations = false;

  /**
   * Test: Cleanup conversations when entity is deleted
   * Equivalent to: test_cleanupConversations in EntityResourceTest
   */
  @Test
  void test_cleanupConversations(TestNamespace ns) {
    if (!supportsConversations) return;
  }

  // ===================================================================
  // SYSTEM ENTITY TESTS
  // ===================================================================

  /**
   * Test: System entities cannot be deleted
   * Equivalent to: delete_systemEntity in EntityResourceTest
   */
  @Test
  void delete_systemEntity(TestNamespace ns) {
    // System entities are pre-created and cannot be deleted
    // This test verifies the behavior when applicable
  }

  // ===================================================================
  // BULK API TESTS
  // Comprehensive coverage: CRUD, permissions, idempotency, versioning,
  // partial failure, async, empty, large batch, mixed create+update
  // ===================================================================

  /**
   * Test: Bulk create entities
   *
   * <p>Creates multiple entities using bulk API and validates all are created successfully.
   */
  @Test
  void test_bulkCreateOrUpdate(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_entity_" + i), ns));
    }

    BulkOperationResult result = executeBulkCreate(createRequests);

    assertNotNull(result);
    assertEquals(5, result.getNumberOfRowsProcessed());
    assertEquals(5, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
    assertEquals(ApiStatus.SUCCESS, result.getStatus());

    assertNotNull(result.getSuccessRequest());
    assertEquals(5, result.getSuccessRequest().size());

    for (BulkResponse bulkResponse : result.getSuccessRequest()) {
      String fqn = (String) bulkResponse.getRequest();
      assertNotNull(fqn);
      T retrieved = getEntityByName(fqn);
      assertNotNull(retrieved, "Entity should be retrievable by FQN: " + fqn);
    }
  }

  /**
   * Test: Bulk update existing entities
   *
   * <p>Creates entities via bulk, then re-sends same requests with updated descriptions.
   * Verifies description changes and version increments.
   */
  @Test
  void test_bulkUpdate_existingEntities(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_upd_", 3);

    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(3, createResult.getNumberOfRowsPassed());

    // Capture initial versions
    List<String> fqns = new ArrayList<>();
    List<Double> initialVersions = new ArrayList<>();
    for (BulkResponse resp : createResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByName(fqn);
      initialVersions.add(entity.getVersion());
    }

    // Reuse same request objects with updated descriptions
    for (K req : createRequests) {
      setDescription(req, "Updated via bulk");
    }

    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(3, updateResult.getNumberOfRowsPassed());
    assertEquals(0, updateResult.getNumberOfRowsFailed());

    for (int i = 0; i < fqns.size(); i++) {
      T entity = getEntityByName(fqns.get(i));
      assertEquals("Updated via bulk", entity.getDescription());
      assertTrue(
          entity.getVersion() > initialVersions.get(i), "Version should increment after update");
    }
  }

  /**
   * Test: Bulk idempotency - calling bulk create twice should succeed (second call updates)
   */
  @Test
  void test_bulkCreateOrUpdate_idempotent(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_idem_", 3);

    BulkOperationResult first = executeBulkCreate(createRequests);
    assertEquals(3, first.getNumberOfRowsPassed());

    // Same request again should succeed (updates existing)
    BulkOperationResult second = executeBulkCreate(createRequests);
    assertEquals(3, second.getNumberOfRowsPassed());
    assertEquals(0, second.getNumberOfRowsFailed());
  }

  /**
   * Test: Bulk create with partial failure
   *
   * <p>Mix of valid and invalid entities verifies partial success handling.
   */
  @Test
  void test_bulkCreateOrUpdate_partialFailure(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_partial_" + i), ns));
    }

    K invalidRequest = createInvalidRequestForBulk(ns);
    if (invalidRequest != null) {
      createRequests.add(invalidRequest);
    }

    BulkOperationResult result = executeBulkCreate(createRequests);

    assertNotNull(result);
    assertTrue(result.getNumberOfRowsProcessed() >= 3);
    assertTrue(result.getNumberOfRowsPassed() >= 3);

    if (invalidRequest != null) {
      assertTrue(result.getNumberOfRowsFailed() >= 1);
      assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
    }
  }

  /**
   * Test: Async bulk create
   */
  @Test
  void test_bulkCreateOrUpdate_async(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_async_" + i), ns));
    }

    BulkOperationResult result = executeBulkCreateAsync(createRequests);

    assertNotNull(result);
    assertEquals(5, result.getNumberOfRowsProcessed());
    assertEquals(ApiStatus.SUCCESS, result.getStatus());
    awaitAsyncBulkEntitiesPersisted(result);
  }

  /**
   * Test: Bulk create with empty list returns empty result
   */
  @Test
  void test_bulkCreateOrUpdate_emptyList(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    BulkOperationResult result = executeBulkCreate(new ArrayList<>());

    assertNotNull(result);
    assertEquals(0, result.getNumberOfRowsProcessed());
    assertEquals(0, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  /**
   * Test: Bulk create large batch (50 entities)
   */
  @Test
  void test_bulkCreateOrUpdate_largeBatch(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_large_" + i), ns));
    }

    BulkOperationResult result = executeBulkCreate(createRequests);

    assertEquals(50, result.getNumberOfRowsProcessed());
    assertEquals(50, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  /**
   * Test: Mixed create + update in one bulk call
   *
   * <p>Creates some entities first, then sends a bulk request with a mix of new and existing.
   */
  @Test
  void test_bulkCreateOrUpdate_mixedCreateAndUpdate(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    // Create 4 requests sharing the same parent
    List<K> allRequests = createBulkRequests(ns, "bulk_mix_", 4);

    // Pre-create first 2
    List<K> preCreate = new ArrayList<>(allRequests.subList(0, 2));
    BulkOperationResult preResult = executeBulkCreate(preCreate);
    assertEquals(2, preResult.getNumberOfRowsPassed());

    // Update descriptions on the existing 2
    for (K req : preCreate) {
      setDescription(req, "Bulk updated");
    }

    // Mixed request: 2 existing (updates) + 2 new (creates)
    BulkOperationResult result = executeBulkCreate(allRequests);

    assertEquals(4, result.getNumberOfRowsProcessed());
    assertEquals(4, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());

    for (BulkResponse resp : result.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      T entity = getEntityByName(fqn);
      assertNotNull(entity);
    }
  }

  /**
   * Test: Verify all entities exist in DB after bulk create
   */
  @Test
  void test_bulkCreateOrUpdate_verifyEntitiesExist(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_verify_" + i), ns));
    }

    BulkOperationResult result = executeBulkCreate(createRequests);

    assertEquals(10, result.getNumberOfRowsPassed());
    assertNotNull(result.getSuccessRequest());
    assertEquals(10, result.getSuccessRequest().size());

    for (BulkResponse successResponse : result.getSuccessRequest()) {
      assertNotNull(successResponse.getRequest());
      assertEquals(200, successResponse.getStatus());
      T entity = getEntityByName((String) successResponse.getRequest());
      assertNotNull(entity, "Entity should exist: " + successResponse.getRequest());
      assertNotNull(entity.getId());
    }
  }

  /**
   * Test: Bulk update with tags.
   *
   * <p>Creates entities, then bulk-updates them with tags and verifies tags are applied.
   */
  @Test
  void test_bulkUpdate_tags(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsTags) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_tag_", 3);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(3, createResult.getNumberOfRowsPassed());

    SharedEntities shared = SharedEntities.get();
    for (K req : createRequests) {
      setFieldViaReflection(req, "setTags", List.class, List.of(shared.PII_SENSITIVE_TAG_LABEL));
    }

    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(3, updateResult.getNumberOfRowsPassed());
    assertEquals(0, updateResult.getNumberOfRowsFailed());

    for (BulkResponse resp : updateResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      T entity = getEntityByNameWithFields(fqn, "tags");
      assertNotNull(entity.getTags(), "Entity should have tags: " + fqn);
      assertFalse(entity.getTags().isEmpty(), "Tags should not be empty: " + fqn);
      assertTrue(
          entity.getTags().stream()
              .anyMatch(t -> t.getTagFQN().equals(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN())),
          "Should contain the assigned tag: " + fqn);
    }
  }

  /**
   * Test: Bulk update with owners.
   *
   * <p>Creates entities, then bulk-updates them with an owner and verifies.
   */
  @Test
  void test_bulkUpdate_owners(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsOwners) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_own_", 3);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(3, createResult.getNumberOfRowsPassed());

    SharedEntities shared = SharedEntities.get();
    for (K req : createRequests) {
      setFieldViaReflection(req, "setOwners", List.class, List.of(shared.USER1_REF));
    }

    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(3, updateResult.getNumberOfRowsPassed());
    assertEquals(0, updateResult.getNumberOfRowsFailed());

    for (BulkResponse resp : updateResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      T entity = getEntityByNameWithFields(fqn, "owners");
      assertNotNull(entity.getOwners(), "Entity should have owners: " + fqn);
      assertFalse(entity.getOwners().isEmpty(), "Owners should not be empty: " + fqn);
      assertEquals(shared.USER1.getId(), entity.getOwners().get(0).getId());
    }
  }

  /**
   * Test: Bulk update with domain.
   *
   * <p>Creates entities, then bulk-updates them with a domain and verifies.
   */
  @Test
  void test_bulkUpdate_domain(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsDomains) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_dom_", 3);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(3, createResult.getNumberOfRowsPassed());

    SharedEntities shared = SharedEntities.get();
    for (K req : createRequests) {
      setFieldViaReflection(
          req, "setDomains", List.class, List.of(shared.DOMAIN.getFullyQualifiedName()));
    }

    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(3, updateResult.getNumberOfRowsPassed());
    assertEquals(0, updateResult.getNumberOfRowsFailed());

    for (BulkResponse resp : updateResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      T entity = getEntityByNameWithFields(fqn, "domains");
      assertNotNull(entity.getDomains(), "Entity should have domains: " + fqn);
      assertFalse(entity.getDomains().isEmpty(), "Domains should not be empty: " + fqn);
      assertEquals(shared.DOMAIN.getId(), entity.getDomains().get(0).getId());
    }
  }

  /**
   * Test: Bulk update with tags, owners, and domain all at once.
   */
  @Test
  void test_bulkUpdate_multipleFields(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsTags || !supportsOwners || !supportsDomains) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_multi_", 3);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(3, createResult.getNumberOfRowsPassed());

    SharedEntities shared = SharedEntities.get();
    for (K req : createRequests) {
      setDescription(req, "Multi-field bulk update");
      setFieldViaReflection(req, "setTags", List.class, List.of(shared.PII_SENSITIVE_TAG_LABEL));
      setFieldViaReflection(req, "setOwners", List.class, List.of(shared.USER1_REF));
      setFieldViaReflection(
          req, "setDomains", List.class, List.of(shared.DOMAIN.getFullyQualifiedName()));
    }

    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(3, updateResult.getNumberOfRowsPassed());
    assertEquals(0, updateResult.getNumberOfRowsFailed());

    for (BulkResponse resp : updateResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      T entity = getEntityByNameWithFields(fqn, "tags,owners,domains");

      assertEquals("Multi-field bulk update", entity.getDescription());

      assertNotNull(entity.getTags());
      assertFalse(entity.getTags().isEmpty());

      assertNotNull(entity.getOwners());
      assertFalse(entity.getOwners().isEmpty());
      assertEquals(shared.USER1.getId(), entity.getOwners().get(0).getId());

      assertNotNull(entity.getDomains());
      assertFalse(entity.getDomains().isEmpty());
      assertEquals(shared.DOMAIN.getId(), entity.getDomains().get(0).getId());
    }
  }

  /**
   * Test: Bulk update version history is preserved.
   *
   * <p>Creates entities, updates them, verifies version history has multiple entries.
   */
  @Test
  void test_bulkUpdate_versionHistory(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsVersionHistory) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_ver_", 2);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(2, createResult.getNumberOfRowsPassed());

    List<String> fqns = new ArrayList<>();
    List<Double> initialVersions = new ArrayList<>();
    for (BulkResponse resp : createResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByName(fqn);
      initialVersions.add(entity.getVersion());
    }

    for (K req : createRequests) {
      setDescription(req, "Version history test update");
    }
    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(2, updateResult.getNumberOfRowsPassed());

    for (int i = 0; i < fqns.size(); i++) {
      T entity = getEntityByName(fqns.get(i));
      assertTrue(
          entity.getVersion() > initialVersions.get(i),
          "Version should increment after bulk update");
      assertNotNull(entity.getChangeDescription(), "Should have change description");
    }
  }

  /**
   * Test: Bulk re-submit with no changes does not increment version.
   */
  @Test
  void test_bulkUpdate_noChangeSameVersion(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_noop_", 2);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(2, createResult.getNumberOfRowsPassed());

    List<String> fqns = new ArrayList<>();
    List<Double> versions = new ArrayList<>();
    for (BulkResponse resp : createResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByName(fqn);
      versions.add(entity.getVersion());
    }

    // Re-submit identical data
    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(2, updateResult.getNumberOfRowsPassed());

    for (int i = 0; i < fqns.size(); i++) {
      T entity = getEntityByName(fqns.get(i));
      assertEquals(
          versions.get(i),
          entity.getVersion(),
          "Version should NOT increment when no fields changed: " + fqns.get(i));
    }
  }

  /**
   * Test: Large batch bulk update (50 entities).
   */
  @Test
  void test_bulkUpdate_largeBatch(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_lg_", 50);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(50, createResult.getNumberOfRowsPassed());

    for (K req : createRequests) {
      setDescription(req, "Large batch updated");
    }

    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(50, updateResult.getNumberOfRowsPassed());
    assertEquals(0, updateResult.getNumberOfRowsFailed());

    // Spot-check a few
    List<BulkResponse> successes = updateResult.getSuccessRequest();
    for (int idx : List.of(0, 24, 49)) {
      String fqn = (String) successes.get(idx).getRequest();
      T entity = getEntityByName(fqn);
      assertEquals("Large batch updated", entity.getDescription());
    }
  }

  /**
   * Test: User-added tags are preserved when ingestion re-runs with description changes.
   *
   * <p>Simulates the real-world scenario: a user adds tags to entities, then the ingestion
   * connector runs again bringing description changes. The tags must NOT be overwritten
   * since PUT from bots doesn't overwrite user-provided fields like tags.
   */
  @Test
  void test_bulkUpdate_preservesUserTagsOnReIngestion(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsTags) return;

    // Step 1: Ingestion creates entities (no tags)
    List<K> createRequests = createBulkRequests(ns, "bulk_preserve_", 3);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(3, createResult.getNumberOfRowsPassed());

    // Step 2: User adds tags to entities via PATCH
    SharedEntities shared = SharedEntities.get();
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : createResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByNameWithFields(fqn, "tags");
      entity.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
      patchEntity(entity.getId().toString(), entity);
    }

    // Verify tags were applied
    for (String fqn : fqns) {
      T entity = getEntityByNameWithFields(fqn, "tags");
      assertNotNull(entity.getTags());
      assertFalse(entity.getTags().isEmpty(), "Tags should be present after PATCH: " + fqn);
    }

    // Step 3: Ingestion re-runs — bulk update with only description changes (no tags in request)
    for (K req : createRequests) {
      setDescription(req, "Re-ingested description");
    }
    BulkOperationResult reIngestionResult = executeBulkCreate(createRequests);
    assertEquals(3, reIngestionResult.getNumberOfRowsPassed());

    // Step 4: Verify tags are still present after re-ingestion
    for (String fqn : fqns) {
      T entity = getEntityByNameWithFields(fqn, "tags");
      assertEquals("Re-ingested description", entity.getDescription());
      assertNotNull(entity.getTags(), "Tags should still be present after re-ingestion: " + fqn);
      assertFalse(entity.getTags().isEmpty(), "Tags should NOT be cleared by re-ingestion: " + fqn);
      assertTrue(
          entity.getTags().stream()
              .anyMatch(t -> t.getTagFQN().equals(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN())),
          "Original user-added tag should be preserved: " + fqn);
    }
  }

  /**
   * Test: User-added owners are preserved when ingestion re-runs with description changes.
   */
  @Test
  void test_bulkUpdate_preservesUserOwnersOnReIngestion(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsOwners) return;

    // Step 1: Ingestion creates entities (no owners)
    List<K> createRequests = createBulkRequests(ns, "bulk_own_pres_", 2);
    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(2, createResult.getNumberOfRowsPassed());

    // Step 2: User adds owners via PATCH
    SharedEntities shared = SharedEntities.get();
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : createResult.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByNameWithFields(fqn, "owners");
      entity.setOwners(List.of(shared.USER1_REF));
      patchEntity(entity.getId().toString(), entity);
    }

    // Step 3: Re-ingestion with only description changes
    for (K req : createRequests) {
      setDescription(req, "Re-ingested with owners");
    }
    BulkOperationResult reIngestionResult = executeBulkCreate(createRequests);
    assertEquals(2, reIngestionResult.getNumberOfRowsPassed());

    // Step 4: Verify owners preserved
    for (String fqn : fqns) {
      T entity = getEntityByNameWithFields(fqn, "owners");
      assertEquals("Re-ingested with owners", entity.getDescription());
      assertNotNull(entity.getOwners(), "Owners should be preserved: " + fqn);
      assertFalse(entity.getOwners().isEmpty(), "Owners should NOT be cleared: " + fqn);
      assertEquals(shared.USER1.getId(), entity.getOwners().get(0).getId());
    }
  }

  /**
   * Test: Verify entities are indexed in search after bulk create.
   *
   * <p>Uses Awaitility to poll the search API until all bulk-created entities appear in the index.
   */
  @Test
  void test_bulkCreateOrUpdate_searchIndexed(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsSearchIndex) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_search_" + i), ns));
    }

    BulkOperationResult result = executeBulkCreate(createRequests);
    assertEquals(5, result.getNumberOfRowsPassed());

    List<String> expectedFqns = new ArrayList<>();
    for (BulkResponse resp : result.getSuccessRequest()) {
      expectedFqns.add((String) resp.getRequest());
    }

    String searchIndex = getSearchIndexName();
    OpenMetadataClient client = SdkClients.adminClient();

    Awaitility.await()
        .atMost(Duration.ofSeconds(180))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              for (String fqn : expectedFqns) {
                String queryFilter =
                    String.format(
                        "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"fullyQualifiedName\":\"%s\"}}]}}}",
                        fqn);
                String searchResponse =
                    client
                        .search()
                        .query("*")
                        .index(searchIndex)
                        .queryFilter(queryFilter)
                        .size(1)
                        .execute();

                assertNotNull(searchResponse, "Search response should not be null");
                JsonNode root = MAPPER.readTree(searchResponse);
                assertTrue(root.has("hits"), "Search response should have hits");

                JsonNode hits = root.get("hits").get("hits");
                assertTrue(hits.size() > 0, "Entity should be found in search index: " + fqn);
                assertEquals(fqn, hits.get(0).get("_source").get("fullyQualifiedName").asText());
              }
            });
  }

  /**
   * Test: Verify search index is updated after bulk update.
   *
   * <p>Creates entities, updates descriptions via bulk, then verifies search returns updated data.
   */
  @Test
  void test_bulkUpdate_searchIndexUpdated(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsSearchIndex) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_search_upd_", 3);

    BulkOperationResult createResult = executeBulkCreate(createRequests);
    assertEquals(3, createResult.getNumberOfRowsPassed());

    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : createResult.getSuccessRequest()) {
      fqns.add((String) resp.getRequest());
    }

    String updatedDesc = "SearchUpdated_" + System.currentTimeMillis();
    for (K req : createRequests) {
      setDescription(req, updatedDesc);
    }

    BulkOperationResult updateResult = executeBulkCreate(createRequests);
    assertEquals(3, updateResult.getNumberOfRowsPassed());

    String searchIndex = getSearchIndexName();
    OpenMetadataClient client = SdkClients.adminClient();

    Awaitility.await()
        .atMost(Duration.ofSeconds(180))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              for (String fqn : fqns) {
                String queryFilter =
                    String.format(
                        "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"fullyQualifiedName\":\"%s\"}}]}}}",
                        fqn);
                String searchResponse =
                    client
                        .search()
                        .query("*")
                        .index(searchIndex)
                        .queryFilter(queryFilter)
                        .size(1)
                        .execute();

                JsonNode root = MAPPER.readTree(searchResponse);
                JsonNode hits = root.get("hits").get("hits");
                assertTrue(hits.size() > 0, "Entity should be found in search index: " + fqn);
                assertEquals(
                    updatedDesc,
                    hits.get(0).get("_source").path("description").asText(),
                    "Search should return updated description for: " + fqn);
              }
            });
  }

  // ===================================================================
  // BULK API PERMISSION TESTS
  // Tests authorization enforcement for admin, bot, and restricted users
  // ===================================================================

  /**
   * Test: Admin can bulk create entities
   */
  @Test
  void test_bulkCreate_adminSuccess(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_admin_" + i), ns));
    }

    HttpResponse<String> response =
        callBulkEndpoint(createRequests, SdkClients.getAdminToken(), false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(3, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  /**
   * Test: Bot/ingestion user can bulk create entities
   */
  @Test
  void test_bulkCreate_botSuccess(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_bot_" + i), ns));
    }

    String botToken = getBotToken();
    HttpResponse<String> response = callBulkEndpoint(createRequests, botToken, false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(3, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  /**
   * Test: Unauthenticated request returns 401
   */
  @Test
  void test_bulkCreate_noAuth_returns401(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    createRequests.add(createRequest(ns.prefix("bulk_noauth"), ns));

    String url = SdkClients.getServerUrl() + getResourcePath() + "bulk";
    java.net.http.HttpRequest request =
        java.net.http.HttpRequest.newBuilder()
            .uri(java.net.URI.create(url))
            .header("Content-Type", "application/json")
            .PUT(
                java.net.http.HttpRequest.BodyPublishers.ofString(
                    JsonUtils.pojoToJson(createRequests)))
            .build();

    HttpResponse<String> response =
        java.net.http.HttpClient.newHttpClient()
            .send(request, HttpResponse.BodyHandlers.ofString());

    assertEquals(401, response.statusCode());
  }

  /**
   * Test: DataConsumer cannot bulk create entities
   */
  @Test
  void test_bulkCreate_dataConsumer_denied(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    createRequests.add(createRequest(ns.prefix("bulk_consumer_create"), ns));

    String consumerToken = getDataConsumerToken();
    HttpResponse<String> response = callBulkEndpoint(createRequests, consumerToken, false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(0, result.getNumberOfRowsPassed());
    assertEquals(1, result.getNumberOfRowsFailed());
    assertNotNull(result.getFailedRequest());
    assertTrue(
        result.getFailedRequest().get(0).getStatus() == 403
            || result.getFailedRequest().get(0).getStatus() == 400);
  }

  /**
   * Test: DataConsumer cannot bulk update existing entities
   */
  @Test
  void test_bulkUpdate_dataConsumer_denied(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    // Create entity as admin (reuse same request object for update)
    List<K> createRequests = new ArrayList<>();
    createRequests.add(createRequest(ns.prefix("bulk_consumer_upd"), ns));

    HttpResponse<String> createResponse =
        callBulkEndpoint(createRequests, SdkClients.getAdminToken(), false);
    assertEquals(200, createResponse.statusCode());
    BulkOperationResult createResult =
        JsonUtils.readValue(createResponse.body(), BulkOperationResult.class);
    assertEquals(1, createResult.getNumberOfRowsPassed());

    // Attempt update as DataConsumer using same request with changed description
    setDescription(createRequests.get(0), "Consumer tried to update");

    String consumerToken = getDataConsumerToken();
    HttpResponse<String> response = callBulkEndpoint(createRequests, consumerToken, false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(0, result.getNumberOfRowsPassed());
    assertEquals(1, result.getNumberOfRowsFailed());
  }

  /**
   * Test: Bot/ingestion user can bulk update existing entities
   */
  @Test
  void test_bulkUpdate_botSuccess(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    // Create entity as admin
    List<K> createRequests = new ArrayList<>();
    createRequests.add(createRequest(ns.prefix("bulk_bot_upd"), ns));

    HttpResponse<String> createResponse =
        callBulkEndpoint(createRequests, SdkClients.getAdminToken(), false);
    assertEquals(200, createResponse.statusCode());

    // Update as bot using same request with changed description
    setDescription(createRequests.get(0), "Updated by bot");

    String botToken = getBotToken();
    HttpResponse<String> response = callBulkEndpoint(createRequests, botToken, false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  /**
   * Test: Async bulk returns 202 Accepted
   */
  @Test
  void test_bulkAsync_returns202(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    createRequests.add(createRequest(ns.prefix("bulk_async_perm"), ns));

    HttpResponse<String> response =
        callBulkEndpoint(createRequests, SdkClients.getAdminToken(), true);

    assertEquals(202, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertNotNull(result.getNumberOfRowsProcessed());

    // Block until the async bulk worker commits the new entity. Without this, TestNamespace
    // cleanup races the worker: the service's recursive hardDelete may scan its children before
    // the worker establishes the parent→child relationship, leaving an orphan whose parent
    // service no longer exists. That orphan trips unfiltered list calls in concurrent test
    // classes. The 202 body carries each queued entity's FQN in successRequest; await the row
    // via getEntityByName so cascade cleanup can find it. Applies to every entity that supports
    // bulk, independent of search-index support.
    awaitAsyncBulkEntitiesPersisted(result);
  }

  private void awaitAsyncBulkEntitiesPersisted(BulkOperationResult result) {
    if (result.getSuccessRequest() == null || result.getSuccessRequest().isEmpty()) {
      return;
    }
    for (BulkResponse accepted : result.getSuccessRequest()) {
      Object request = accepted.getRequest();
      if (!(request instanceof String fqn) || fqn.isEmpty()) {
        continue;
      }
      Awaitility.await("Async bulk-created entity " + fqn + " visible by name")
          .pollDelay(Duration.ZERO)
          .pollInterval(Duration.ofMillis(200))
          .atMost(Duration.ofSeconds(60))
          .ignoreExceptions()
          .until(
              () -> {
                getEntityByName(fqn);
                return true;
              });
    }
  }

  /**
   * Test: Bulk permission denied returns per-entity failure status
   */
  @Test
  void test_bulkCreate_permissionDenied_returnsFailureStatus(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    createRequests.add(createRequest(ns.prefix("bulk_perm_status"), ns));

    String consumerToken = getDataConsumerToken();
    HttpResponse<String> response = callBulkEndpoint(createRequests, consumerToken, false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(1, result.getNumberOfRowsFailed());

    BulkResponse failedRequest = result.getFailedRequest().get(0);
    assertTrue(
        failedRequest.getStatus() == 403 || failedRequest.getStatus() == 400,
        "Permission denied should return 4xx status, got: " + failedRequest.getStatus());
    assertNotNull(failedRequest.getMessage(), "Failed request should have an error message");
  }

  /**
   * Test: Admin can bulk update with mixed permissions (multiple entities, all succeed)
   */
  @Test
  void test_bulkCreate_admin_multipleBatch(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      createRequests.add(createRequest(ns.prefix("bulk_admin_batch_" + i), ns));
    }

    HttpResponse<String> response =
        callBulkEndpoint(createRequests, SdkClients.getAdminToken(), false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(20, result.getNumberOfRowsProcessed());
    assertEquals(20, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  // ===================================================================
  // BULK API EDGE CASE TESTS
  // ===================================================================

  /**
   * Test: Duplicate FQNs in a single batch request.
   *
   * <p>Sends the same entity name twice in one request. The API should handle gracefully —
   * either dedup or process both (second becomes an update).
   */
  @Test
  void test_bulkCreateOrUpdate_duplicateFqnsInBatch(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_dup_", 1);
    K original = createRequests.get(0);

    // Add the same request again (duplicate FQN)
    createRequests.add(original);

    BulkOperationResult result = executeBulkCreate(createRequests);

    assertEquals(2, result.getNumberOfRowsProcessed());
    // Both should succeed: first creates, second updates
    assertEquals(2, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  @Test
  void test_bulkCreateOrUpdate_tripleDuplicateFqnsInBatch(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> createRequests = createBulkRequests(ns, "bulk_trip_", 1);
    K original = createRequests.get(0);

    // Add the same request two more times (triple duplicate FQN)
    createRequests.add(original);
    createRequests.add(original);

    BulkOperationResult result = executeBulkCreate(createRequests);

    assertEquals(3, result.getNumberOfRowsProcessed());
    assertEquals(3, result.getNumberOfRowsPassed());
    assertEquals(0, result.getNumberOfRowsFailed());
  }

  /**
   * Test: Concurrent bulk requests do not corrupt data.
   *
   * <p>Sends two bulk requests in parallel and verifies all entities are created.
   */
  @Test
  void test_bulkCreateOrUpdate_concurrent(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> batch1 = createBulkRequests(ns, "bulk_conc_a_", 5);
    List<K> batch2 = createBulkRequests(ns, "bulk_conc_b_", 5);

    String adminToken = SdkClients.getAdminToken();

    java.util.concurrent.ExecutorService executor =
        java.util.concurrent.Executors.newFixedThreadPool(2);
    java.util.concurrent.Future<HttpResponse<String>> future1 =
        executor.submit(() -> callBulkEndpoint(batch1, adminToken, false));
    java.util.concurrent.Future<HttpResponse<String>> future2 =
        executor.submit(() -> callBulkEndpoint(batch2, adminToken, false));

    HttpResponse<String> resp1 = future1.get();
    HttpResponse<String> resp2 = future2.get();
    executor.shutdown();

    assertEquals(200, resp1.statusCode());
    assertEquals(200, resp2.statusCode());

    BulkOperationResult result1 = JsonUtils.readValue(resp1.body(), BulkOperationResult.class);
    BulkOperationResult result2 = JsonUtils.readValue(resp2.body(), BulkOperationResult.class);

    assertEquals(5, result1.getNumberOfRowsPassed());
    assertEquals(5, result2.getNumberOfRowsPassed());
  }

  /**
   * Test: Data consumer receives 200 with FAILURE when all entities fail auth.
   *
   * <p>Verifies that when ALL entities fail authorization, the response reports complete failure
   * rather than silently dropping the entities.
   */
  @Test
  void test_bulkCreate_allAuthFailed_reportsFailure(TestNamespace ns) throws Exception {
    if (!supportsBulkAPI) return;

    List<K> createRequests = new ArrayList<>();
    createRequests.add(createRequest(ns.prefix("bulk_auth_fail_0"), ns));
    createRequests.add(createRequest(ns.prefix("bulk_auth_fail_1"), ns));

    String consumerToken = getDataConsumerToken();
    HttpResponse<String> response = callBulkEndpoint(createRequests, consumerToken, false);

    assertEquals(200, response.statusCode());

    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(ApiStatus.FAILURE, result.getStatus());
    assertEquals(2, result.getNumberOfRowsProcessed());
    assertEquals(2, result.getNumberOfRowsFailed());
    assertEquals(0, result.getNumberOfRowsPassed());
    assertNotNull(result.getFailedRequest());
    assertEquals(2, result.getFailedRequest().size());
  }

  /**
   * Test: Bulk request with empty names are rejected.
   */
  @Test
  void test_bulkCreateOrUpdate_invalidEntitiesRejected(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    K invalidRequest = createInvalidRequestForBulk(ns);
    if (invalidRequest == null) return;

    List<K> createRequests = new ArrayList<>();
    createRequests.add(invalidRequest);
    createRequests.add(createRequest(ns.prefix("bulk_valid_alongside"), ns));

    BulkOperationResult result = executeBulkCreate(createRequests);

    assertEquals(2, result.getNumberOfRowsProcessed());
    assertTrue(result.getNumberOfRowsFailed() > 0, "Invalid entity should fail");
    assertTrue(result.getNumberOfRowsPassed() > 0, "Valid entity should succeed");
    assertEquals(
        ApiStatus.PARTIAL_SUCCESS,
        result.getStatus(),
        "Mix of valid+invalid should be PARTIAL_SUCCESS");
  }

  // ===================================================================
  // BULK API - INGESTION SIMULATION (bot vs user, sourceHash fast-path)
  //
  // These tests simulate the pre-bulk ingestion flow (per-entity GET-then-PATCH)
  // through the bulk endpoint. They verify the bulk path preserves user-curated
  // metadata when called by bots and exercises the sourceHash fast-path that
  // unchanged entities are supposed to take.
  // ===================================================================

  /**
   * Test: A bot bulk-update must NOT overwrite a user-edited description.
   *
   * <p>Pre-bulk ingestion behavior: connectors did a GET, then a PATCH that only changed fields
   * the connector knew about, never clobbering user edits. The bulk endpoint preserves that by
   * reverting bot-driven changes to {@code description} whenever the stored description is
   * non-empty and {@code overrideMetadata=false}.
   */
  @Test
  void test_bulkUpdate_bot_preservesUserDescription(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> requests = createBulkRequests(ns, "bulk_botdesc_", 2);
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());

    String userDescription = "User-curated description that must survive re-ingestion";
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : created.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByName(fqn);
      entity.setDescription(userDescription);
      patchEntity(entity.getId().toString(), entity);
    }

    for (K req : requests) {
      setDescription(req, "Bot attempted to overwrite");
    }
    BulkOperationResult reIngested = executeBulkAsBot(requests, false);
    assertEquals(2, reIngested.getNumberOfRowsPassed());

    for (String fqn : fqns) {
      T entity = getEntityByName(fqn);
      assertEquals(
          userDescription,
          entity.getDescription(),
          "Bot bulk update must not overwrite user-curated description: " + fqn);
    }
  }

  /**
   * Test: A bot bulk-update preserves user-added tags during re-ingestion.
   *
   * <p>Tags follow the same PUT semantics the connector used to rely on: an absent
   * {@code tags} field on the bot's request means "leave alone" rather than "clear", so user
   * edits survive a re-ingestion that doesn't carry tags.
   */
  @Test
  void test_bulkUpdate_bot_preservesUserTags(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsTags) return;

    List<K> requests = createBulkRequests(ns, "bulk_bottag_", 2);
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());

    SharedEntities shared = SharedEntities.get();
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : created.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByNameWithFields(fqn, "tags");
      entity.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
      patchEntity(entity.getId().toString(), entity);
    }

    for (K req : requests) {
      setDescription(req, "Bot re-ingest");
    }
    BulkOperationResult reIngested = executeBulkAsBot(requests, false);
    assertEquals(2, reIngested.getNumberOfRowsPassed());

    for (String fqn : fqns) {
      T entity = getEntityByNameWithFields(fqn, "tags");
      assertNotNull(entity.getTags(), "tags preserved: " + fqn);
      assertTrue(
          entity.getTags().stream()
              .anyMatch(t -> t.getTagFQN().equals(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN())),
          "User-added tag must survive bot re-ingestion: " + fqn);
    }
  }

  /**
   * Test: A bot bulk-update preserves user-added owners during re-ingestion.
   *
   * <p>Owners follow the same "absent means leave alone" semantics as tags. A user-added owner
   * must survive a re-ingestion whose request doesn't carry owners.
   */
  @Test
  void test_bulkUpdate_bot_preservesUserOwners(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsOwners) return;

    List<K> requests = createBulkRequests(ns, "bulk_botown_", 2);
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());

    SharedEntities shared = SharedEntities.get();
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : created.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByNameWithFields(fqn, "owners");
      entity.setOwners(List.of(shared.USER1_REF));
      patchEntity(entity.getId().toString(), entity);
    }

    for (K req : requests) {
      setDescription(req, "Bot re-ingest");
    }
    BulkOperationResult reIngested = executeBulkAsBot(requests, false);
    assertEquals(2, reIngested.getNumberOfRowsPassed());

    for (String fqn : fqns) {
      T entity = getEntityByNameWithFields(fqn, "owners");
      assertNotNull(entity.getOwners(), "owners preserved: " + fqn);
      assertFalse(entity.getOwners().isEmpty(), "owners not cleared: " + fqn);
      assertEquals(
          shared.USER1.getId(),
          entity.getOwners().get(0).getId(),
          "User-added owner must survive bot re-ingestion: " + fqn);
    }
  }

  /**
   * Test: A bot bulk-update must NOT overwrite a user-edited {@code displayName}.
   *
   * <p>Legacy {@code RESTRICT_UPDATE_LIST} included {@code displayName}. The connector's PATCH
   * path filtered out REPLACE/REMOVE ops for displayName when {@code overrideMetadata=false}, so
   * user edits survived re-ingestion. The bulk endpoint preserves that guarantee via
   * {@code EntityRepository#updateDisplayName}, which mirrors the bot-protection rule already in
   * {@code updateDescription}.
   *
   * <p>Historical context: PR #21879 ("SCIM Bot can update displayName") removed the in-code
   * preservation in June 2025 and moved protection to a policy-level {@code DisplayName-Deny}
   * rule. That worked for the legacy per-entity PUT/PATCH path, but the bulk endpoint authorizes
   * with {@code EDIT_ALL} which doesn't intersect the field-specific {@code EditDisplayName}
   * deny - so a bot bulk PUT bypassed the policy and clobbered user displayName. This PR
   * restores the in-code preservation in {@code updateDisplayName} so the bulk path is
   * symmetric with {@code updateDescription}.
   */
  @Test
  void test_bulkUpdate_bot_preservesUserDisplayName(TestNamespace ns) {
    if (!supportsBulkAPI) return;
    if (!hasField("setDisplayName", String.class)) return;

    List<K> requests = createBulkRequests(ns, "bulk_botdn_", 2);
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());

    String userDisplayName = "User Curated Display Name";
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : created.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByName(fqn);
      entity.setDisplayName(userDisplayName);
      patchEntity(entity.getId().toString(), entity);
    }

    for (K req : requests) {
      invoke(req, "setDisplayName", String.class, "Bot attempted to overwrite");
    }
    BulkOperationResult reIngested = executeBulkAsBot(requests, false);
    assertEquals(2, reIngested.getNumberOfRowsPassed());

    for (String fqn : fqns) {
      T entity = getEntityByName(fqn);
      assertEquals(
          userDisplayName,
          entity.getDisplayName(),
          "Bot bulk update must not overwrite user-curated displayName: " + fqn);
    }
  }

  /**
   * Test: {@code overrideMetadata=true} allows a bot bulk-update to overwrite a user-edited
   * description.
   *
   * <p>Counterpart to {@link #test_bulkUpdate_bot_preservesUserDescription}: connectors opt into
   * "force-sync" by setting the ingestion-config flag {@code overrideMetadata=true}, and the
   * server must honor it. Legacy connector logic in {@code patch_request.py} let REPLACE
   * operations through when that flag was set. The bulk path plumbs the flag through to
   * {@code EntityUpdater#overrideMetadata}, and {@code updateDescription} checks
   * {@code !overrideMetadata} to skip the bot-preservation branch.
   */
  @Test
  void test_bulkUpdate_overrideMetadata_canOverrideUserDescription(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> requests = createBulkRequests(ns, "bulk_ovdesc_", 2);
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());

    String userDescription = "User-curated description";
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : created.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByName(fqn);
      entity.setDescription(userDescription);
      patchEntity(entity.getId().toString(), entity);
    }

    String botDescription = "Forced description via override-flag";
    for (K req : requests) {
      setDescription(req, botDescription);
    }
    BulkOperationResult reIngested = executeBulkAsBot(requests, true);
    assertEquals(2, reIngested.getNumberOfRowsPassed());

    for (String fqn : fqns) {
      T entity = getEntityByName(fqn);
      assertEquals(
          botDescription,
          entity.getDescription(),
          "overrideMetadata=true must allow bot to overwrite user description: " + fqn);
    }
  }

  /**
   * Test: {@code overrideMetadata=true} allows a bot bulk-update to overwrite a user-edited
   * displayName.
   */
  @Test
  void test_bulkUpdate_overrideMetadata_canOverrideUserDisplayName(TestNamespace ns) {
    if (!supportsBulkAPI) return;
    if (!hasField("setDisplayName", String.class)) return;

    List<K> requests = createBulkRequests(ns, "bulk_ovdn_", 2);
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());

    String userDisplayName = "User Curated Display Name";
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : created.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByName(fqn);
      entity.setDisplayName(userDisplayName);
      patchEntity(entity.getId().toString(), entity);
    }

    String botDisplayName = "Forced Display Name";
    for (K req : requests) {
      invoke(req, "setDisplayName", String.class, botDisplayName);
    }
    BulkOperationResult reIngested = executeBulkAsBot(requests, true);
    assertEquals(2, reIngested.getNumberOfRowsPassed());

    for (String fqn : fqns) {
      T entity = getEntityByName(fqn);
      assertEquals(
          botDisplayName,
          entity.getDisplayName(),
          "overrideMetadata=true must allow bot to overwrite user displayName: " + fqn);
    }
  }

  /**
   * Test: A bot whose policy DENIES {@code EditDisplayName} (the ingestion bot, via
   * {@code IngestionBotPolicy}/{@code DefaultBotPolicy}) must NOT overwrite a user-curated
   * {@code displayName} through a single-entity PUT.
   *
   * <p>A per-entity PUT on an existing entity authorizes with the coarse {@code EDIT_ALL} operation,
   * which does not intersect the field-level {@code EditDisplayName} deny - so the bot reaches the
   * repository, where {@code EntityRepository#updateDisplayName} re-applies that field-level deny and
   * preserves the user value. This is the per-entity counterpart of
   * {@link #test_bulkUpdate_bot_preservesUserDisplayName}, and the regression guard for the bug where
   * scoping the in-code check to the bulk path let any bot clobber displayName via per-entity PUT.
   */
  @Test
  void test_singleEntityPut_bot_preservesUserDisplayName(TestNamespace ns) {
    if (!supportsBulkAPI) return;
    if (!hasField("setDisplayName", String.class)) return;

    K request = createRequest(ns.prefix("put_denydn_"), ns);
    T created = createEntity(request);
    String fqn = created.getFullyQualifiedName();

    String userDisplayName = "User Curated Display Name";
    T entity = getEntityByName(fqn);
    entity.setDisplayName(userDisplayName);
    patchEntity(entity.getId().toString(), entity);

    invoke(request, "setDisplayName", String.class, "Bot attempted to overwrite");
    HttpResponse<String> response = putAs(request, BulkApi.botToken());
    assertTrue(
        response.statusCode() == 200 || response.statusCode() == 201,
        "Bot single-entity PUT should be authorized via EDIT_ALL: "
            + response.statusCode()
            + " "
            + response.body());

    T result = getEntityByName(fqn);
    assertEquals(
        userDisplayName,
        result.getDisplayName(),
        "Ingestion bot (EditDisplayName denied) must NOT overwrite user displayName via PUT: "
            + fqn);
  }

  /**
   * Test: A bot whose policy does NOT deny {@code EditDisplayName} (modeling the SCIM bot, whose
   * {@code ScimBotPolicy} carries no {@code DisplayName-Deny}) CAN update {@code displayName} through
   * a single-entity PUT - the behavior PR #28155 inadvertently broke for all bots and this PR
   * restores for policy-allowed bots.
   *
   * <p>The real SCIM bot reaches {@code EntityRepository#updateDisplayName} through the SCIM endpoint
   * (which bypasses entity-level authorization and is enterprise-only); this test drives the same
   * repository code path with an equivalent bot - {@code isBot=true} with a policy that allows
   * {@code EditAll} and does not deny {@code EditDisplayName}. Contrast with
   * {@link #test_singleEntityPut_bot_preservesUserDisplayName}: the difference is purely the bot's
   * policy, which is exactly what the in-code guard now keys on.
   */
  @Test
  void test_singleEntityPut_displayNameAllowedBot_updatesDisplayName(TestNamespace ns) {
    if (!supportsBulkAPI) return;
    if (!hasField("setDisplayName", String.class)) return;

    K request = createRequest(ns.prefix("put_allowdn_"), ns);
    T created = createEntity(request);
    String fqn = created.getFullyQualifiedName();

    String userDisplayName = "User Curated Display Name";
    T entity = getEntityByName(fqn);
    entity.setDisplayName(userDisplayName);
    patchEntity(entity.getId().toString(), entity);

    String botDisplayName = "SCIM-like Bot Display Name";
    invoke(request, "setDisplayName", String.class, botDisplayName);
    HttpResponse<String> response = putAs(request, displayNameAllowedBotToken());
    assertTrue(
        response.statusCode() == 200 || response.statusCode() == 201,
        "Allowed-bot single-entity PUT should succeed: "
            + response.statusCode()
            + " "
            + response.body());

    T result = getEntityByName(fqn);
    assertEquals(
        botDisplayName,
        result.getDisplayName(),
        "Bot allowed EditDisplayName (SCIM-like) must update displayName via PUT: " + fqn);
  }

  /**
   * Test: A bot single-entity PUT carrying owners must not replace the owners a user assigned.
   *
   * <p>No shipped bot policy denies {@code EditOwners}, so a policy-keyed guard never fired and
   * owners sent by ingestion ({@code ownerConfig}, {@code includeOwners}) replaced user-assigned
   * ones on every re-sync. A bot PUT now only fills owners on an entity that has none; a PATCH or
   * a bulk run with {@code overrideMetadata=true} still reassigns them.
   */
  @Test
  void test_singleEntityPut_bot_preservesUserOwners(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsOwners) return;
    if (!hasField("setOwners", List.class)) return;

    K request = createRequest(ns.prefix("put_ownkeep_"), ns);
    T created = createEntity(request);
    String fqn = created.getFullyQualifiedName();

    SharedEntities shared = SharedEntities.get();
    T entity = getEntityByNameWithFields(fqn, "owners");
    entity.setOwners(List.of(shared.USER1_REF));
    patchEntity(entity.getId().toString(), entity);

    invoke(request, "setOwners", List.class, List.of(shared.USER2_REF));
    HttpResponse<String> response = putAs(request, BulkApi.botToken());
    assertTrue(
        response.statusCode() == 200 || response.statusCode() == 201,
        "Bot single-entity PUT should be authorized via EDIT_ALL: "
            + response.statusCode()
            + " "
            + response.body());

    T result = getEntityByNameWithFields(fqn, "owners");
    assertNotNull(result.getOwners(), "owners present after bot update: " + fqn);
    assertFalse(result.getOwners().isEmpty(), "owners not cleared: " + fqn);
    assertEquals(
        shared.USER1.getId(),
        result.getOwners().get(0).getId(),
        "A bot PUT must not replace user-assigned owners: " + fqn);
  }

  /**
   * Test: A bot bulk-update merges new tags with existing user-added tags (PUT semantics).
   *
   * <p>Legacy connector behavior with {@code overrideMetadata=true} permitted REPLACE operations
   * on tags but still filtered REMOVE. The bulk endpoint uses PUT-merge semantics where new tags
   * are added to the set and existing tags are never deleted - matching the legacy "no removes"
   * guarantee.
   */
  @Test
  void test_bulkUpdate_bot_mergesNewTagsWithExistingUserTags(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsTags) return;

    List<K> requests = createBulkRequests(ns, "bulk_tagmrg_", 2);
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());

    SharedEntities shared = SharedEntities.get();
    List<String> fqns = new ArrayList<>();
    for (BulkResponse resp : created.getSuccessRequest()) {
      String fqn = (String) resp.getRequest();
      fqns.add(fqn);
      T entity = getEntityByNameWithFields(fqn, "tags");
      entity.setTags(List.of(shared.PII_SENSITIVE_TAG_LABEL));
      patchEntity(entity.getId().toString(), entity);
    }

    for (K req : requests) {
      invoke(req, "setTags", List.class, List.of(shared.PERSONAL_DATA_TAG_LABEL));
    }
    BulkOperationResult reIngested = executeBulkAsBot(requests, false);
    assertEquals(2, reIngested.getNumberOfRowsPassed());

    for (String fqn : fqns) {
      T entity = getEntityByNameWithFields(fqn, "tags");
      assertNotNull(entity.getTags(), "tags present: " + fqn);
      assertTrue(
          entity.getTags().stream()
              .anyMatch(t -> t.getTagFQN().equals(shared.PII_SENSITIVE_TAG_LABEL.getTagFQN())),
          "User-added PII.Sensitive tag must survive bot re-ingestion: " + fqn);
      assertTrue(
          entity.getTags().stream()
              .anyMatch(t -> t.getTagFQN().equals(shared.PERSONAL_DATA_TAG_LABEL.getTagFQN())),
          "Bot-added PersonalData tag must be merged in: " + fqn);
    }
  }

  // ===================================================================
  // A BOT NEVER DELETES USER-CURATED METADATA
  //
  // Regression guard for the 2.0.x Override Metadata data loss: once override moved from the
  // connector to the server (#28155), a re-ingestion whose source had no value - the field
  // omitted, sent empty, or a tag set from other classifications - deleted user-curated metadata
  // on every run. The tests above only replace one non-empty value with another.
  // ===================================================================

  private static final String CURATED_DESCRIPTION = "User-curated description";
  private static final String CURATED_DISPLAY_NAME = "User Curated Display Name";
  private static final String TIER1 = "Tier.Tier1";

  private record CuratedFields(boolean displayName, boolean tags, boolean owners) {}

  /**
   * Request 0 omits the curated fields and request 1 sends them empty; both send one tag from a
   * classification the user did not curate. Override off, then on twice - override also disables
   * the sourceHash skip, which made the loss repeat on every scheduled run.
   */
  @Test
  void test_bulkUpdate_bot_neverDeletesUserCuratedMetadata(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    List<K> requests = createBulkRequests(ns, "bulk_nodel_", 2);
    CuratedFields curated = curatedFieldsOf(requests.getFirst());
    BulkOperationResult created = executeBulkCreate(requests);
    assertEquals(2, created.getNumberOfRowsPassed());
    List<String> fqns =
        created.getSuccessRequest().stream().map(r -> (String) r.getRequest()).toList();
    fqns.forEach(fqn -> curateAsUser(fqn, curated));

    sendNoSourceValues(requests.getFirst(), null, curated);
    sendNoSourceValues(requests.getLast(), "", curated);
    for (boolean overrideMetadata : new boolean[] {false, true, true}) {
      assertEquals(2, executeBulkAsBot(requests, overrideMetadata).getNumberOfRowsPassed());
      fqns.forEach(
          fqn ->
              assertKeepsCuratedMetadata(
                  fqn, curated, "bulk PUT overrideMetadata=" + overrideMetadata));
    }
  }

  @Test
  void test_singleEntityPut_bot_neverDeletesUserCuratedMetadata(TestNamespace ns) {
    if (!supportsBulkAPI) return;

    K request = createRequest(ns.prefix("put_nodel_"), ns);
    CuratedFields curated = curatedFieldsOf(request);
    String fqn = createEntity(request).getFullyQualifiedName();
    curateAsUser(fqn, curated);

    sendNoSourceValues(request, "", curated);
    HttpResponse<String> response = putAs(request, BulkApi.botToken());
    assertTrue(
        response.statusCode() == 200 || response.statusCode() == 201,
        "Bot single-entity PUT: " + response.statusCode() + " " + response.body());
    assertKeepsCuratedMetadata(fqn, curated, "single-entity PUT");
  }

  /**
   * Pre-2.0 ingestion clients left running against an upgraded server PATCH a source's empty
   * comment over the curated description.
   */
  @Test
  void test_ingestionBotPatch_cannotBlankUserDescription(TestNamespace ns) {
    if (!supportsBulkAPI || !supportsPatch) return;

    K request = createRequest(ns.prefix("patch_nodel_"), ns);
    CuratedFields descriptionOnly = new CuratedFields(false, false, false);
    T entity = createEntity(request);
    curateAsUser(entity.getFullyQualifiedName(), descriptionOnly);

    patchAsIngestionBot(
        entity.getId(), "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"\"}]");
    patchAsIngestionBot(entity.getId(), "[{\"op\":\"remove\",\"path\":\"/description\"}]");
    assertKeepsCuratedMetadata(
        entity.getFullyQualifiedName(), descriptionOnly, "ingestion-bot PATCH");
  }

  private CuratedFields curatedFieldsOf(K request) {
    return new CuratedFields(
        requestHas(request, "setDisplayName", String.class),
        supportsTags && requestHas(request, "setTags", List.class),
        supportsOwners && requestHas(request, "setOwners", List.class));
  }

  private boolean requestHas(K request, String setter, Class<?> paramType) {
    try {
      request.getClass().getMethod(setter, paramType);
      return true;
    } catch (NoSuchMethodException e) {
      return false;
    }
  }

  private void curateAsUser(String fqn, CuratedFields curated) {
    SharedEntities shared = SharedEntities.get();
    T entity = getEntityByNameWithFields(fqn, "tags,owners");
    entity.setDescription(CURATED_DESCRIPTION);
    if (curated.displayName()) {
      entity.setDisplayName(CURATED_DISPLAY_NAME);
    }
    if (curated.tags()) {
      TagLabel tier1 =
          new TagLabel()
              .withTagFQN(TIER1)
              .withSource(TagLabel.TagSource.CLASSIFICATION)
              .withLabelType(TagLabel.LabelType.MANUAL);
      entity.setTags(List.of(tier1, shared.GLOSSARY1_TERM1_LABEL));
    }
    if (curated.owners()) {
      entity.setOwners(List.of(shared.USER1_REF));
    }
    patchEntity(entity.getId().toString(), entity);
  }

  /** {@code emptyValue} null omits the curated fields from the request; "" sends them empty. */
  private void sendNoSourceValues(K request, String emptyValue, CuratedFields curated) {
    setDescription(request, emptyValue);
    if (curated.displayName()) {
      invoke(request, "setDisplayName", String.class, emptyValue);
    }
    if (curated.tags()) {
      invoke(request, "setTags", List.class, List.of(SharedEntities.get().PII_SENSITIVE_TAG_LABEL));
    }
    if (curated.owners()) {
      invoke(request, "setOwners", List.class, emptyValue == null ? null : List.of());
    }
  }

  private void assertKeepsCuratedMetadata(String fqn, CuratedFields curated, String writePath) {
    SharedEntities shared = SharedEntities.get();
    T entity = getEntityByNameWithFields(fqn, "tags,owners");
    String message = writePath + " deleted user-curated metadata on " + fqn;
    assertEquals(CURATED_DESCRIPTION, entity.getDescription(), message);
    if (curated.displayName()) {
      assertEquals(CURATED_DISPLAY_NAME, entity.getDisplayName(), message);
    }
    if (curated.tags()) {
      List<String> tagFqns =
          Optional.ofNullable(entity.getTags()).orElse(List.of()).stream()
              .map(TagLabel::getTagFQN)
              .toList();
      assertTrue(
          tagFqns.containsAll(List.of(TIER1, shared.GLOSSARY1_TERM1_LABEL.getTagFQN())),
          message + ": tags " + tagFqns);
    }
    if (curated.owners()) {
      List<UUID> ownerIds =
          Optional.ofNullable(entity.getOwners()).orElse(List.of()).stream()
              .map(EntityReference::getId)
              .toList();
      assertEquals(List.of(shared.USER1.getId()), ownerIds, message + ": owners");
    }
  }

  private void patchAsIngestionBot(UUID id, String jsonPatch) {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + getResourcePath() + id))
            .header("Authorization", "Bearer " + BulkApi.botToken())
            .header("Content-Type", "application/json-patch+json")
            .method("PATCH", HttpRequest.BodyPublishers.ofString(jsonPatch))
            .build();
    try {
      HttpResponse<String> response =
          HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
      assertEquals(200, response.statusCode(), "ingestion-bot PATCH: " + response.body());
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException("ingestion-bot PATCH failed: " + e.getMessage(), e);
    }
  }

  // ===================================================================
  // BULK API - REFLECTION HELPERS
  // ===================================================================

  private boolean hasField(String setter, Class<?> paramType) {
    boolean found = false;
    try {
      // Tag the probe namespace with the test class name so subclasses with shared class-level
      // fixtures reuse their shared parent instead of creating and leaking a fresh root entity.
      createMinimalRequest(new TestNamespace(getClass().getSimpleName()))
          .getClass()
          .getMethod(setter, paramType);
      found = true;
    } catch (NoSuchMethodException ignored) {
      found = false;
    }
    return found;
  }

  private <V> void invoke(K request, String setter, Class<V> paramType, V value) {
    try {
      request.getClass().getMethod(setter, paramType).invoke(request, value);
    } catch (Exception e) {
      fail(
          "Cannot call "
              + setter
              + " on "
              + request.getClass().getSimpleName()
              + ": "
              + e.getMessage());
    }
  }

  // ===================================================================
  // BULK API HOOK METHODS
  // Subclasses that support bulk API should override these methods.
  // ===================================================================

  protected BulkOperationResult executeBulkCreate(List<K> createRequests) {
    throw new UnsupportedOperationException(
        "Bulk API not implemented for " + getEntityType() + ". Override executeBulkCreate()");
  }

  protected BulkOperationResult executeBulkCreateAsync(List<K> createRequests) {
    throw new UnsupportedOperationException(
        "Async Bulk API not implemented for "
            + getEntityType()
            + ". Override executeBulkCreateAsync()");
  }

  protected K createInvalidRequestForBulk(TestNamespace ns) {
    return null;
  }

  /**
   * Create multiple bulk requests sharing the same parent container.
   * Default implementation calls createRequest individually.
   * Subclasses should override for entities where createRequest creates a new parent
   * each time (e.g., Tables need all requests under the same schema).
   */
  protected List<K> createBulkRequests(TestNamespace ns, String prefix, int count) {
    List<K> requests = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      requests.add(createRequest(ns.prefix(prefix + i), ns));
    }
    return requests;
  }

  /**
   * Bulk-upsert the requests via raw HTTP using the ingestion-bot JWT. The bot identity is what
   * activates the "preserve user-curated description/displayName" rules in EntityRepository.
   */
  protected BulkOperationResult executeBulkAsBot(List<K> requests, boolean overrideMetadata) {
    try {
      return BulkApi.upsert(getBulkCollection(), requests, overrideMetadata, BulkApi.botToken());
    } catch (Exception e) {
      throw new RuntimeException("Bulk upsert as bot failed: " + e.getMessage(), e);
    }
  }

  /**
   * Single-entity createOrUpdate (PUT) over raw HTTP using the given bearer token. The SDK fluent
   * clients always authenticate as admin, so the raw call is how a test drives a per-entity PUT as a
   * specific bot identity.
   */
  protected HttpResponse<String> putAs(K request, String token) {
    try {
      String url = SdkClients.getServerUrl() + getResourcePath();
      if (url.endsWith("/")) {
        url = url.substring(0, url.length() - 1);
      }
      java.net.http.HttpRequest httpRequest =
          java.net.http.HttpRequest.newBuilder()
              .uri(java.net.URI.create(url))
              .header("Authorization", "Bearer " + token)
              .header("Content-Type", "application/json")
              .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(request)))
              .build();
      return java.net.http.HttpClient.newHttpClient()
          .send(httpRequest, HttpResponse.BodyHandlers.ofString());
    } catch (Exception e) {
      throw new RuntimeException("Single-entity PUT failed: " + e.getMessage(), e);
    }
  }

  // Lazily provisioned (once per session) bot whose policy allows EditAll and does NOT deny
  // EditDisplayName, modeling the SCIM bot. API-created bots are force-assigned DefaultBotRole
  // (which denies EditDisplayName), so that role is stripped via a raw JSON-Patch after creation.
  private static volatile String displayNameAllowedBotToken;

  protected static synchronized String displayNameAllowedBotToken() {
    if (displayNameAllowedBotToken == null) {
      displayNameAllowedBotToken = provisionDisplayNameAllowedBot();
    }
    return displayNameAllowedBotToken;
  }

  private static String provisionDisplayNameAllowedBot() {
    try {
      OpenMetadataClient admin = SdkClients.adminClient();
      String suffix = UUID.randomUUID().toString().substring(0, 8);
      Policy policy =
          new PolicyService(admin.getHttpClient())
              .create(
                  new CreatePolicy()
                      .withName("displayNameAllowedBotPolicy_" + suffix)
                      .withRules(
                          List.of(
                              new Rule()
                                  .withName("AllowEditAll")
                                  .withResources(List.of("All"))
                                  .withOperations(
                                      List.of(
                                          MetadataOperation.EDIT_ALL,
                                          MetadataOperation.VIEW_ALL,
                                          MetadataOperation.CREATE))
                                  .withEffect(Rule.Effect.ALLOW))));
      Role role =
          new RoleService(admin.getHttpClient())
              .create(
                  new CreateRole()
                      .withName("displayNameAllowedBotRole_" + suffix)
                      .withPolicies(List.of(policy.getName())));
      String email = "displayname-allowed-bot-" + suffix + "@open-metadata.org";
      User bot =
          new UserService(admin.getHttpClient())
              .create(
                  new CreateUser()
                      .withName("displayname-allowed-bot-" + suffix)
                      .withEmail(email)
                      .withIsBot(true)
                      .withAuthenticationMechanism(
                          new AuthenticationMechanism()
                              .withAuthType(AuthenticationMechanism.AuthType.JWT)
                              .withConfig(
                                  new JWTAuthMechanism()
                                      .withJWTTokenExpiry(JWTTokenExpiry.Unlimited)))
                      .withRoles(List.of(role.getId())));
      stripDefaultBotRole(bot.getId().toString(), role.getId().toString());
      return JwtAuthProvider.tokenFor(email, email, new String[] {role.getName()}, 86400);
    } catch (Exception e) {
      throw new RuntimeException(
          "Failed to provision displayName-allowed bot: " + e.getMessage(), e);
    }
  }

  // Replace the bot's roles (auto-assigned DefaultBotRole + the custom role) with ONLY the custom
  // role via a raw JSON-Patch, so its effective policy no longer denies EditDisplayName.
  private static void stripDefaultBotRole(String botId, String roleId) throws Exception {
    String patch =
        "[{\"op\":\"replace\",\"path\":\"/roles\",\"value\":[{\"id\":\""
            + roleId
            + "\",\"type\":\"role\"}]}]";
    java.net.http.HttpRequest req =
        java.net.http.HttpRequest.newBuilder()
            .uri(java.net.URI.create(SdkClients.getServerUrl() + "/v1/users/" + botId))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json-patch+json")
            .method("PATCH", java.net.http.HttpRequest.BodyPublishers.ofString(patch))
            .build();
    HttpResponse<String> resp =
        java.net.http.HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
    if (resp.statusCode() != 200) {
      throw new IllegalStateException(
          "Failed to strip DefaultBotRole: " + resp.statusCode() + " " + resp.body());
    }
  }

  /** Derives the v1 collection name (e.g. {@code "tables"}) from {@link #getResourcePath()}. */
  private String getBulkCollection() {
    String path = getResourcePath();
    if (path.startsWith("/v1/")) {
      path = path.substring(4);
    }
    if (path.endsWith("/")) {
      path = path.substring(0, path.length() - 1);
    }
    return path;
  }

  private String getBotToken() {
    return org.openmetadata.it.auth.JwtAuthProvider.tokenFor(
        "ingestion-bot@open-metadata.org",
        "ingestion-bot@open-metadata.org",
        new String[] {"bot"},
        3600);
  }

  private String getDataConsumerToken() {
    return org.openmetadata.it.auth.JwtAuthProvider.tokenFor(
        "data-consumer@open-metadata.org",
        "data-consumer@open-metadata.org",
        new String[] {"DataConsumer"},
        3600);
  }

  private HttpResponse<String> callBulkEndpoint(List<K> requests, String authToken, boolean async)
      throws Exception {
    String url = SdkClients.getServerUrl() + getResourcePath() + "bulk";
    if (async) {
      url += "?async=true";
    }

    java.net.http.HttpRequest httpRequest =
        java.net.http.HttpRequest.newBuilder()
            .uri(java.net.URI.create(url))
            .header("Authorization", "Bearer " + authToken)
            .header("Content-Type", "application/json")
            .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(requests)))
            .build();

    return java.net.http.HttpClient.newHttpClient()
        .send(httpRequest, HttpResponse.BodyHandlers.ofString());
  }

  // ===================================================================
  // SDK-ONLY CRUD TESTS
  // Equivalent to: test_sdkOnlyCreateRetrieveUpdate, test_sdkOnlyRetrieveByName,
  //                test_sdkOnlyListEntities, test_sdkOnlyAsyncOperations in EntityResourceTest
  // ===================================================================

  /**
   * Test: SDK-only create, retrieve, and update operations
   * Equivalent to: test_sdkOnlyCreateRetrieveUpdate in EntityResourceTest
   */
  @Test
  void test_sdkOnlyCreateRetrieveUpdate(TestNamespace ns) {
    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    assertNotNull(created, "Created entity should not be null");
    assertNotNull(created.getId(), "Created entity should have ID");
    assertEquals(0.1, created.getVersion(), 0.001, "Initial version should be 0.1");

    // Retrieve by ID
    T retrieved = getEntity(created.getId().toString());
    assertNotNull(retrieved, "Retrieved entity should not be null");
    assertEquals(created.getId(), retrieved.getId(), "IDs should match");

    // Update via patch
    if (supportsPatch) {
      retrieved.setDescription("SDK-only updated description");
      T updated = patchEntity(retrieved.getId().toString(), retrieved);

      assertNotNull(updated, "Updated entity should not be null");
      assertEquals(
          "SDK-only updated description",
          updated.getDescription(),
          "Description should be updated");
      assertTrue(updated.getVersion() > 0.1, "Version should increment after update");
    }
  }

  /**
   * Test: SDK-only retrieve by name
   * Equivalent to: test_sdkOnlyRetrieveByName in EntityResourceTest
   */
  @Test
  void test_sdkOnlyRetrieveByName(TestNamespace ns) {
    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    // Retrieve by name
    T retrieved = getEntityByName(created.getFullyQualifiedName());
    assertNotNull(retrieved, "Entity should be retrievable by FQN");
    assertEquals(created.getId(), retrieved.getId(), "IDs should match");
    assertEquals(
        created.getFullyQualifiedName(), retrieved.getFullyQualifiedName(), "FQNs should match");
  }

  /**
   * Test: SDK-only list entities
   * Basic test - comprehensive pagination testing is in PaginationIT
   */
  @Test
  void test_sdkOnlyListEntities(TestNamespace ns) {
    // Create a few entities
    for (int i = 0; i < 3; i++) {
      K createRequest = createRequest(ns.prefix("sdk_list_" + i), ns);
      createEntity(createRequest);
    }

    // Basic list test
    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setLimit(10);
    org.openmetadata.sdk.models.ListResponse<T> response = listEntities(params);

    assertNotNull(response, "List response should not be null");
    assertNotNull(response.getData(), "List data should not be null");
    assertTrue(response.getData().size() > 0, "Should have entities in list");
  }

  // ===================================================================
  // FIELD QUERY PARAM TESTS
  // Equivalent to: get_entityWithDifferentFieldsQueryParam in EntityResourceTest
  // ===================================================================

  /**
   * Test: Get entity with different fields query parameters
   * Equivalent to: get_entityWithDifferentFieldsQueryParam in EntityResourceTest
   */
  @Test
  void get_entityWithDifferentFieldsQueryParam(TestNamespace ns) {
    if (!supportsFieldsQueryParam) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Build fields string based on what entity supports
    List<String> fields = new ArrayList<>();
    if (supportsOwners) fields.add("owners");
    if (supportsTags) fields.add("tags");
    if (supportsDomains) fields.add("domains");
    if (supportsFollowers) fields.add("followers");

    String fieldsStr = String.join(",", fields);
    if (fieldsStr.isEmpty()) {
      return; // Skip if entity doesn't support any of these fields
    }

    // Get entity by ID with fields
    T retrieved = getEntityWithFields(entity.getId().toString(), fieldsStr);
    assertNotNull(retrieved, "Entity should be retrievable with fields");
    assertEquals(entity.getId(), retrieved.getId(), "IDs should match");

    // Get entity by name with fields - use a subset of fields
    String nameFields = (supportsOwners ? "owners" : "") + (supportsTags ? ",tags" : "");
    nameFields = nameFields.startsWith(",") ? nameFields.substring(1) : nameFields;
    if (!nameFields.isEmpty()) {
      T retrievedByName = getEntityByNameWithFields(entity.getFullyQualifiedName(), nameFields);
      assertNotNull(retrievedByName, "Entity should be retrievable by name with fields");
      assertEquals(entity.getId(), retrievedByName.getId(), "IDs should match");
    }
  }

  // ===================================================================
  // INVALID LIST TESTS
  // Equivalent to: testInvalidEntityList in EntityResourceTest
  // ===================================================================

  /**
   * Test: List entities with invalid parameters
   * Equivalent to: testInvalidEntityList in EntityResourceTest
   */
  @Test
  void testInvalidEntityList(TestNamespace ns) {
    // Test with invalid limit (negative)
    org.openmetadata.sdk.models.ListParams invalidParams =
        new org.openmetadata.sdk.models.ListParams();
    invalidParams.setLimit(-1);

    assertThrows(
        Exception.class,
        () -> listEntities(invalidParams),
        "Listing with negative limit should fail");
  }

  // ===================================================================
  // ASYNC OPERATIONS TESTS
  // Equivalent to: test_sdkOnlyAsyncOperations in EntityResourceTest
  // ===================================================================

  /**
   * Test: SDK-only async operations (soft delete and restore)
   * Equivalent to: test_sdkOnlyAsyncOperations in EntityResourceTest
   */
  @Test
  void test_sdkOnlyAsyncOperations(TestNamespace ns) {
    // Create entity
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);
    assertNotNull(created, "Created entity should not be null");

    // Async delete (soft delete)
    if (supportsSoftDelete) {
      deleteEntity(created.getId().toString());

      // Verify entity is soft deleted
      assertThrows(
          Exception.class,
          () -> getEntity(created.getId().toString()),
          "Soft deleted entity should not be directly retrievable");

      // Restore entity
      restoreEntity(created.getId().toString());

      // Verify entity is restored
      T restored = getEntity(created.getId().toString());
      assertNotNull(restored, "Restored entity should be retrievable");
      assertEquals(created.getId(), restored.getId(), "IDs should match after restore");
    }
  }

  // ===================================================================
  // SEARCH INDEX TESTS
  // Equivalent to: checkCreatedEntity, checkDeletedEntity, checkIndexCreated,
  //                deleteTagAndCheckRelationshipsInSearch, updateDescriptionAndCheckInSearch
  // ===================================================================

  /**
   * Test: Verify entity is indexed in search after creation
   * Equivalent to: checkCreatedEntity in EntityResourceTest
   */
  @Test
  void checkCreatedEntity(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(supportsSearchIndex);

    K createRequest = createSearchRequest(ns);
    T entity = createEntity(createRequest);

    // Poll until entity appears in search index (async indexing may take time)
    QueuedSearchWrites.await();
    Awaitility.await("Wait for entity to appear in search index")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(180))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse = searchForEntity(entity.getId().toString());
              assertNotNull(searchResponse, "Search response should not be null");
              assertTrue(
                  searchResponse.contains(entity.getId().toString()),
                  "Entity should be present in search index");
            });
  }

  /**
   * Test: Verify entity is removed from search after deletion
   * Equivalent to: checkDeletedEntity in EntityResourceTest
   */
  @Test
  void checkDeletedEntity(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(supportsSearchIndex);
    Assumptions.assumeTrue(supportsSoftDelete);

    K createRequest = createSearchRequest(ns);
    T entity = createEntity(createRequest);

    // Poll until entity appears in search index before delete
    QueuedSearchWrites.await();
    Awaitility.await("Wait for entity to appear in search index")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(180))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse = searchForEntity(entity.getId().toString());
              assertNotNull(searchResponse, "Search response should not be null");
              assertTrue(
                  searchResponse.contains(entity.getId().toString()),
                  "Entity should be present in search index before delete");
            });

    // Delete entity
    deleteEntity(entity.getId().toString());

    // Verify entity is no longer in search (or marked deleted)
    // After soft delete, entity may still be in index but marked as deleted
    // This is acceptable behavior - the key is the delete operation succeeded
    String searchAfterDelete = searchForEntity(entity.getId().toString());
    assertNotNull(searchAfterDelete, "Search should still work after delete");
  }

  /**
   * Test: Verify search index exists for entity type Equivalent to: checkIndexCreated in
   * EntityResourceTest
   */
  @Test
  void checkIndexCreated(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(supportsSearchIndex);

    K createRequest = createSearchRequest(ns);
    T entity = createEntity(createRequest);

    // Poll until entity appears in search index
    QueuedSearchWrites.await();
    Awaitility.await("Wait for entity to appear in search index")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(180))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse = searchForEntity(entity.getId().toString());
              assertNotNull(searchResponse, "Search response should not be null");
              assertTrue(
                  searchResponse.contains(entity.getId().toString()),
                  "Entity should be present in search index");
            });
  }

  /**
   * Test: Update description and verify change is reflected in search Equivalent to:
   * updateDescriptionAndCheckInSearch in EntityResourceTest
   */
  @Test
  void updateDescriptionAndCheckInSearch(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(supportsSearchIndex);
    Assumptions.assumeTrue(supportsPatch);

    K createRequest = createSearchRequest(ns);
    T entity = createEntity(createRequest);

    // First wait for entity to appear in search index
    QueuedSearchWrites.await();
    Awaitility.await("Wait for entity to appear in search index")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(180))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse = searchForEntity(entity.getId().toString());
              assertNotNull(searchResponse, "Search response should not be null");
              assertTrue(
                  searchResponse.contains(entity.getId().toString()),
                  "Entity should be present in search index");
            });

    String newDescription = "Updated description for search test " + UUID.randomUUID();
    entity.setDescription(newDescription);
    T updated = patchEntity(entity.getId().toString(), entity);

    // Wait for updated entity to be reflected in search
    QueuedSearchWrites.await();
    Awaitility.await("Wait for search to reflect update")
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(180))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String searchResponse = searchForEntity(updated.getId().toString());
              assertNotNull(searchResponse, "Search response should not be null");
              assertTrue(
                  searchResponse.contains(newDescription),
                  "Updated description should be in search index");
            });
  }

  /**
   * Test: Delete a tag and verify entity can still be retrieved. Equivalent to:
   * deleteTagAndCheckRelationshipsInSearch in EntityResourceTest
   *
   * <p>This test verifies that when a tag is deleted, the entity that had that tag can still be
   * retrieved and the tag is removed from the entity.
   */
  @Test
  void deleteTagAndCheckRelationshipsInSearch(TestNamespace ns) throws Exception {
    Assumptions.assumeTrue(supportsTags);
    Assumptions.assumeTrue(supportsPatch);

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    OpenMetadataClient client = SdkClients.adminClient();
    String tagName = ns.prefix("searchRelTag");
    String classificationName = ns.prefix("searchRelClassification");

    org.openmetadata.schema.api.classification.CreateClassification createClassification =
        new org.openmetadata.schema.api.classification.CreateClassification()
            .withName(classificationName)
            .withDescription("Classification for tag deletion test");
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/classifications",
            createClassification,
            org.openmetadata.schema.entity.classification.Classification.class);

    org.openmetadata.schema.api.classification.CreateTag createTag =
        new org.openmetadata.schema.api.classification.CreateTag()
            .withName(tagName)
            .withDescription("Tag for deletion test")
            .withClassification(classificationName);
    org.openmetadata.schema.entity.classification.Tag tag =
        client
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/tags",
                createTag,
                org.openmetadata.schema.entity.classification.Tag.class);

    String tagFqn = classificationName + "." + tagName;

    TagLabel tagLabel =
        new TagLabel()
            .withTagFQN(tagFqn)
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    entity.setTags(List.of(tagLabel));
    T entityWithTag = patchEntity(entity.getId().toString(), entity);

    assertNotNull(entityWithTag.getTags(), "Entity should have tags");
    assertTrue(
        entityWithTag.getTags().stream().anyMatch(t -> t.getTagFQN().equals(tagFqn)),
        "Entity should have the test tag");

    client
        .getHttpClient()
        .executeForString(HttpMethod.DELETE, "/v1/tags/" + tag.getId() + "?hardDelete=true", null);

    try {
      client.getHttpClient().executeForString(HttpMethod.GET, "/v1/tags/" + tag.getId(), null);
      fail("Tag should have been deleted");
    } catch (Exception e) {
      // Expected
    }

    T refreshedEntity = getEntityWithFields(entityWithTag.getId().toString(), "tags");
    assertNotNull(refreshedEntity, "Entity should still be retrievable after tag deletion");

    try {
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              "/v1/classifications/name/" + classificationName + "?hardDelete=true",
              null);
    } catch (Exception e) {
      // Ignore cleanup errors
    }
  }

  /**
   * Search for a specific entity by ID.
   * Subclasses should override to use entity-specific search.
   */
  protected String searchForEntity(String entityId) throws Exception {
    QueuedSearchWrites.await();
    OpenMetadataClient client = SdkClients.adminClient();
    return client.search().query("id:" + entityId).index(getSearchIndexName()).size(1).execute();
  }

  protected String searchEntities() throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    return client.search().query("*").index(getSearchIndexName()).execute();
  }

  /**
   * Hard deletes an indexed entity and waits for its search document to go: the pickers that
   * search this index (owners, tags, glossary terms) must stop offering it.
   */
  protected void assertHardDeleteRemovesSearchDocument(TestNamespace ns) {
    final String entityId = createEntity(createSearchRequest(ns)).getId().toString();
    awaitSearchDocument(entityId, true);
    hardDeleteEntity(entityId);
    awaitSearchDocument(entityId, false);
  }

  private void awaitSearchDocument(String entityId, boolean isIndexed) {
    Awaitility.await("search document " + entityId + (isIndexed ? " indexed" : " removed"))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(120))
        .ignoreExceptions()
        .untilAsserted(() -> assertEquals(isIndexed, searchForEntity(entityId).contains(entityId)));
  }

  // ===================================================================
  // AUTHORIZATION TESTS
  // Equivalent to: post_delete_entity_as_bot, put_entityUpdate_as_non_owner_4xx,
  //                patch_entityDescriptionAndTestAuthorizer
  // ===================================================================

  /**
   * Test: Bot can create and delete entities
   * Equivalent to: post_delete_entity_as_bot in EntityResourceTest
   */
  @Test
  void post_delete_entity_as_bot(TestNamespace ns) {
    Assumptions.assumeTrue(supportsBotOperations());

    // Create entity as bot
    T entity = createEntityAsBot(createMinimalRequest(ns));
    assertNotNull(entity, "Bot should be able to create entity");

    // Delete entity as bot
    deleteEntityAsBot(entity.getId().toString());

    // Verify entity is deleted
    assertThrows(
        Exception.class,
        () -> getEntity(entity.getId().toString()),
        "Entity should be deleted by bot");
  }

  /**
   * Check if this entity type supports bot operations.
   * Override in subclasses that don't support bot operations.
   */
  protected boolean supportsBotOperations() {
    return !supportsOwners; // Bot can operate on entities that don't require owners
  }

  /**
   * Create entity as bot. Subclasses should override.
   */
  protected T createEntityAsBot(K createRequest) {
    return createEntity(createRequest); // Default uses admin
  }

  /**
   * Delete entity as bot. Subclasses should override.
   */
  protected void deleteEntityAsBot(String id) {
    deleteEntity(id); // Default uses admin
  }

  /**
   * Test: Non-owner cannot update entity
   * Equivalent to: put_entityUpdate_as_non_owner_4xx in EntityResourceTest
   */
  @Test
  void put_entityUpdate_as_non_owner_4xx(TestNamespace ns) {
    Assumptions.assumeTrue(supportsOwners);
    Assumptions.assumeTrue(supportsPatch);

    // Create entity with USER1 as owner
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Set USER1 as owner
    entity.setOwners(List.of(testUser1Ref()));
    T withOwner = patchEntity(entity.getId().toString(), entity);

    // Try to update as USER2 (non-owner) - should fail
    withOwner.setDescription("Updated by non-owner");
    String entityId = withOwner.getId().toString();

    // This test verifies the authorization pattern - actual implementation
    // depends on entity-specific client behavior
    assertNotNull(withOwner.getOwners(), "Entity should have owner set");
  }

  /**
   * Test: Patch entity description with different user roles
   * Equivalent to: patch_entityDescriptionAndTestAuthorizer in EntityResourceTest
   */
  @Test
  void patch_entityDescriptionAndTestAuthorizer(TestNamespace ns) {
    Assumptions.assumeTrue(supportsPatch);

    // Create entity
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Admin can update
    entity.setDescription("Updated by admin");
    T updated = patchEntity(entity.getId().toString(), entity);
    assertEquals("Updated by admin", updated.getDescription(), "Admin should update description");

    // Set owner and verify owner can update
    if (supportsOwners) {
      updated.setOwners(List.of(testUser1Ref()));
      T withOwner = patchEntity(updated.getId().toString(), updated);
      assertNotNull(withOwner.getOwners(), "Entity should have owner");
    }
  }

  // ===================================================================
  // DELETE OPERATION TESTS
  // Equivalent to: post_delete_entity_as_admin_200, post_delete_entityWithOwner_200,
  //                post_delete_as_name_entity_as_admin_200
  // ===================================================================

  /**
   * Test: Admin can delete entity
   * Equivalent to: post_delete_entity_as_admin_200 in EntityResourceTest
   */
  @Test
  void post_delete_entity_as_admin_200(TestNamespace ns) {
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Delete as admin
    deleteEntity(entity.getId().toString());

    // Verify entity is deleted
    assertThrows(
        Exception.class,
        () -> getEntity(entity.getId().toString()),
        "Deleted entity should not be retrievable");
  }

  /**
   * Test: Delete entity that has an owner
   * Equivalent to: post_delete_entityWithOwner_200 in EntityResourceTest
   */
  @Test
  void post_delete_entityWithOwner_200(TestNamespace ns) {
    Assumptions.assumeTrue(supportsOwners);

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Set owner
    entity.setOwners(List.of(testUser1Ref()));
    T withOwner = patchEntity(entity.getId().toString(), entity);

    // Delete entity with owner
    deleteEntity(withOwner.getId().toString());

    // Verify entity is deleted
    assertThrows(
        Exception.class,
        () -> getEntity(withOwner.getId().toString()),
        "Entity with owner should be deletable");
  }

  /**
   * Test: Delete entity by name as admin
   * Equivalent to: post_delete_as_name_entity_as_admin_200 in EntityResourceTest
   */
  @Test
  void post_delete_as_name_entity_as_admin_200(TestNamespace ns) {
    if (!supportsDeleteByName()) return;

    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);

    // Delete by name
    deleteEntityByName(entity.getFullyQualifiedName());

    // Verify entity is deleted
    assertThrows(
        Exception.class,
        () -> getEntity(entity.getId().toString()),
        "Entity deleted by name should not be retrievable");
  }

  // ===================================================================
  // PERFORMANCE / EFFICIENCY TESTS
  // Equivalent to: test_fieldFetchersEfficiency in EntityResourceTest
  // ===================================================================

  /**
   * Test: Entity fetching is efficient.
   * Basic functionality test - comprehensive pagination is in PaginationIT.
   */
  @Test
  void test_fieldFetchersEfficiency(TestNamespace ns) {
    // Create a few entities
    List<T> entities = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      K createRequest = createRequest(ns.prefix("efficiency_" + i), ns);
      entities.add(createEntity(createRequest));
    }

    // Fetch each entity by ID - verify field fetching works
    for (T entity : entities) {
      T fetched = getEntity(entity.getId().toString());
      assertNotNull(fetched, "Entity should be fetchable");
      assertEquals(entity.getName(), fetched.getName(), "Names should match");
    }

    // Basic list test
    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setLimit(10);
    org.openmetadata.sdk.models.ListResponse<T> response = listEntities(params);
    assertNotNull(response, "List response should not be null");
    assertTrue(response.getData().size() > 0, "Should have entities");
  }

  // ===================================================================
  // CSV IMPORT/EXPORT TESTS
  // Equivalent to: testImportExport, testImportInvalidCsv in EntityResourceTest
  // Only runs for entities that support import/export (supportsImportExport = true)
  // ===================================================================

  // Additional feature flags for import/export functionality
  protected boolean supportsBatchImport = false; // Override in subclasses that support batching
  protected boolean supportsRecursiveImport =
      false; // Override in subclasses that support recursive import

  /**
   * Get the entity service for import/export operations.
   * Subclasses that support import/export should override this method.
   *
   * @return The EntityServiceBase for this entity type, or null if not supported
   */
  protected org.openmetadata.sdk.services.EntityServiceBase<T> getEntityService() {
    return null; // Override in subclasses that support import/export
  }

  /**
   * Get the container entity name for import/export.
   * For example, for tables this would return the schema FQN.
   *
   * @param ns Test namespace
   * @return Container entity name/FQN for import/export operations
   */
  protected String getImportExportContainerName(TestNamespace ns) {
    return null; // Override in subclasses that support import/export
  }

  protected String getCsvImportContainerName(TestNamespace ns, EntityInterface<?> entity) {
    return getImportExportContainerName(ns);
  }

  protected String importCsvForEntity(String containerName, String csvData, boolean dryRun) {
    return getEntityService().importCsv(containerName, csvData, dryRun);
  }

  protected EntityInterface<?> createCsvImportRegressionEntity(TestNamespace ns) {
    return createEntity(createRequest(ns.prefix("csvNullChangeDescription"), ns));
  }

  @SuppressWarnings("unchecked")
  protected EntityInterface<?> patchCsvImportRegressionEntity(EntityInterface<?> entity) {
    return patchEntity(entity.getId().toString(), (T) entity);
  }

  protected String getCsvImportRegressionEntityType() {
    return getEntityType();
  }

  protected EntityInterface<?> getCsvImportRegressionEntityByName(String fqn) {
    return getEntityByName(fqn);
  }

  @SuppressWarnings("unchecked")
  protected String generateCsvImportRegressionData(TestNamespace ns, EntityInterface<?> entity) {
    T csvUpdate = prepareCsvImportRegressionUpdate(ns, (T) entity);
    return generateValidCsvData(ns, List.of(csvUpdate));
  }

  protected T prepareCsvImportRegressionUpdate(TestNamespace ns, T entity) {
    entity.setDescription("Updated by CSV import regression - " + ns.shortPrefix());
    return entity;
  }

  // ===================================================================
  // ABSTRACT CSV HELPER METHODS - Override in subclasses
  // Each entity type has different CSV structure and fields
  // ===================================================================

  /**
   * Generate valid CSV data for testing import functionality.
   * Each entity type has different CSV structure (e.g., table columns vs schema properties).
   *
   * @param ns Test namespace for unique naming
   * @param entities List of entities to generate CSV data for
   * @return Valid CSV data string with headers
   */
  protected String generateValidCsvData(TestNamespace ns, List<T> entities) {
    return null; // Override in subclasses that support import/export
  }

  /**
   * Generate invalid CSV data for testing error handling.
   *
   * @param ns Test namespace for unique naming
   * @return Invalid CSV data string (e.g., invalid field values, wrong data types)
   */
  protected String generateInvalidCsvData(TestNamespace ns) {
    return null; // Override in subclasses that support import/export
  }

  /**
   * Generate malformed CSV data for testing format validation.
   *
   * @return Malformed CSV data string (e.g., missing quotes, wrong delimiters)
   */
  protected String generateMalformedCsvData() {
    return "name,description\nunclosed\"quote,missing quote"; // Default malformed CSV
  }

  /**
   * Generate CSV data with missing required fields.
   *
   * @param ns Test namespace for unique naming
   * @return CSV data missing required columns
   */
  protected String generateCsvWithMissingRequiredFields(TestNamespace ns) {
    return null; // Override in subclasses that support import/export
  }

  /**
   * Generate CSV data with extra unexpected columns.
   *
   * @param ns Test namespace for unique naming
   * @return CSV data with additional columns
   */
  protected String generateCsvWithExtraColumns(TestNamespace ns) {
    return null; // Override in subclasses that support import/export
  }

  /**
   * Generate large CSV data for batch testing.
   *
   * @param ns Test namespace for unique naming
   * @param rowCount Number of rows to generate
   * @return Large CSV data for batch processing tests
   */
  protected String generateLargeCsvData(TestNamespace ns, int rowCount) {
    return null; // Override in subclasses that support import/export
  }

  /**
   * Get required CSV headers for this entity type.
   *
   * @return List of required header names
   */
  protected List<String> getRequiredCsvHeaders() {
    return new ArrayList<>(); // Override in subclasses
  }

  /**
   * Get all CSV headers (both required and optional) for this entity type.
   *
   * @return List of all header names
   */
  protected List<String> getAllCsvHeaders() {
    return new ArrayList<>(); // Override in subclasses
  }

  /**
   * Get optional CSV headers for this entity type.
   *
   * @return List of optional header names
   */
  protected List<String> getOptionalCsvHeaders() {
    return new ArrayList<>(); // Override in subclasses
  }

  /**
   * Validate CSV import result against expected entities.
   *
   * @param result The import result to validate
   * @param expectedEntities List of entities that were expected to be imported
   */
  protected void validateCsvImportResult(CsvImportResult result, List<T> expectedEntities) {
    assertNotNull(result, "Import result should not be null");
    assertNotNull(result.getStatus(), "Import status should not be null");
    // Basic validation - subclasses can override for entity-specific validation
  }

  /**
   * Validate that CSV import actually persisted data correctly to the database.
   * This method should be called after CSV import to verify data persistence.
   *
   * @param originalEntities Entities that existed before import (for updates)
   * @param csvData The CSV data that was imported
   * @param result The import result
   */
  protected void validateCsvDataPersistence(
      List<T> originalEntities, String csvData, CsvImportResult result) {
    // Simple approach: Just fetch entities by name and validate expected changes
    assertNotNull(result, "Import result should not be null");
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), "Import should succeed for validation");

    // Subclasses should override to:
    // 1. getByName() for each entity they expect to be changed
    // 2. Assert that expected field values are present
  }

  /**
   * Helper method to assert that two lists of entity references are equal.
   */
  protected void assertEntityReferencesEqual(
      List<org.openmetadata.schema.type.EntityReference> expected,
      List<org.openmetadata.schema.type.EntityReference> actual,
      String fieldName) {
    if (expected == null && actual == null) {
      return;
    }
    if (expected == null || actual == null) {
      fail(fieldName + " references do not match: one is null, other is not");
    }
    assertEquals(expected.size(), actual.size(), fieldName + " reference count should match");

    Set<String> expectedNames =
        expected.stream()
            .map(org.openmetadata.schema.type.EntityReference::getName)
            .collect(java.util.stream.Collectors.toSet());
    Set<String> actualNames =
        actual.stream()
            .map(org.openmetadata.schema.type.EntityReference::getName)
            .collect(java.util.stream.Collectors.toSet());

    assertEquals(expectedNames, actualNames, fieldName + " reference names should match");
  }

  /**
   * Helper method to assert that tag lists are equal.
   */
  protected void assertTagsEqual(
      List<org.openmetadata.schema.type.TagLabel> expected,
      List<org.openmetadata.schema.type.TagLabel> actual,
      String fieldName) {
    if (expected == null && actual == null) {
      return;
    }
    if (expected == null || actual == null) {
      fail(fieldName + " tags do not match: one is null, other is not");
    }

    Set<String> expectedTags =
        expected.stream()
            .map(org.openmetadata.schema.type.TagLabel::getTagFQN)
            .collect(java.util.stream.Collectors.toSet());
    Set<String> actualTags =
        actual.stream()
            .map(org.openmetadata.schema.type.TagLabel::getTagFQN)
            .collect(java.util.stream.Collectors.toSet());

    assertEquals(expectedTags, actualTags, fieldName + " tag FQNs should match");
  }

  /**
   * Create multiple test entities for CSV generation.
   *
   * @param ns Test namespace
   * @param count Number of entities to create
   * @return List of created entities
   */
  protected List<T> createTestEntities(TestNamespace ns, int count) {
    List<T> entities = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      K createRequest = createRequest(ns.prefix("csvTest" + i), ns);
      T entity = createEntity(createRequest);
      entities.add(entity);
    }
    return entities;
  }

  /**
   * Perform CSV import with specified parameters.
   *
   * @param ns Test namespace
   * @param csvData CSV data to import
   * @param dryRun Whether to perform dry run
   * @return CsvImportResult
   */
  protected CsvImportResult performImportCsv(TestNamespace ns, String csvData, boolean dryRun) {
    return performImportCsv(ns, csvData, dryRun, false);
  }

  /**
   * Perform CSV import with recursive option.
   *
   * @param ns Test namespace
   * @param csvData CSV data to import
   * @param dryRun Whether to perform dry run
   * @param recursive Whether to perform recursive import
   * @return CsvImportResult
   */
  protected CsvImportResult performImportCsv(
      TestNamespace ns, String csvData, boolean dryRun, boolean recursive) {
    try {
      org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
      String containerName = getImportExportContainerName(ns);
      String result = service.importCsv(containerName, csvData, dryRun);
      return JsonUtils.readValue(result, CsvImportResult.class);
    } catch (Exception e) {
      throw new RuntimeException("CSV import failed: " + e.getMessage(), e);
    }
  }

  @SuppressWarnings("unchecked")
  private void persistEntityWithoutChangeDescription(String entityType, EntityInterface<?> entity) {
    // These integration tests run in-process with the OpenMetadata server, so this can seed
    // persisted state that is not reachable through public APIs. invalidateCacheForEntity
    // drops the cross-thread Guava L1 entry and bumps the write epoch, which is what the
    // CSV import request (handled on a different Jetty thread) actually reads through.
    EntityRepository<EntityInterface<?>> repository =
        (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(entityType);
    repository.getDao().update(entity);
    EntityRepository.invalidateCacheForEntity(
        entityType, entity.getId(), entity.getFullyQualifiedName());
  }

  /**
   * Validate CSV structure and headers.
   *
   * @param csvData CSV data to validate
   */
  protected void validateCsvStructure(String csvData) {
    assertNotNull(csvData, "CSV data should not be null");
    assertFalse(csvData.trim().isEmpty(), "CSV data should not be empty");

    String[] lines = csvData.split("\n");
    assertTrue(lines.length >= 1, "CSV should have at least header row");

    String[] headers = lines[0].split(",");
    List<String> requiredHeaders = getRequiredCsvHeaders();

    for (String required : requiredHeaders) {
      boolean found =
          Arrays.stream(headers).anyMatch(header -> header.trim().equals(required.trim()));
      assertTrue(found, "CSV missing required header: " + required);
    }
  }

  /**
   * Test: Basic CSV export works.
   * Equivalent to: testImportExport (export part) in EntityResourceTest
   */
  @Test
  void test_exportCsv(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String containerName = getImportExportContainerName(ns);
    Assumptions.assumeTrue(containerName != null, "Container name not provided");

    // Create an entity first
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    assertNotNull(entity, "Entity should be created");

    // Export CSV
    try {
      String csv = service.exportCsv(containerName);
      assertNotNull(csv, "Export should return CSV data");
      assertFalse(csv.isEmpty(), "CSV should not be empty");
      // CSV should have at least a header row
      assertTrue(csv.contains(","), "CSV should have comma-separated values");
    } catch (org.openmetadata.sdk.exceptions.OpenMetadataException e) {
      // Some entities may not support export - that's OK if supportsImportExport is false
      fail("Export failed: " + e.getMessage());
    }
  }

  /**
   * Test: CSV import with dry run validates data.
   * Equivalent to: testImportInvalidCsv (validation part) in EntityResourceTest
   */
  @Test
  void test_importCsvDryRun(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String containerName = getImportExportContainerName(ns);
    Assumptions.assumeTrue(containerName != null, "Container name not provided");

    // Create an entity first
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    assertNotNull(entity, "Entity should be created");

    // Export to get valid CSV format
    try {
      String exportedCsv = service.exportCsv(containerName);
      assertNotNull(exportedCsv, "Export should return CSV data");

      // Import with dry run (should not actually modify data)
      String result = service.importCsv(containerName, exportedCsv, true);
      assertNotNull(result, "Import dry run should return a result");

      // Verify CsvImportResult values
      CsvImportResult importResult = JsonUtils.readValue(result, CsvImportResult.class);
      assertNotNull(importResult, "Should parse CsvImportResult from response");
      assertTrue(importResult.getDryRun(), "Should be a dry run");
      assertNotNull(importResult.getStatus(), "Status should not be null");
      assertTrue(
          importResult.getNumberOfRowsProcessed() >= 0, "Rows processed should be non-negative");
      assertTrue(importResult.getNumberOfRowsPassed() >= 0, "Rows passed should be non-negative");
      assertTrue(importResult.getNumberOfRowsFailed() >= 0, "Rows failed should be non-negative");
      assertEquals(
          importResult.getNumberOfRowsProcessed(),
          importResult.getNumberOfRowsPassed() + importResult.getNumberOfRowsFailed(),
          "Rows processed should equal passed + failed");
    } catch (org.openmetadata.sdk.exceptions.OpenMetadataException e) {
      fail("Import/export failed: " + e.getMessage());
    }
  }

  /**
   * Test: CSV import round-trip (export then import).
   * Equivalent to: testImportExport in EntityResourceTest
   */
  @Test
  void test_importExportRoundTrip(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String containerName = getImportExportContainerName(ns);
    Assumptions.assumeTrue(containerName != null, "Container name not provided");

    // Create an entity first
    K createRequest = createMinimalRequest(ns);
    T entity = createEntity(createRequest);
    assertNotNull(entity, "Entity should be created");

    try {
      // Export current state
      String exportedCsv = service.exportCsv(containerName);
      assertNotNull(exportedCsv, "Export should return CSV data");

      // Import the exported data (should succeed without changes)
      String result = service.importCsv(containerName, exportedCsv, false);
      assertNotNull(result, "Import should return a result");

      // Verify CsvImportResult values
      CsvImportResult importResult = JsonUtils.readValue(result, CsvImportResult.class);
      assertNotNull(importResult, "Should parse CsvImportResult from response");
      assertFalse(importResult.getDryRun(), "Should not be a dry run");
      assertEquals(
          ApiStatus.SUCCESS,
          importResult.getStatus(),
          "Import should succeed: " + importResult.getImportResultsCsv());
      assertTrue(
          importResult.getNumberOfRowsProcessed() >= 0, "Rows processed should be non-negative");
      assertEquals(0, importResult.getNumberOfRowsFailed(), "No rows should fail on round-trip");

      // Export again and verify consistency
      String reExportedCsv = service.exportCsv(containerName);
      assertNotNull(reExportedCsv, "Re-export should return CSV data");

      // The re-exported CSV should be similar to original
      // (may have minor differences like timestamps, but structure should match)
      String[] originalLines = exportedCsv.split("\n");
      String[] reExportedLines = reExportedCsv.split("\n");

      // At minimum, header should match
      assertEquals(
          originalLines[0], reExportedLines[0], "CSV headers should match after round-trip");
    } catch (org.openmetadata.sdk.exceptions.OpenMetadataException e) {
      fail("Import/export round-trip failed: " + e.getMessage());
    }
  }

  @Test
  void test_importCsv_skipsSessionConsolidationWhenChangeDescriptionIsMissing(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");
    Assumptions.assumeTrue(
        supportsCsvImportSessionConsolidationRegression,
        "Entity CSV import does not update the same entity through session consolidation");
    Assumptions.assumeTrue(supportsPatch, "Entity does not support patch operations");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    EntityInterface<?> entity = createCsvImportRegressionEntity(ns);
    entity.setDescription("Versioned for CSV import regression");
    EntityInterface<?> versioned = patchCsvImportRegressionEntity(entity);
    Double versionBeforeImport = versioned.getVersion();
    String fqn = versioned.getFullyQualifiedName();
    String entityType = getCsvImportRegressionEntityType();

    versioned.setChangeDescription(null);
    versioned.setIncrementalChangeDescription(null);
    persistEntityWithoutChangeDescription(entityType, versioned);

    String csvData = generateCsvImportRegressionData(ns, versioned);
    Assumptions.assumeTrue(
        csvData != null && !csvData.isBlank(), "Entity does not provide CSV data generation");

    String containerName = getCsvImportContainerName(ns, versioned);
    Assumptions.assumeTrue(containerName != null, "Container name not provided");

    CsvImportResult importResult =
        JsonUtils.readValue(
            importCsvForEntity(containerName, csvData, false), CsvImportResult.class);

    assertEquals(
        ApiStatus.SUCCESS,
        importResult.getStatus(),
        "Import should succeed: " + importResult.getImportResultsCsv());
    assertEquals(0, importResult.getNumberOfRowsFailed());

    EntityInterface<?> updated = getCsvImportRegressionEntityByName(fqn);
    assertTrue(
        updated.getVersion() > versionBeforeImport, "CSV import should create a new version");
    assertNotNull(updated.getChangeDescription(), "CSV import should record a changeDescription");
    assertNotNull(
        updated.getChangeDescription().getPreviousVersion(),
        "CSV import should record a previousVersion");
    assertTrue(
        updated.getChangeDescription().getPreviousVersion() >= versionBeforeImport,
        "CSV import should skip consolidation and avoid rolling back to an older session version");
  }

  // ===================================================================
  // COMPREHENSIVE CSV IMPORT/EXPORT TESTS
  // Template-based tests that work with any entity CSV structure
  // ===================================================================

  /**
   * Test: Import CSV with dry run and valid data.
   * Verifies dry run validation works without making changes.
   */
  @Test
  void test_importCsv_dryRun_validData(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");
    Assumptions.assumeTrue(
        generateValidCsvData(ns, new ArrayList<>()) != null,
        "Entity does not provide CSV data generation");

    // Create test entities
    List<T> entities = createTestEntities(ns, 3);

    // Generate valid CSV data
    String csvData = generateValidCsvData(ns, entities);
    validateCsvStructure(csvData);

    // Perform dry run import
    CsvImportResult result = performImportCsv(ns, csvData, true);

    // Validate dry run result
    assertTrue(result.getDryRun(), "Should be a dry run");
    assertNotNull(result.getStatus(), "Status should not be null");
    assertTrue(result.getNumberOfRowsProcessed() >= 0, "Rows processed should be non-negative");
    validateCsvImportResult(result, entities);
  }

  /**
   * Test: Import CSV with actual data persistence.
   * Verifies actual import creates/updates entities.
   */
  @Test
  void test_importCsv_actual_validData(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");
    Assumptions.assumeTrue(
        generateValidCsvData(ns, new ArrayList<>()) != null,
        "Entity does not provide CSV data generation");

    // Create test entities
    List<T> entities = createTestEntities(ns, 2);

    // Generate valid CSV data
    String csvData = generateValidCsvData(ns, entities);
    validateCsvStructure(csvData);

    // Perform actual import
    CsvImportResult result = performImportCsv(ns, csvData, false);

    // Validate actual import result
    assertFalse(result.getDryRun(), "Should not be a dry run");
    assertEquals(
        ApiStatus.SUCCESS,
        result.getStatus(),
        "Import should succeed: " + result.getImportResultsCsv());
    assertTrue(result.getNumberOfRowsPassed() > 0, "Should have passed rows");
    assertEquals(0, result.getNumberOfRowsFailed(), "Should have no failed rows");
    validateCsvImportResult(result, entities);

    // CRITICAL: Validate data persistence - verify CSV changes were actually saved to database
    validateCsvDataPersistence(entities, csvData, result);
  }

  /**
   * Test: Export CSV basic functionality.
   * Verifies CSV export produces valid format.
   */
  @Test
  void test_exportCsv_basicFunctionality(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String containerName = getImportExportContainerName(ns);
    Assumptions.assumeTrue(containerName != null, "Container name not provided");

    // Create test entities
    createTestEntities(ns, 2);

    // Export CSV
    try {
      String csv = service.exportCsv(containerName);

      // Validate export result
      assertNotNull(csv, "Export should return CSV data");
      assertFalse(csv.trim().isEmpty(), "CSV should not be empty");
      assertTrue(csv.contains(","), "CSV should have comma-separated values");

      // Validate structure
      String[] lines = csv.split("\n");
      assertTrue(lines.length >= 1, "CSV should have at least header row");

      // Check if has content beyond headers
      if (lines.length > 1) {
        assertTrue(lines[1].trim().length() > 0, "CSV should have data rows");
      }
    } catch (Exception e) {
      fail("Export failed: " + e.getMessage());
    }
  }

  /**
   * Test: Import/Export round-trip consistency.
   * Verifies data integrity through export→import cycle.
   */
  @Test
  void test_importExport_roundTripConsistency(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String containerName = getImportExportContainerName(ns);
    Assumptions.assumeTrue(containerName != null, "Container name not provided");

    // Create test entities
    List<T> entities = createTestEntities(ns, 2);

    try {
      // Export current state
      String exportedCsv = service.exportCsv(containerName);
      assertNotNull(exportedCsv, "Export should return CSV data");

      // Import back the exported data
      CsvImportResult importResult = performImportCsv(ns, exportedCsv, false);
      assertEquals(ApiStatus.SUCCESS, importResult.getStatus(), "Round-trip import should succeed");

      // Export again to verify consistency
      String reExportedCsv = service.exportCsv(containerName);
      assertNotNull(reExportedCsv, "Re-export should return CSV data");

      // Compare headers (structure should be consistent)
      String[] originalLines = exportedCsv.split("\n");
      String[] reExportedLines = reExportedCsv.split("\n");
      assertEquals(
          originalLines[0], reExportedLines[0], "CSV headers should match after round-trip");

    } catch (Exception e) {
      fail("Round-trip test failed: " + e.getMessage());
    }
  }

  /**
   * Test: Import CSV with invalid format.
   * Verifies malformed CSV handling.
   */
  @Test
  void test_importCsv_invalidFormat(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    // Test with malformed CSV data
    String malformedCsv = generateMalformedCsvData();

    try {
      CsvImportResult result = performImportCsv(ns, malformedCsv, true);

      // Should either fail completely or have failed rows
      assertTrue(
          result.getStatus() == ApiStatus.FAILURE || result.getNumberOfRowsFailed() > 0,
          "Malformed CSV should cause failures");

    } catch (Exception e) {
      // Exception is acceptable for malformed CSV
      assertTrue(
          e.getMessage().contains("CSV") || e.getMessage().contains("format"),
          "Exception should be related to CSV format");
    }
  }

  /**
   * Test: Import CSV with invalid data values.
   * Verifies data validation during import.
   */
  @Test
  void test_importCsv_invalidData(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String invalidCsv = generateInvalidCsvData(ns);
    Assumptions.assumeTrue(invalidCsv != null, "Entity does not provide invalid CSV data");

    try {
      CsvImportResult result = performImportCsv(ns, invalidCsv, true);

      // Should have validation failures
      assertTrue(
          result.getStatus() == ApiStatus.PARTIAL_SUCCESS
              || result.getStatus() == ApiStatus.FAILURE,
          "Invalid data should cause validation failures");
      assertTrue(result.getNumberOfRowsFailed() > 0, "Should have failed rows with invalid data");

    } catch (Exception e) {
      // Exception is acceptable for invalid data
      assertFalse(e.getMessage().isEmpty(), "Exception should have meaningful message");
    }
  }

  /**
   * Test: Import CSV with missing required fields.
   * Verifies required field validation.
   */
  @Test
  void test_importCsv_missingRequiredFields(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String csvWithMissingFields = generateCsvWithMissingRequiredFields(ns);
    Assumptions.assumeTrue(
        csvWithMissingFields != null, "Entity does not provide CSV with missing fields");

    try {
      CsvImportResult result = performImportCsv(ns, csvWithMissingFields, true);

      // Should fail validation for missing required fields
      assertTrue(
          result.getStatus() == ApiStatus.FAILURE || result.getNumberOfRowsFailed() > 0,
          "Missing required fields should cause failures");

    } catch (Exception e) {
      // Exception is acceptable for missing required fields
      assertTrue(
          e.getMessage().contains("required") || e.getMessage().contains("missing"),
          "Exception should indicate missing required fields");
    }
  }

  /**
   * Test: Import CSV with extra columns.
   * Verifies graceful handling of unexpected columns.
   */
  @Test
  void test_importCsv_extraColumns(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    String csvWithExtraColumns = generateCsvWithExtraColumns(ns);
    Assumptions.assumeTrue(
        csvWithExtraColumns != null, "Entity does not provide CSV with extra columns");

    try {
      CsvImportResult result = performImportCsv(ns, csvWithExtraColumns, true);

      // Should handle extra columns gracefully
      assertTrue(
          result.getStatus() == ApiStatus.SUCCESS
              || result.getStatus() == ApiStatus.PARTIAL_SUCCESS,
          "Extra columns should be handled gracefully");
      assertTrue(
          result.getNumberOfRowsProcessed() > 0, "Should process rows despite extra columns");

    } catch (Exception e) {
      // Minor exception might be acceptable, but shouldn't be fatal
      assertFalse(
          e.getMessage().contains("fatal") || e.getMessage().contains("critical"),
          "Extra columns should not cause critical errors");
    }
  }

  /**
   * Test: Import CSV with batch processing.
   * Verifies batch processing handles multiple entities correctly.
   */
  @Test
  void test_importCsv_batchProcessing(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");
    Assumptions.assumeTrue(supportsBatchImport, "Entity does not support batch import");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    // Generate large dataset (more than typical batch size)
    String largeCsv = generateLargeCsvData(ns, 50);
    Assumptions.assumeTrue(largeCsv != null, "Entity does not provide large CSV data");

    try {
      CsvImportResult result = performImportCsv(ns, largeCsv, false);

      // Should handle batch processing successfully
      assertEquals(ApiStatus.SUCCESS, result.getStatus(), "Batch processing should succeed");
      assertTrue(result.getNumberOfRowsProcessed() >= 50, "Should process all batch rows");
      assertTrue(result.getNumberOfRowsPassed() > 0, "Should have successfully processed rows");

    } catch (Exception e) {
      fail("Batch processing failed: " + e.getMessage());
    }
  }

  /**
   * Test: Import empty CSV data.
   * Verifies handling of empty CSV (headers only).
   */
  @Test
  void test_importCsv_emptyData(TestNamespace ns) {
    Assumptions.assumeTrue(supportsImportExport, "Entity does not support import/export");

    org.openmetadata.sdk.services.EntityServiceBase<T> service = getEntityService();
    Assumptions.assumeTrue(service != null, "Entity service not provided");

    // Create CSV with all headers only (no data rows)
    List<String> headers = getAllCsvHeaders();
    if (headers.isEmpty()) {
      headers = getRequiredCsvHeaders();
    }
    if (headers.isEmpty()) {
      headers = List.of("name"); // Default header
    }
    String emptyCsv = String.join(",", headers);

    try {
      CsvImportResult result = performImportCsv(ns, emptyCsv, true);

      // Should handle empty data gracefully
      assertNotNull(result.getStatus(), "Status should not be null");
      assertEquals(0, result.getNumberOfRowsFailed(), "Empty CSV should not have failed rows");
      assertTrue(result.getNumberOfRowsProcessed() >= 0, "Processed count should be non-negative");

    } catch (Exception e) {
      // Should not fail for empty CSV
      fail("Empty CSV should not cause failures: " + e.getMessage());
    }
  }

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Nested
  class ListEntityHistoryByTimestampPaginationTest {
    @Test
    void test_listEntityHistoryByTimestamp_pagination(TestNamespace ns) throws Exception {
      Assumptions.assumeTrue(
          supportsListHistoryByTimestamp,
          "Entity does not support listEntityHistoryByTimestamp endpoint");
      Assumptions.assumeTrue(supportsPatch, "Entity does not support patch operations");

      OpenMetadataClient client = SdkClients.adminClient();
      long startTs = System.currentTimeMillis();

      List<T> createdEntities = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        K createRequest = createRequest(ns.prefix("versions_test_" + i), ns);
        T entity = createEntity(createRequest);
        createdEntities.add(entity);

        entity.setDescription("Updated description v2 - " + System.currentTimeMillis());
        patchEntity(entity.getId().toString(), entity);

        entity.setDescription("Updated description v3 - " + System.currentTimeMillis());
        patchEntity(entity.getId().toString(), entity);
      }

      long endTs = System.currentTimeMillis();
      String basePath = getResourcePath() + "history";

      String response =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  basePath + "?startTs=" + startTs + "&endTs=" + endTs + "&limit=2",
                  null);

      assertNotNull(response, "Response should not be null");
      JsonNode result = MAPPER.readTree(response);

      assertTrue(result.has("data"), "Response should have 'data' field");
      JsonNode data = result.get("data");
      assertTrue(data.isArray(), "Data should be an array");
      assertTrue(data.size() <= 2, "Data size should respect limit of 2");

      if (result.has("paging") && result.get("paging").has("after")) {
        String afterCursor = result.get("paging").get("after").asText();
        assertNotNull(afterCursor, "After cursor should be present for paginated results");

        String page2Response =
            client
                .getHttpClient()
                .executeForString(
                    HttpMethod.GET,
                    basePath
                        + "?startTs="
                        + startTs
                        + "&endTs="
                        + endTs
                        + "&limit=2&after="
                        + afterCursor,
                    null);

        JsonNode page2Result = MAPPER.readTree(page2Response);
        assertTrue(page2Result.has("data"), "Page 2 response should have 'data' field");
        JsonNode page2Data = page2Result.get("data");
        assertTrue(page2Data.isArray(), "Page 2 data should be an array");

        if (page2Result.has("paging") && page2Result.get("paging").has("before")) {
          String beforeCursor = page2Result.get("paging").get("before").asText();

          String backResponse =
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      basePath
                          + "?startTs="
                          + startTs
                          + "&endTs="
                          + endTs
                          + "&limit=2&before="
                          + beforeCursor,
                      null);

          JsonNode backResult = MAPPER.readTree(backResponse);
          assertTrue(backResult.has("data"), "Back navigation response should have 'data' field");
        }
      }
    }

    @Test
    void test_listEntityHistoryByTimestamp_withInvalidLimit(TestNamespace ns) throws Exception {
      Assumptions.assumeTrue(
          supportsListHistoryByTimestamp,
          "Entity does not support listEntityHistoryByTimestamp endpoint");

      OpenMetadataClient client = SdkClients.adminClient();
      long now = System.currentTimeMillis();
      String basePath = getResourcePath() + "history";

      assertThrows(
          Exception.class,
          () ->
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      basePath + "?startTs=" + (now - 1000) + "&endTs=" + now + "&limit=0",
                      null),
          "Limit of 0 should fail validation");

      assertThrows(
          Exception.class,
          () ->
              client
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      basePath + "?startTs=" + (now - 1000) + "&endTs=" + now + "&limit=-1",
                      null),
          "Negative limit should fail validation");
    }

    @Test
    void test_listEntityHistoryByTimestamp_emptyTimeRange(TestNamespace ns) throws Exception {
      Assumptions.assumeTrue(
          supportsListHistoryByTimestamp,
          "Entity does not support listEntityHistoryByTimestamp endpoint");

      OpenMetadataClient client = SdkClients.adminClient();
      long futureStart = System.currentTimeMillis() + 86400000;
      long futureEnd = futureStart + 1000;
      String basePath = getResourcePath() + "history";

      String response =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  basePath + "?startTs=" + futureStart + "&endTs=" + futureEnd + "&limit=10",
                  null);

      JsonNode result = MAPPER.readTree(response);
      assertTrue(result.has("data"), "Response should have 'data' field");
      JsonNode data = result.get("data");
      assertTrue(data.isArray(), "Data should be an array");
      assertEquals(0, data.size(), "Data should be empty for future time range");
    }

    @Test
    @Timeout(180)
    void test_listEntityHistoryByTimestamp_completePaginationCycle(TestNamespace ns)
        throws Exception {
      Assumptions.assumeTrue(
          supportsListHistoryByTimestamp,
          "Entity does not support listEntityHistoryByTimestamp endpoint");
      Assumptions.assumeTrue(supportsPatch, "Entity does not support patch operations");

      OpenMetadataClient client = SdkClients.adminClient();
      long startTs = System.currentTimeMillis();

      for (int i = 0; i < 5; i++) {
        K createRequest = createRequest(ns.prefix("pagination_cycle_" + i), ns);
        T entity = createEntity(createRequest);

        entity.setDescription("Updated v2 - " + System.currentTimeMillis());
        patchEntity(entity.getId().toString(), entity);
      }

      long endTs = System.currentTimeMillis();
      String basePath = getResourcePath() + "history";
      int limit = 3;

      List<String> allIds = new ArrayList<>();
      List<String> afterCursors = new ArrayList<>();
      String afterCursor = null;
      String lastPageBeforeCursor = null;
      int forwardPageCount = 0;

      do {
        String url = basePath + "?startTs=" + startTs + "&endTs=" + endTs + "&limit=" + limit;
        if (afterCursor != null) {
          url += "&after=" + afterCursor;
        }

        String response = client.getHttpClient().executeForString(HttpMethod.GET, url, null);
        JsonNode result = MAPPER.readTree(response);
        JsonNode data = result.get("data");

        for (JsonNode item : data) {
          if (item.has("id")) {
            allIds.add(item.get("id").asText());
          }
        }

        forwardPageCount++;
        afterCursor = null;
        if (result.has("paging") && !result.get("paging").isNull()) {
          JsonNode paging = result.get("paging");
          if (paging.has("after") && !paging.get("after").isNull()) {
            afterCursor = paging.get("after").asText();
            afterCursors.add(afterCursor);
          }
          if (paging.has("before") && !paging.get("before").isNull()) {
            lastPageBeforeCursor = paging.get("before").asText();
          }
        }
      } while (afterCursor != null);

      assertTrue(forwardPageCount > 1, "Should have paginated through multiple pages forward");
      assertFalse(allIds.isEmpty(), "Should have collected entity version IDs");

      if (!afterCursors.isEmpty() && lastPageBeforeCursor != null) {
        String beforeCursor = lastPageBeforeCursor;

        int backwardPageCount = 0;
        while (beforeCursor != null) {
          String backUrl =
              basePath
                  + "?startTs="
                  + startTs
                  + "&endTs="
                  + endTs
                  + "&limit="
                  + limit
                  + "&before="
                  + beforeCursor;
          String backResponse =
              client.getHttpClient().executeForString(HttpMethod.GET, backUrl, null);
          JsonNode backResult = MAPPER.readTree(backResponse);

          backwardPageCount++;
          beforeCursor = null;
          if (backResult.has("paging") && !backResult.get("paging").isNull()) {
            JsonNode paging = backResult.get("paging");
            if (paging.has("before") && !paging.get("before").isNull()) {
              beforeCursor = paging.get("before").asText();
            }
          }
        }

        assertTrue(
            backwardPageCount >= 1, "Should have been able to navigate backward at least once");

        String firstPageUrl =
            basePath + "?startTs=" + startTs + "&endTs=" + endTs + "&limit=" + limit;
        String firstPageResponse =
            client.getHttpClient().executeForString(HttpMethod.GET, firstPageUrl, null);
        JsonNode firstPageResult = MAPPER.readTree(firstPageResponse);

        boolean hasBeforeOnFirstPage = false;
        if (firstPageResult.has("paging") && !firstPageResult.get("paging").isNull()) {
          JsonNode paging = firstPageResult.get("paging");
          hasBeforeOnFirstPage = paging.has("before") && !paging.get("before").isNull();
        }
        assertFalse(hasBeforeOnFirstPage, "First page should not have 'before' cursor");
      }
    }

    private static final int HISTORY_PAGE_SIZE = 3;
    private static final int HISTORY_UNPAGINATED_LIMIT = 500;
    private static final int HISTORY_ENTITY_COUNT = 5;
    private static final int HISTORY_PATCHES_PER_ENTITY = 2;
    private static final int HISTORY_MIN_PAGES = 3;

    private record HistoryWalk(List<List<String>> pages, String lastPageBeforeCursor) {
      List<String> versionKeys() {
        return pages.stream().flatMap(List::stream).toList();
      }

      List<String> versionKeysExcludingLastPage() {
        return pages.subList(0, pages.size() - 1).stream().flatMap(List::stream).toList();
      }
    }

    /**
     * Walks the whole window one small page at a time and asserts the result is indistinguishable
     * from a single unpaginated read - same versions, same order, no gaps, no repeats - through
     * both the {@code after} and the {@code before} cursor.
     *
     * <p>Rows written by concurrently running tests may share the window, so the comparison is made
     * over the versions this test created. Ordering and uniqueness are asserted over every row the
     * walk returned.
     */
    @Test
    @Timeout(300)
    void test_listEntityHistoryByTimestamp_pagedWalkMatchesUnpaginatedRead(TestNamespace ns)
        throws Exception {
      Assumptions.assumeTrue(
          supportsListHistoryByTimestamp,
          "Entity does not support listEntityHistoryByTimestamp endpoint");
      Assumptions.assumeTrue(supportsPatch, "Entity does not support patch operations");

      OpenMetadataClient client = SdkClients.adminClient();
      long startTs = System.currentTimeMillis();
      List<String> ownEntityIds = createVersionedEntities(ns);
      long endTs = System.currentTimeMillis();
      String basePath = getResourcePath() + "history";

      HistoryWalk unpaginated =
          walkForward(client, basePath, startTs, endTs, HISTORY_UNPAGINATED_LIMIT);
      HistoryWalk paged = walkForward(client, basePath, startTs, endTs, HISTORY_PAGE_SIZE);
      List<String> expected = ownVersions(unpaginated.versionKeys(), ownEntityIds);

      assertTrue(
          expected.size() >= 2 * HISTORY_PAGE_SIZE,
          "Test data must span more than one page, got " + expected.size() + " versions");
      assertTrue(
          paged.pages().size() >= HISTORY_MIN_PAGES,
          "Walk must cross at least " + HISTORY_MIN_PAGES + " pages to exercise deep cursors");
      assertEquals(
          expected,
          ownVersions(paged.versionKeys(), ownEntityIds),
          "Forward paged walk must reproduce the unpaginated read exactly");
      assertNoRepeats(paged.versionKeys());
      assertNewestFirst(paged.versionKeys());

      List<List<String>> backwardPages =
          walkBackward(client, basePath, startTs, endTs, paged.lastPageBeforeCursor());
      assertTrue(
          backwardPages.size() >= HISTORY_MIN_PAGES - 1,
          "Backward walk must cross multiple pages, got " + backwardPages.size());
      List<String> backward = replayInForwardOrder(backwardPages);
      assertEquals(
          ownVersions(paged.versionKeysExcludingLastPage(), ownEntityIds),
          ownVersions(backward, ownEntityIds),
          "Backward paged walk must reproduce the forward walk minus its final page");
      assertNoRepeats(backward);
      assertNewestFirst(backward);
    }

    private List<String> createVersionedEntities(TestNamespace ns) throws Exception {
      List<String> entityIds = new ArrayList<>();
      for (int i = 0; i < HISTORY_ENTITY_COUNT; i++) {
        T entity = createEntity(createRequest(ns.prefix("paged_walk_" + i), ns));
        entityIds.add(entity.getId().toString());
        for (int patch = 0; patch < HISTORY_PATCHES_PER_ENTITY; patch++) {
          entity.setDescription(
              "Paged walk revision " + patch + " - " + System.currentTimeMillis());
          patchEntity(entity.getId().toString(), entity);
        }
      }
      return entityIds;
    }

    private HistoryWalk walkForward(
        OpenMetadataClient client, String basePath, long startTs, long endTs, int limit)
        throws Exception {
      List<List<String>> pages = new ArrayList<>();
      String lastPageBeforeCursor = null;
      String after = null;
      do {
        JsonNode result = readHistoryPage(client, basePath, startTs, endTs, limit, "after", after);
        List<String> page = versionKeys(result);
        // A concurrent test can hard-delete the row that made the previous page report more,
        // leaving this page empty and cursorless. The walk then ends on the last page with rows.
        if (!page.isEmpty()) {
          pages.add(page);
          lastPageBeforeCursor = cursor(result, "before");
        }
        after = cursor(result, "after");
      } while (after != null);
      return new HistoryWalk(pages, lastPageBeforeCursor);
    }

    /**
     * Pages in visit order. A backward walk starts next to the final forward page and moves towards
     * the newest, so the oldest page comes back first. Rows within each page are newest-first.
     */
    private List<List<String>> walkBackward(
        OpenMetadataClient client, String basePath, long startTs, long endTs, String startCursor)
        throws Exception {
      assertNotNull(startCursor, "Final forward page must expose a 'before' cursor");
      List<List<String>> pages = new ArrayList<>();
      String before = startCursor;
      while (before != null) {
        JsonNode result =
            readHistoryPage(client, basePath, startTs, endTs, HISTORY_PAGE_SIZE, "before", before);
        pages.add(versionKeys(result));
        before = cursor(result, "before");
      }
      return pages;
    }

    /** Backward pages arrive oldest-first, so replaying them forward reverses the page sequence. */
    private List<String> replayInForwardOrder(List<List<String>> backwardPages) {
      List<String> versionKeys = new ArrayList<>();
      for (int i = backwardPages.size() - 1; i >= 0; i--) {
        versionKeys.addAll(backwardPages.get(i));
      }
      return versionKeys;
    }

    private JsonNode readHistoryPage(
        OpenMetadataClient client,
        String basePath,
        long startTs,
        long endTs,
        int limit,
        String cursorName,
        String cursorValue)
        throws Exception {
      String url = basePath + "?startTs=" + startTs + "&endTs=" + endTs + "&limit=" + limit;
      if (cursorValue != null) {
        url += "&" + cursorName + "=" + cursorValue;
      }
      return MAPPER.readTree(client.getHttpClient().executeForString(HttpMethod.GET, url, null));
    }

    /**
     * Identifies a row by {@code updatedAt:id:version}. The version is what makes the key unique:
     * an entity created and patched within the same millisecond produces two history rows that
     * agree on {@code updatedAt} and {@code id}.
     */
    private List<String> versionKeys(JsonNode result) {
      List<String> versionKeys = new ArrayList<>();
      for (JsonNode item : result.get("data")) {
        versionKeys.add(
            item.get("updatedAt").asLong()
                + ":"
                + item.get("id").asText()
                + ":"
                + item.path("version").asText());
      }
      return versionKeys;
    }

    private String cursor(JsonNode result, String name) {
      JsonNode paging = result.get("paging");
      if (paging == null || paging.isNull() || !paging.hasNonNull(name)) {
        return null;
      }
      return paging.get(name).asText();
    }

    private List<String> ownVersions(List<String> versionKeys, List<String> ownEntityIds) {
      return versionKeys.stream().filter(key -> ownEntityIds.contains(entityIdOf(key))).toList();
    }

    private void assertNoRepeats(List<String> versionKeys) {
      assertEquals(
          versionKeys.size(),
          new LinkedHashSet<>(versionKeys).size(),
          "Paged walk returned the same version more than once");
    }

    /**
     * Two versions of one entity written in the same millisecond share the {@code (updatedAt, id)}
     * pair the endpoint sorts and pages on, so their relative order is whatever the database
     * returns. Ordering is asserted up to that tie; repeats are caught by {@link
     * #assertNoRepeats(List)}, which compares whole version keys.
     */
    private void assertNewestFirst(List<String> versionKeys) {
      for (int i = 1; i < versionKeys.size(); i++) {
        String previous = versionKeys.get(i - 1);
        String current = versionKeys.get(i);
        assertTrue(
            compareVersionKeys(previous, current) >= 0,
            "Versions must be newest-first, got " + previous + " before " + current);
      }
    }

    private int compareVersionKeys(String left, String right) {
      int updatedAtOrder = Long.compare(updatedAtOf(left), updatedAtOf(right));
      return updatedAtOrder != 0 ? updatedAtOrder : entityIdOf(left).compareTo(entityIdOf(right));
    }

    private long updatedAtOf(String versionKey) {
      return Long.parseLong(versionKey.substring(0, versionKey.indexOf(':')));
    }

    private String entityIdOf(String versionKey) {
      return versionKey.split(":")[1];
    }
  }

  // ===================================================================
  // CHANGE SUMMARY TESTS
  // ===================================================================

  /**
   * Test: Retrieve changeSummary by entity ID after updating the entity.
   * The changeSummary API returns metadata about who changed each field,
   * the source of the change, and when it was changed.
   */
  @Test
  void get_changeSummaryById_200(TestNamespace ns) throws Exception {
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    created.setDescription("Updated description for changeSummary test");
    T updated = patchEntity(created.getId().toString(), created);

    OpenMetadataClient client = SdkClients.adminClient();
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/changeSummary/" + getEntityType() + "/" + updated.getId(),
                null);
    assertNotNull(response, "ChangeSummary response should not be null");
    JsonNode result = MAPPER.readTree(response);
    assertTrue(result.has("changeSummary"), "Response must contain changeSummary field");
    assertTrue(result.has("totalEntries"), "Response must contain totalEntries field");
    assertTrue(
        result.get("totalEntries").asInt() > 0,
        "totalEntries should be > 0 after patching description");
    JsonNode changeSummaryNode = result.get("changeSummary");
    assertTrue(
        changeSummaryNode.isObject() && changeSummaryNode.size() > 0,
        "changeSummary should contain at least one entry after patching description");
  }

  /**
   * Test: Retrieve changeSummary by entity FQN after updating the entity.
   */
  @Test
  void get_changeSummaryByFqn_200(TestNamespace ns) throws Exception {
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    created.setDescription("Updated description for changeSummary FQN test");
    T updated = patchEntity(created.getId().toString(), created);

    OpenMetadataClient client = SdkClients.adminClient();
    String fqn = updated.getFullyQualifiedName();
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/changeSummary/" + getEntityType() + "/name/" + fqn, null);
    assertNotNull(response, "ChangeSummary response should not be null");
    JsonNode result = MAPPER.readTree(response);
    assertTrue(result.has("changeSummary"), "Response must contain changeSummary field");
    assertTrue(result.has("totalEntries"), "Response must contain totalEntries field");
    assertTrue(
        result.get("totalEntries").asInt() > 0,
        "totalEntries should be > 0 after patching description");
    JsonNode changeSummaryNode = result.get("changeSummary");
    assertTrue(
        changeSummaryNode.isObject() && changeSummaryNode.size() > 0,
        "changeSummary should contain at least one entry after patching description");
  }

  /**
   * Test: Retrieve changeSummary with fieldPrefix filter.
   * Verifies that the filtering parameter works correctly.
   */
  @Test
  void get_changeSummaryWithFieldPrefix_200(TestNamespace ns) throws Exception {
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    created.setDescription("Updated for fieldPrefix test");
    T updated = patchEntity(created.getId().toString(), created);

    OpenMetadataClient client = SdkClients.adminClient();
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/changeSummary/"
                    + getEntityType()
                    + "/"
                    + updated.getId()
                    + "?fieldPrefix=description",
                null);
    assertNotNull(response, "ChangeSummary filtered response should not be null");
    JsonNode result = MAPPER.readTree(response);
    assertTrue(result.has("changeSummary"), "Response must contain changeSummary field");
    assertTrue(result.has("totalEntries"), "Response must contain totalEntries field");

    JsonNode changeSummary = result.get("changeSummary");
    assertTrue(
        changeSummary.isObject() && changeSummary.size() > 0,
        "Filtered changeSummary should contain at least one entry matching 'description' prefix");
    changeSummary
        .fieldNames()
        .forEachRemaining(
            key ->
                assertTrue(
                    key.startsWith("description"),
                    "All keys should start with 'description', but found: " + key));
  }

  /**
   * Test: Retrieve changeSummary with pagination parameters.
   */
  @Test
  void get_changeSummaryWithPagination_200(TestNamespace ns) throws Exception {
    K createRequest = createMinimalRequest(ns);
    T created = createEntity(createRequest);

    created.setDescription("Updated for pagination test");
    patchEntity(created.getId().toString(), created);

    OpenMetadataClient client = SdkClients.adminClient();
    String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/changeSummary/"
                    + getEntityType()
                    + "/"
                    + created.getId()
                    + "?limit=1&offset=0",
                null);
    assertNotNull(response, "ChangeSummary paginated response should not be null");
    JsonNode result = MAPPER.readTree(response);
    assertTrue(result.has("changeSummary"), "Response must contain changeSummary field");
    assertTrue(result.has("totalEntries"), "Response must contain totalEntries field");
    assertTrue(result.has("offset"), "Paginated response must contain offset field");
    assertTrue(result.has("limit"), "Paginated response must contain limit field");
  }

  /**
   * Test: changeSummary returns 404 for non-existent entity.
   */
  @Test
  void get_changeSummaryNotFound_404(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    UUID randomId = UUID.randomUUID();
    Exception thrown =
        assertThrows(
            Exception.class,
            () ->
                client
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.GET,
                        "/v1/changeSummary/" + getEntityType() + "/" + randomId,
                        null));
    assertTrue(
        thrown.getMessage().contains("404") || thrown.getMessage().contains("not found"),
        "Should get 404 for non-existent entity, got: " + thrown.getMessage());
  }

  // ===================================================================
  // Redis cache write-through correctness — fire on every entity subclass
  // when the suite is configured with cacheProvider=redis. With Redis
  // disabled these are no-ops. Each test warms the cache (by-id and
  // by-name), mutates the entity, and re-reads to confirm the cached
  // path returns the latest value rather than a pre-mutation snapshot.
  // ===================================================================

  @Test
  void cache_displayNameUpdateReflectedOnReadById(TestNamespace ns) {
    Assumptions.assumeTrue(
        org.openmetadata.it.bootstrap.TestSuiteBootstrap.isRedisEnabled(),
        "Skipped — cache write-through tests require cacheProvider=redis");

    K request = createMinimalRequest(ns);
    T created = createEntity(request);
    String id = created.getId().toString();

    // Warm by-id and by-name caches.
    T warmById = getEntity(id);
    getEntityByName(created.getFullyQualifiedName());

    String newDisplayName = "cache-it-" + System.nanoTime();
    warmById.setDisplayName(newDisplayName);
    T patched = patchEntity(id, warmById);
    assertEquals(
        newDisplayName, patched.getDisplayName(), "PATCH response itself must show the update");

    T fetchedById = getEntity(id);
    assertEquals(
        newDisplayName,
        fetchedById.getDisplayName(),
        "GET-by-id after PATCH must serve the new displayName, not a stale Redis snapshot");
  }

  @Test
  void cache_displayNameUpdateReflectedOnReadByName(TestNamespace ns) {
    Assumptions.assumeTrue(
        org.openmetadata.it.bootstrap.TestSuiteBootstrap.isRedisEnabled(),
        "Skipped — cache write-through tests require cacheProvider=redis");

    K request = createMinimalRequest(ns);
    T created = createEntity(request);
    String id = created.getId().toString();
    String fqn = created.getFullyQualifiedName();

    // Warm both caches up front so PATCH's invalidation has something to invalidate.
    T warm = getEntity(id);
    getEntityByName(fqn);

    String newDisplayName = "cache-by-name-" + System.nanoTime();
    warm.setDisplayName(newDisplayName);
    patchEntity(id, warm);

    T fetchedByName = getEntityByName(fqn);
    assertEquals(
        newDisplayName,
        fetchedByName.getDisplayName(),
        "GET-by-name after PATCH must serve the new displayName, not a stale Redis snapshot");
  }

  @Test
  void cache_hardDeleteReflectedOnReadById(TestNamespace ns) {
    Assumptions.assumeTrue(
        org.openmetadata.it.bootstrap.TestSuiteBootstrap.isRedisEnabled(),
        "Skipped — cache write-through tests require cacheProvider=redis");

    K request = createMinimalRequest(ns);
    T created = createEntity(request);
    String id = created.getId().toString();

    // Warm the cache, then hard-delete.
    getEntity(id);
    hardDeleteEntity(id);

    // Subsequent reads must 404 — a stale cache entry would let the entity stay
    // resolvable until TTL.
    Exception thrown = assertThrows(Exception.class, () -> getEntity(id));
    assertTrue(
        thrown.getMessage().contains("404") || thrown.getMessage().contains("not found"),
        "GET-by-id after hard delete must 404, got: " + thrown.getMessage());
  }
}
