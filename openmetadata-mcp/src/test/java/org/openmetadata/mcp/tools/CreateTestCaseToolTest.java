package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.dqtests.TestCaseMapper;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.RestUtil;

@ExtendWith(MockitoExtension.class)
class CreateTestCaseToolTest {

  private Authorizer authorizer;
  private Limits limits;
  private CatalogSecurityContext securityContext;

  @BeforeEach
  void setUp() {
    authorizer = mock(Authorizer.class);
    limits = mock(Limits.class);
    securityContext = mock(CatalogSecurityContext.class);
  }

  @Test
  void testNonLimitsOverloadThrows() {
    CreateTestCaseTool tool = new CreateTestCaseTool();
    Map<String, Object> params = new HashMap<>();
    assertThatThrownBy(() -> tool.execute(authorizer, securityContext, params))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void preservesAnExplicitEmptyDisplayName() {
    CreateTestCase request =
        CreateTestCaseTool.parseRequest(
            Map.of(
                "testDefinitionName", "tableRowCountToEqual",
                "fqn", "svc.db.sch.tbl",
                "name", "row_count",
                "displayName", ""));

    assertThat(request.getDisplayName()).isEmpty();
  }

  @Test
  void rejectsANonStringDisplayName() {
    Map<String, Object> params =
        Map.of(
            "testDefinitionName",
            "tableRowCountToEqual",
            "fqn",
            "svc.db.sch.tbl",
            "displayName",
            7);

    assertThatThrownBy(() -> CreateTestCaseTool.parseRequest(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Parameter 'displayName' must be a string");
  }

  @Test
  void rejectsNullTagLabels() {
    Map<String, Object> params =
        Map.of(
            "testDefinitionName",
            "tableRowCountToEqual",
            "fqn",
            "svc.db.sch.tbl",
            "tags",
            Collections.singletonList(null));

    assertThatThrownBy(() -> CreateTestCaseTool.parseRequest(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Parameter 'tags' must contain tag label objects");
  }

  @Test
  void rejectsTagLabelsWithoutAFullyQualifiedName() {
    Map<String, Object> params =
        Map.of(
            "testDefinitionName",
            "tableRowCountToEqual",
            "fqn",
            "svc.db.sch.tbl",
            "tags",
            List.of(Map.of("labelType", "Manual")));

    assertThatThrownBy(() -> CreateTestCaseTool.parseRequest(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("tagFQN");
  }

  @Test
  void rejectsTopDimensionsOutsideTheRestRange() {
    Map<String, Object> params =
        Map.of(
            "testDefinitionName",
            "tableRowCountToEqual",
            "fqn",
            "svc.db.sch.tbl",
            "topDimensions",
            51);

    assertThatThrownBy(() -> CreateTestCaseTool.parseRequest(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("topDimensions");
  }

  @Test
  void usesTheGeneratedNameAsTheDefaultDisplayNameForAColumnTest() {
    CreateTestCase request =
        CreateTestCaseTool.parseRequest(
            Map.of(
                "testDefinitionName", "columnValuesToBeNotNull",
                "fqn", "svc.db.sch.tbl",
                "columnName", " id "));

    assertThat(request.getName()).startsWith("TestCase_");
    assertThat(request.getDisplayName()).isEqualTo(request.getName());
    assertThat(request.getEntityLink()).isEqualTo("<#E::table::svc.db.sch.tbl::columns::id>");
  }

  @ParameterizedTest
  @ValueSource(strings = {"testDefinitionName", "fqn"})
  void rejectsBlankRequiredParameters(String key) {
    Map<String, Object> params =
        new HashMap<>(
            Map.of("testDefinitionName", "tableRowCountToEqual", "fqn", "svc.db.sch.tbl"));
    params.put(key, " ");

    assertThatThrownBy(() -> CreateTestCaseTool.parseRequest(params))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Parameter '" + key + "' is required");
  }

  @Test
  void namesAllUnsupportedParametersInTheError() {
    assertThatThrownBy(
            () ->
                CreateTestCaseTool.parseRequest(
                    Map.of("tag", "PII.Sensitive", "displayname", "Row count")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Unsupported parameters: displayname, tag");
  }

  @Test
  void testLimitsAwareExecuteCreatesTestCase() {
    Principal mockPrincipal = mock(Principal.class);
    when(mockPrincipal.getName()).thenReturn("test-user");
    when(securityContext.getUserPrincipal()).thenReturn(mockPrincipal);

    TestCaseRepository repo = mock(TestCaseRepository.class);
    TestCase testCase = new TestCase();
    testCase.setId(UUID.randomUUID());
    testCase.setName("TestCase_1");

    when(repo.create(isNull(), any(TestCase.class), anyString(), any())).thenReturn(testCase);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<McpChangeEventUtil> eventMock = mockStatic(McpChangeEventUtil.class);
        MockedConstruction<TestCaseMapper> mapperMock =
            mockConstruction(
                TestCaseMapper.class,
                (mapper, context) ->
                    when(mapper.createToEntity(any(), anyString())).thenReturn(testCase))) {

      entityMock.when(() -> Entity.getEntityRepository(Entity.TEST_CASE)).thenReturn(repo);

      Map<String, Object> params = new HashMap<>();
      params.put("testDefinitionName", "tableRowCountToEqual");
      params.put("fqn", "sample_data.ecommerce_db.shopify.orders");
      params.put("name", "TestCase_1");
      params.put("parameterValues", new ArrayList<>());

      CreateTestCaseTool tool = new CreateTestCaseTool();
      Map<String, Object> result = tool.execute(authorizer, limits, securityContext, params);

      assertThat(result).isNotNull();
      verify(repo).setFullyQualifiedName(any(TestCase.class));
      assertThat(result).containsEntry("_operation", "created");
      verify(limits).enforceLimits(any(), any(), any());
      verify(authorizer).authorize(any(), any(), any());
    }
  }

  /** An overwrite an approval workflow holds changes nothing yet, so it is not reported as done. */
  @Test
  void aHeldOverwriteIsReportedAsPendingApproval() {
    Principal mockPrincipal = mock(Principal.class);
    when(mockPrincipal.getName()).thenReturn("test-user");
    when(securityContext.getUserPrincipal()).thenReturn(mockPrincipal);
    TestCaseRepository repo = mock(TestCaseRepository.class);
    TestCase testCase =
        new TestCase()
            .withId(UUID.randomUUID())
            .withName("TestCase_1")
            .withFullyQualifiedName("svc.db.sch.tbl.TestCase_1");
    when(repo.findByName(testCase.getFullyQualifiedName(), Include.ALL, false))
        .thenReturn(testCase);
    when(repo.getFields("")).thenReturn(Fields.EMPTY_FIELDS);
    UUID changeRequestId = UUID.randomUUID();
    String impersonator = "catalog-bot";
    when(repo.updateIfCurrent(
            isNull(), any(TestCase.class), any(TestCase.class), anyString(), eq(impersonator)))
        .thenReturn(
            new RestUtil.PutResponse<>(
                    Response.Status.ACCEPTED, testCase, EventType.ENTITY_NO_CHANGE)
                .withPendingChangeRequestId(changeRequestId));
    Map<String, Object> result;

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<McpChangeEventUtil> eventMock = mockStatic(McpChangeEventUtil.class);
        MockedConstruction<TestCaseMapper> mapperMock =
            mockConstruction(
                TestCaseMapper.class,
                (mapper, context) ->
                    when(mapper.createToEntity(any(), anyString())).thenReturn(testCase))) {
      entityMock.when(() -> Entity.getEntityRepository(Entity.TEST_CASE)).thenReturn(repo);
      Map<String, Object> params = new HashMap<>();
      params.put("testDefinitionName", "tableRowCountToEqual");
      params.put("fqn", "sample_data.ecommerce_db.shopify.orders");
      params.put("name", "TestCase_1");
      params.put("parameterValues", new ArrayList<>());

      ImpersonationContext.setImpersonatedBy(impersonator);
      result = new CreateTestCaseTool().execute(authorizer, limits, securityContext, params);
    } finally {
      ImpersonationContext.clear();
    }

    assertThat(result)
        .containsEntry("_operation", "pendingApproval")
        .containsEntry("changeRequestId", changeRequestId.toString());
  }

  @Test
  void authorizationRunsBeforePrepareSoADeniedCallerLeavesNoTestSuite() {
    // TestCaseRepository.prepare resolves the basic test suite and persists one as the ingestion
    // bot when it is missing. Running it before authorize meant a caller who was then denied had
    // already written a test suite into the catalog. TestCaseResource authorizes first.
    Principal mockPrincipal = mock(Principal.class);
    when(mockPrincipal.getName()).thenReturn("test-user");
    when(securityContext.getUserPrincipal()).thenReturn(mockPrincipal);

    TestCaseRepository repo = mock(TestCaseRepository.class);
    TestCase testCase = new TestCase();
    testCase.setId(UUID.randomUUID());
    testCase.setName("TestCase_1");
    when(repo.create(isNull(), any(TestCase.class), anyString(), any())).thenReturn(testCase);

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedStatic<McpChangeEventUtil> eventMock = mockStatic(McpChangeEventUtil.class);
        MockedConstruction<TestCaseMapper> mapperMock =
            mockConstruction(
                TestCaseMapper.class,
                (mapper, context) ->
                    when(mapper.createToEntity(any(), anyString())).thenReturn(testCase))) {

      entityMock.when(() -> Entity.getEntityRepository(Entity.TEST_CASE)).thenReturn(repo);

      Map<String, Object> params = new HashMap<>();
      params.put("testDefinitionName", "tableRowCountToEqual");
      params.put("fqn", "sample_data.ecommerce_db.shopify.orders");
      params.put("name", "TestCase_1");
      params.put("parameterValues", new ArrayList<>());

      new CreateTestCaseTool().execute(authorizer, limits, securityContext, params);

      InOrder ordered = inOrder(authorizer, repo);
      ordered.verify(authorizer).authorize(any(), any(), any());
      ordered.verify(repo).create(isNull(), any(TestCase.class), anyString(), any());
    }
  }

  @Test
  void aDeniedOwnerChangeWritesNoTestSuite() {
    Principal mockPrincipal = mock(Principal.class);
    when(mockPrincipal.getName()).thenReturn("test-user");
    when(securityContext.getUserPrincipal()).thenReturn(mockPrincipal);

    TestCaseRepository repo = mock(TestCaseRepository.class);
    TestCase testCase = new TestCase();
    testCase.setId(UUID.randomUUID());
    testCase.setName("TestCase_1");
    testCase.setFullyQualifiedName("svc.db.sch.tbl.TestCase_1");
    testCase.setOwners(
        List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    TestCase stored =
        new TestCase()
            .withId(testCase.getId())
            .withName(testCase.getName())
            .withFullyQualifiedName(testCase.getFullyQualifiedName());
    when(repo.findByName(stored.getFullyQualifiedName(), Include.ALL, false)).thenReturn(stored);
    when(repo.getFields("")).thenReturn(Fields.EMPTY_FIELDS);
    doAnswer(
            invocation -> {
              OperationContext operation = invocation.getArgument(1);
              if (operation.getOperations(null).contains(MetadataOperation.EDIT_OWNERS)) {
                throw new AuthorizationException("EditOwners not allowed");
              }
              return null;
            })
        .when(authorizer)
        .authorize(any(), any(), any());

    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class);
        MockedConstruction<TestCaseMapper> mapperMock =
            mockConstruction(
                TestCaseMapper.class,
                (mapper, context) ->
                    when(mapper.createToEntity(any(), anyString())).thenReturn(testCase))) {

      entityMock.when(() -> Entity.getEntityRepository(Entity.TEST_CASE)).thenReturn(repo);

      Map<String, Object> params = new HashMap<>();
      params.put("testDefinitionName", "tableRowCountToEqual");
      params.put("fqn", "sample_data.ecommerce_db.shopify.orders");
      params.put("name", "TestCase_1");
      params.put("parameterValues", new ArrayList<>());

      CreateTestCaseTool tool = new CreateTestCaseTool();
      assertThatThrownBy(() -> tool.execute(authorizer, limits, securityContext, params))
          .isInstanceOf(AuthorizationException.class)
          .hasMessage("EditOwners not allowed");

      // Nothing may have been prepared or written once the overwrite check rejected the call.
      verify(repo, never()).prepareInternal(any(TestCase.class), anyBoolean());
      verify(repo, never())
          .updateIfCurrent(isNull(), any(TestCase.class), any(TestCase.class), anyString(), any());
    }
  }
}
