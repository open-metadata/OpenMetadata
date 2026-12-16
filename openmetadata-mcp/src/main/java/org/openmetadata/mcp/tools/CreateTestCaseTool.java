package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.core.Response;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.dqtests.TestCaseMapper;
import org.openmetadata.service.resources.dqtests.TestCaseWriteAuthRequests;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.ValidatorUtil;

@Slf4j
public class CreateTestCaseTool implements McpTool {
  private static final String NAME = "name";
  private static final String FQN = "fqn";
  private static final String ENTITY_TYPE = "entityType";
  private static final String COLUMN_NAME = "columnName";
  private static final String TEST_DEFINITION_NAME = "testDefinitionName";
  private static final String DESCRIPTION = "description";
  private static final String PARAMETER_VALUES = "parameterValues";
  private static final String DISPLAY_NAME = "displayName";
  private static final String TAGS = "tags";
  private static final String OWNERS = "owners";
  private static final String REVIEWERS = "reviewers";
  private static final Set<String> SUPPORTED_PARAMETERS =
      Set.of(
          NAME,
          FQN,
          ENTITY_TYPE,
          COLUMN_NAME,
          TEST_DEFINITION_NAME,
          DESCRIPTION,
          PARAMETER_VALUES,
          DISPLAY_NAME,
          TAGS,
          OWNERS,
          REVIEWERS,
          "dataQualityDimension",
          "computePassedFailedRowCount",
          "useDynamicAssertion",
          "dimensionColumns",
          "topDimensions");

