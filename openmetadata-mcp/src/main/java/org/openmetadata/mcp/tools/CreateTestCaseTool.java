package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.dqtests.TestCaseMapper;
import org.openmetadata.service.resources.feeds.MessageParser;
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
          TAGS);

  private final TestCaseMapper testCaseMapper = new TestCaseMapper();

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      CatalogSecurityContext catalogSecurityContext,
      Map<String, Object> params) {
    throw new UnsupportedOperationException("CreateTestCaseTool requires limit validation.");
  }

  static CreateTestCase parseRequest(final Map<String, Object> params) {
    rejectUnsupportedParameters(params);
    final String testDefinitionName = requiredArgument(params, TEST_DEFINITION_NAME);
    final String fqn = requiredArgument(params, FQN);
    final String name =
        params.containsKey(NAME)
            ? (String) params.get(NAME)
            : "TestCase_" + System.currentTimeMillis();
    final String displayName =
        params.containsKey(DISPLAY_NAME) ? CommonUtils.optString(params, DISPLAY_NAME) : name;
    return new CreateTestCase()
        .withName(name)
        .withDisplayName(displayName)
        .withDescription((String) params.getOrDefault(DESCRIPTION, "Test case created by MCP tool"))
        .withEntityLink(buildEntityLink(params, fqn))
        .withTestDefinition(testDefinitionName)
        .withParameterValues(readValues(params, PARAMETER_VALUES, TestCaseParameterValue.class))
        .withTags(readTags(params));
  }

  private static void rejectUnsupportedParameters(final Map<String, Object> params) {
    final List<String> unsupported =
        params.keySet().stream()
            .filter(key -> !SUPPORTED_PARAMETERS.contains(key))
            .sorted()
            .toList();
    if (!nullOrEmpty(unsupported)) {
      throw new IllegalArgumentException(
          "Unsupported parameters: " + String.join(", ", unsupported));
    }
  }

  private static String requiredArgument(final Map<String, Object> params, final String key) {
    final String value = (String) params.get(key);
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

  private static <T> List<T> readValues(
      final Map<String, Object> params, final String key, final Class<T> elementType) {
    final Object value = params.get(key);
    return value == null ? new ArrayList<>() : JsonUtils.readOrConvertValues(value, elementType);
  }

  private static List<TagLabel> readTags(final Map<String, Object> params) {
    final List<TagLabel> tags = readValues(params, TAGS, TagLabel.class);
    for (final TagLabel tag : listOrEmpty(tags)) {
      if (tag == null) {
        throw new IllegalArgumentException("Parameter 'tags' must contain tag label objects");
      }
      final String violations = ValidatorUtil.validate(tag);
      if (violations != null) {
        throw new IllegalArgumentException("Invalid tag label in parameter 'tags': " + violations);
      }
    }
    return tags;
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

    // The overwrite check runs here too, before prepare: setFullyQualifiedName above already
    // resolved the name, and a caller denied on EDIT_ALL must not have had a test suite written
    // for them either.
    CommonUtils.authorizeOverwrite(authorizer, catalogSecurityContext, Entity.TEST_CASE, testCase);

    repository.prepareInternal(testCase, false);

    LOG.info(
        "Creating test case '{}' with definition '{}' for entity: {}",
        request.getName(),
        request.getTestDefinition(),
        testCase.getEntityFQN());
    String impersonatedBy = ImpersonationContext.getImpersonatedBy();
    // createOrUpdate silently overwrites an existing test case with this name — tools.json
    // marks this tool destructiveHint:true for that reason.
    RestUtil.PutResponse<TestCase> response =
        repository.createOrUpdate(null, testCase, updatedBy, impersonatedBy);
    McpChangeEventUtil.publishChangeEvent(
        response.getEntity(), response.getChangeType(), updatedBy);
    return McpResponseUtils.markHeld(
        McpResponseUtils.compact(response.getEntity(), response.getChangeType()),
        response.getPendingChangeRequestId());
  }
}