  private final TestCaseMapper testCaseMapper = new TestCaseMapper();

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      CatalogSecurityContext catalogSecurityContext,
      Map<String, Object> params) {
    throw new UnsupportedOperationException("CreateTestCaseTool requires limit validation.");
  }

  static CreateTestCase parseRequest(final Map<String, Object> params) {
    CommonUtils.rejectUnsupportedParameters(params, SUPPORTED_PARAMETERS);
    final Map<String, Object> requestFields = restFields(params);
    final CreateTestCase request = JsonUtils.convertValue(requestFields, CreateTestCase.class);
    final String violations = ValidatorUtil.validate(request);
    if (violations != null) {
      throw new IllegalArgumentException("Invalid test case parameters: " + violations);
    }
    return request;
  }

  private static Map<String, Object> restFields(final Map<String, Object> params) {
    final Map<String, Object> fields = new HashMap<>(params);
    fields.put("testDefinition", requiredArgument(params, TEST_DEFINITION_NAME));
    fields.put("entityLink", buildEntityLink(params, requiredArgument(params, FQN)));
    fields.keySet().removeAll(Set.of(TEST_DEFINITION_NAME, FQN, ENTITY_TYPE, COLUMN_NAME));
    applyTextDefaults(fields, params);
    convertRestCollections(fields);
    return fields;
  }

  private static void applyTextDefaults(
      final Map<String, Object> fields, final Map<String, Object> params) {
    final String name =
        params.containsKey(NAME)
            ? CommonUtils.optString(params, NAME)
            : "TestCase_" + System.currentTimeMillis();
    fields.put(NAME, name);
    fields.put(
        DISPLAY_NAME,
        params.containsKey(DISPLAY_NAME) ? CommonUtils.optString(params, DISPLAY_NAME) : name);
    fields.put(
        DESCRIPTION,
        params.containsKey(DESCRIPTION)
            ? CommonUtils.optString(params, DESCRIPTION)
            : "Test case created by MCP tool");
  }

  private static void convertRestCollections(final Map<String, Object> fields) {
    fields.computeIfPresent(
        PARAMETER_VALUES,
        (key, value) -> JsonUtils.readOrConvertValues(value, TestCaseParameterValue.class));
    fields.computeIfPresent(TAGS, (key, value) -> CommonUtils.readTagLabels(value));
    fields.computeIfPresent(
        OWNERS, (key, value) -> CommonUtils.readUserOrTeamReferences(value, key));
    fields.computeIfPresent(
        REVIEWERS, (key, value) -> CommonUtils.readUserOrTeamReferences(value, key));
  }

  private static String requiredArgument(final Map<String, Object> params, final String key) {
    final String value = CommonUtils.optString(params, key);
    if (nullOrEmpty(value) || value.trim().isEmpty()) {
      throw new IllegalArgumentException("Parameter '" + key + "' is required");
    }
    return value;
  }

  private static String buildEntityLink(final Map<String, Object> params, final String fqn) {
    final String entityType = (String) params.getOrDefault(ENTITY_TYPE, Entity.TABLE);
    final String rawColumnName = (String) params.get(COLUMN_NAME);
    final String columnName = rawColumnName == null ? null : rawColumnName.trim();
    final MessageParser.EntityLink entityLink =
        nullOrEmpty(columnName)
            ? new MessageParser.EntityLink(entityType, fqn)
            : new MessageParser.EntityLink(entityType, fqn, "columns", columnName, null);
    return entityLink.getLinkString();
  }

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      Limits limits,
      CatalogSecurityContext catalogSecurityContext,
      Map<String, Object> params) {
    final CreateTestCase request = parseRequest(params);
    final String updatedBy = catalogSecurityContext.getUserPrincipal().getName();
    final TestCase testCase = testCaseMapper.createToEntity(request, updatedBy);

    TestCaseRepository repository =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    repository.setFullyQualifiedName(testCase);

    // Authorize before prepare: TestCaseRepository.prepare resolves the basic test suite and
    // persists one as the ingestion bot when it is missing, so running it first let a caller who
    // is then denied leave a test suite behind. TestCaseResource orders authorization first too.
    OperationContext operationContext =
        new OperationContext(Entity.TEST_CASE, MetadataOperation.CREATE);
    CreateResourceContext<TestCase> createResourceContext =
        new CreateResourceContext<>(Entity.TEST_CASE, testCase);
    limits.enforceLimits(catalogSecurityContext, createResourceContext, operationContext);
    authorizer.authorize(catalogSecurityContext, operationContext, createResourceContext);

    LOG.info(
        "Creating test case '{}' with definition '{}' for entity: {}",
        request.getName(),
        request.getTestDefinition(),
        testCase.getEntityFQN());
    RestUtil.PutResponse<TestCase> response =
        saveTestCase(repository, testCase, authorizer, catalogSecurityContext, params.keySet());
    McpChangeEventUtil.publishChangeEvent(
        response.getEntity(), response.getChangeType(), updatedBy);
    return McpResponseUtils.markHeld(
        McpResponseUtils.compact(response.getEntity(), response.getChangeType()),
        response.getPendingChangeRequestId());
  }

  private static RestUtil.PutResponse<TestCase> saveTestCase(
      TestCaseRepository repository,
      TestCase testCase,
      Authorizer authorizer,
      CatalogSecurityContext context,
      Set<String> suppliedParameters) {
    TestCase stored =
        TestCaseWriteAuthRequests.loadStoredForUpdate(repository, testCase.getFullyQualifiedName());
    final String updatedBy = context.getUserPrincipal().getName();
    RestUtil.PutResponse<TestCase> response;
    if (stored == null) {
      TestCase created =
          repository.create(null, testCase, updatedBy, ImpersonationContext.getImpersonatedBy());
      response =
          new RestUtil.PutResponse<>(Response.Status.CREATED, created, EventType.ENTITY_CREATED);
    } else {
      preserveOmittedText(testCase, stored, suppliedParameters);
      AuthRequest edit = TestCaseWriteAuthRequests.caseEditRequest(repository, stored, testCase);
      authorizer.authorize(context, edit.operationContext(), edit.resourceContext());
      repository.prepareInternal(testCase, true);
      response =
          repository.updateIfCurrent(
              null, stored, testCase, updatedBy, ImpersonationContext.getImpersonatedBy());
    }
    return response;
  }

  private static void preserveOmittedText(
      TestCase testCase, TestCase stored, Set<String> suppliedParameters) {
    if (!suppliedParameters.contains(DISPLAY_NAME)) {
      testCase.setDisplayName(stored.getDisplayName());
    }
    if (!suppliedParameters.contains(DESCRIPTION)) {
      testCase.setDescription(stored.getDescription());
    }
  }
}
