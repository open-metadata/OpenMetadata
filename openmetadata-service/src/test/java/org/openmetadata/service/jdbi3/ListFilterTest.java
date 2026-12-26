package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ContextFileRepository.ContextFileListFilter;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

class ListFilterTest {
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void test_parentResourceContext_resolvesExistingParent(boolean deleted) {
    UUID tableId = UUID.randomUUID();
    Table table = new Table().withId(tableId).withDeleted(deleted);
    ListFilter filter =
        new ListFilter(null)
            .addQueryParam("entityId", tableId.toString())
            .addQueryParam("entityType", Entity.TABLE);
    @SuppressWarnings("unchecked")
    EntityRepository<Table> tables = mock(EntityRepository.class);
    when(tables.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(tables.get(
            any(),
            eq(tableId),
            any(),
            argThat((RelationIncludes includes) -> includes.getDefaultInclude() == Include.ALL),
            anyBoolean()))
        .thenReturn(table);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.TABLE)).thenReturn(tables);
      ResourceContext<?> context = filter.getParentResourceContext();
      assertEquals(Entity.TABLE, context.getResource());
      assertSame(table, context.getEntity());
    }
  }

  @ParameterizedTest
  @CsvSource({
    ",",
    ",table",
    "'',table",
    "00000000-0000-0000-0000-000000000001,",
    "00000000-0000-0000-0000-000000000001,''"
  })
  void test_parentResourceContext_requiresBothParameters(String entityId, String entityType) {
    ListFilter filter =
        new ListFilter(null)
            .addQueryParam("entityId", entityId)
            .addQueryParam("entityType", entityType);

    assertNull(filter.getParentResourceContext());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {Entity.TABLE, Entity.DASHBOARD, Entity.USER, Entity.TEAM, Entity.GLOSSARY})
  void test_parentResourceContext_rejectsIdMissingFromRequestedType(String entityType) {
    UUID tableId = UUID.randomUUID();
    ListFilter filter =
        new ListFilter(null)
            .addQueryParam("entityId", tableId.toString())
            .addQueryParam("entityType", entityType);
    EntityRepository<?> repository = mock(EntityRepository.class);
    when(repository.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    when(repository.get(any(), eq(tableId), any(), any(RelationIncludes.class), anyBoolean()))
        .thenThrow(EntityNotFoundException.byId(tableId.toString()));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(entityType)).thenReturn(repository);
      EntityNotFoundException exception =
          assertThrows(EntityNotFoundException.class, filter::getParentResourceContext);
      assertEquals(
          CatalogExceptionMessage.entityNotFound(entityType, tableId.toString()),
          exception.getMessage());
    }
  }

  @ParameterizedTest
  @CsvSource({"true,include", "true,exclude", "false,include", "false,exclude"})
  void fqnRegexUsesCaseInsensitiveSearch(boolean mysql, String mode) {
    try (MockedStatic<DatasourceConfig> datasource = mockStatic(DatasourceConfig.class)) {
      DatasourceConfig config = mock(DatasourceConfig.class);
      datasource.when(DatasourceConfig::getInstance).thenReturn(config);
      when(config.isMySQL()).thenReturn(mysql);
      for (String axis : List.of("database", "databaseSchema", "table")) {
        for (boolean useFqn : List.of(false, true)) {
          ListFilter filter = new ListFilter();
          filter.addQueryParam(axis + "Regex", "Summary");
          filter.addQueryParam(axis + "RegexField", axis.equals("table") ? "name" : axis + ".name");
          filter.addQueryParam("regexMode", mode);
          filter.addQueryParam("regexFilterByFqn", Boolean.toString(useFqn));
          String condition =
              switch (axis) {
                case "database" -> filter.getDatabaseCondition("table_entity");
                case "databaseSchema" -> filter.getDatabaseSchemaCondition("table_entity");
                default -> filter.getTableNameRegexCondition("table_entity");
              };
          String field =
              (axis.equals("table") ? "" : axis + ".") + (useFqn ? "fullyQualifiedName" : "name");
          String expected =
              mysql
                  ? String.format(
                      "%sREGEXP_LIKE(JSON_UNQUOTE(JSON_EXTRACT(table_entity.json, '$.%s')), :%sRegex, 'i')",
                      mode.equals("exclude") ? "NOT " : "", field, axis)
                  : String.format(
                      "table_entity.json #>> '{%s}' %s :%sRegex",
                      field.replace(".", ","), mode.equals("exclude") ? "!~*" : "~*", axis);
          assertTrue(condition.contains(expected), condition);
          assertEquals("Summary", filter.getQueryParam(axis + "Regex"));
        }
      }
    }
  }

  @ParameterizedTest
  @CsvSource({"true", "false"})
  void queryRunnerRequesterKeepsOnlyThatRequestersQueryRunnerWorkflows(boolean mysql) {
    try (MockedStatic<DatasourceConfig> datasource = mockStatic(DatasourceConfig.class)) {
      DatasourceConfig config = mock(DatasourceConfig.class);
      datasource.when(DatasourceConfig::getInstance).thenReturn(config);
      when(config.isMySQL()).thenReturn(mysql);
      ListFilter unscoped = new ListFilter();
      assertFalse(unscoped.getCondition("automations_workflow").contains("QUERY_RUNNER"));

      ListFilter filter = new ListFilter();
      filter.addQueryParam(ListFilter.QUERY_RUNNER_REQUESTER_ID, "requester-id");
      String storedRequester =
          mysql
              ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.request.userId'))"
              : "json->'request'->>'userId'";
      assertTrue(
          filter
              .getCondition("automations_workflow")
              .contains(
                  "(workflowType <> 'QUERY_RUNNER' OR "
                      + storedRequester
                      + " = :queryRunnerRequesterId)"));
    }
  }

  @Test
  void relatedEntityIdKeepsOnlyFilesLinkedToThatAsset() {
    String assetId = UUID.randomUUID().toString();
    ContextFileListFilter filter = new ContextFileListFilter(Include.NON_DELETED);
    assertEquals("", filter.getRelatedEntityCondition());
    assertEquals(new ListFilter(Include.NON_DELETED).getCondition(), filter.getCondition());

    filter.addQueryParam(ContextFileListFilter.RELATED_ENTITY_ID, assetId);
    String condition = filter.getCondition("context_file");

    assertTrue(
        condition.contains(
            "(id IN (SELECT entity_relationship.toId FROM entity_relationship "
                + "WHERE entity_relationship.fromId = :relatedEntityIdParam "
                + "AND entity_relationship.toEntity = 'contextFile' "
                + "AND entity_relationship.relation = "
                + Relationship.RELATED_TO.ordinal()
                + "))"),
        condition);
    assertFalse(condition.contains(assetId), "the id is bound, never inlined: " + condition);
    assertEquals(assetId, filter.getQueryParam("relatedEntityIdParam"));
  }

  @Test
  void relatedEntityIdFiltersNoListingButTheDocumentsOne() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    String unfiltered = filter.getCondition("table_entity");

    filter.addQueryParam(ContextFileListFilter.RELATED_ENTITY_ID, UUID.randomUUID().toString());

    assertEquals(unfiltered, filter.getCondition("table_entity"));
    assertNull(filter.getQueryParam("relatedEntityIdParam"));
  }

  @Test
  void test_escapeApostrophe() {
    assertEquals("abcd", ListFilter.escape("abcd"));
    assertEquals("a''bcd", ListFilter.escape("a'bcd"));
    assertEquals("a''b''cd", ListFilter.escape("a'b'cd"));
    assertEquals("a''b''c''d", ListFilter.escape("a'b'c'd"));
    assertEquals("a''b''c\\_d", ListFilter.escape("a'b'c_d"));
    assertEquals("a''b\\_c\\_d", ListFilter.escape("a'b_c_d"));
    assertEquals("a\\_b\\_c\\_d", ListFilter.escape("a_b_c_d"));
  }

  // A bound LIKE value keeps apostrophes as typed and escapes only the LIKE metacharacters.
  @Test
  void test_escapeLikeBindValue() {
    assertEquals("customer's", ListFilter.escapeLikeBindValue("customer's"));
    assertEquals("100\\%", ListFilter.escapeLikeBindValue("100%"));
    assertEquals("a\\_b", ListFilter.escapeLikeBindValue("a_b"));
    assertEquals("c:\\\\dir", ListFilter.escapeLikeBindValue("c:\\dir"));
  }

  @Test
  void test_escapeBackslashAndApostrophe_passesThroughPlainStrings() {
    assertEquals("abcd", ListFilter.escapeBackslashAndApostrophe("abcd"));
    assertEquals("", ListFilter.escapeBackslashAndApostrophe(""));
  }

  @Test
  void test_escapeBackslashAndApostrophe_doublesApostrophes() {
    // ' → '' for the SQL string-literal layer
    assertEquals("a''b", ListFilter.escapeBackslashAndApostrophe("a'b"));
    assertEquals("''", ListFilter.escapeBackslashAndApostrophe("'"));
  }

  @Test
  void test_escapeBackslashAndApostrophe_doublesBackslashesBeforeApostrophes() {
    // \ → \\ for the SQL string-literal layer (MySQL default + Postgres legacy mode);
    // backslash escape must run BEFORE apostrophe escape so the \\ we just inserted
    // is not itself re-doubled by a subsequent pass.
    assertEquals("a\\\\b", ListFilter.escapeBackslashAndApostrophe("a\\b"));
    assertEquals("\\\\\\\\", ListFilter.escapeBackslashAndApostrophe("\\\\"));
    assertEquals("a\\\\''b", ListFilter.escapeBackslashAndApostrophe("a\\'b"));
  }

  @Test
  void test_escape_alsoDoublesBackslashesViaBackslashAndApostrophe() {
    // Regression guard: escape() composes through escapeBackslashAndApostrophe, so a
    // literal backslash in the input must come out doubled (defence-in-depth against
    // SQL string-literal escape interpretation, on top of the existing LIKE underscore
    // escape).
    assertEquals("a\\\\b", ListFilter.escape("a\\b"));
    assertEquals("a\\\\b\\_c", ListFilter.escape("a\\b_c"));
  }

  @Test
  void addCondition() {
    String condition;
    ListFilter filter = new ListFilter();

    condition = filter.addCondition(List.of("a", "b"));
    assertEquals("a AND b", condition);

    condition = filter.addCondition(List.of("foo=`abcf`", "", ""));
    assertEquals("foo=`abcf`", condition);

    condition = filter.addCondition(List.of("foo=`abcf`", "v in ('A', 'B')", "x > 6"));
    assertEquals("foo=`abcf` AND v in ('A', 'B') AND x > 6", condition);

    condition = filter.addCondition(new ArrayList<>());
    assertEquals("", condition);
  }

  @Test
  void getCondition() {
    ListFilter filter = new ListFilter();
    String condition = filter.getCondition("foo");
    assertEquals("WHERE foo.deleted = FALSE", condition);

    filter = new ListFilter();
    filter.addQueryParam("testCaseStatus", "Failed");
    condition = filter.getCondition("foo");
    assertEquals("WHERE foo.deleted = FALSE AND status = :testCaseStatus", condition);
  }

  @Test
  void getCondition_executionAssetIds() {
    // /api/v1/agentExecutions?agentId=… must reach the WHERE clause — without it the listing
    // ignored the filter and returned another application's records.
    ListFilter filter = new ListFilter();
    filter.addQueryParam("agentId", "agent-id");
    String condition = filter.getCondition();
    assertTrue(condition.contains("agentId = :agentId"), condition);

    filter = new ListFilter();
    filter.addQueryParam("serverId", "server-id");
    condition = filter.getCondition();
    assertTrue(condition.contains("serverId = :serverId"), condition);

    assertFalse(new ListFilter().getCondition().contains("agentId"));
  }

  @Test
  void getCondition_changeSetOntologyBindsTheIdAndOnlyFiltersChangeSets() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("changeSetOntologyId", "11111111-1111-1111-1111-111111111111");

    String condition = filter.getCondition("ontology_change_set_entity");

    assertTrue(condition.contains("ontology_change_set_entity.id IN (SELECT"), condition);
    assertTrue(condition.contains("entity_relationship.fromId = :changeSetOntologyIdParam"));
    assertTrue(condition.contains("entity_relationship.fromEntity = 'ontology'"));
    assertFalse(condition.contains("11111111"), condition);
    assertEquals(
        "11111111-1111-1111-1111-111111111111", filter.getQueryParam("changeSetOntologyIdParam"));
    assertFalse(filter.getCondition("ontology_concept_entity").contains("changeSetOntologyId"));
  }

  @Test
  void taskConditions_bindValuesInsteadOfInliningThemInSql() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("taskType", "task-type");
    filter.addQueryParam("taskFormType", "form-type");
    filter.addQueryParam("taskFormCategory", "follow-up");
    filter.addQueryParam("taskPriority", "high");

    String condition = filter.getCondition();

    assertTrue(condition.contains("type = :taskType"), condition);
    assertTrue(condition.contains("taskType = :taskFormType"), condition);
    assertTrue(condition.contains("taskCategory = :taskFormCategory"), condition);
    assertTrue(condition.contains("priority = :taskPriority"), condition);
    assertFalse(condition.contains("follow-up"), condition);
    assertEquals("task-type", filter.getQueryParam("taskType"));
    assertEquals("form-type", filter.getQueryParam("taskFormType"));
    assertEquals("follow-up", filter.getQueryParam("taskFormCategory"));
    assertEquals("high", filter.getQueryParam("taskPriority"));
  }

  @Test
  void getCondition_neverFiltersMemoriesByShareConfigVisibility() {
    // The search reindex reads memories through this filter, and a user's own PRIVATE/SHARED
    // memories have to reach the index to stay findable in the ContextCenter listing.
    String condition = new ListFilter().getCondition("context_memory");

    assertFalse(condition.contains("shareConfig.visibility"));
    assertFalse(condition.contains("shareConfig'->>'visibility"));
  }

  @Test
  void getCondition_primaryEntityIdFiltersPillsByAppliedToEdge() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("primaryEntityId", "11111111-1111-1111-1111-111111111111");
    String condition = filter.getCondition("cm");
    assertTrue(condition.contains("SELECT entity_relationship.toId"));
    assertTrue(condition.contains("entity_relationship.fromId = :primaryEntityIdParam"));
    assertTrue(condition.contains("entity_relationship.toEntity = 'contextMemory'"));
    assertTrue(
        condition.contains(
            "entity_relationship.relation = "
                + org.openmetadata.schema.type.Relationship.APPLIED_TO.ordinal()));
    assertEquals(
        "11111111-1111-1111-1111-111111111111",
        filter.getQueryParams().get("primaryEntityIdParam"));
  }

  @Test
  void getDomainCondition_appliedForDataAssetEntityType() {
    // A data-asset list is scoped to the selected domain (navbar global domain filter).
    ListFilter filter = new ListFilter();
    filter.addQueryParam("domainId", "11111111-1111-1111-1111-111111111111");
    filter.addQueryParam("entityType", "table");
    String condition = filter.getCondition("table_entity");
    assertTrue(
        condition.contains("'11111111-1111-1111-1111-111111111111'"),
        "data-asset list should be scoped by the selected domain");
  }

  @Test
  void getDomainCondition_matchesEveryGivenDomainId() {
    // The navbar filter passes the selected domain and its sub-domains as resolved ids.
    ListFilter filter = new ListFilter();
    filter.addQueryParam(
        "domainId", "11111111-1111-1111-1111-111111111111,22222222-2222-2222-2222-222222222222");
    String condition = filter.getCondition("table_entity");
    assertTrue(
        condition.contains(
            "fromId IN ('11111111-1111-1111-1111-111111111111','22222222-2222-2222-2222-222222222222')"));
    assertFalse(condition.contains("domain_entity"));
  }

  @ParameterizedTest
  @CsvSource({"true", "false"})
  void getDomainCondition_keepsSystemProvidedItemsWhenAsked(boolean mysql) {
    try (MockedStatic<DatasourceConfig> datasource = mockStatic(DatasourceConfig.class)) {
      DatasourceConfig config = mock(DatasourceConfig.class);
      datasource.when(DatasourceConfig::getInstance).thenReturn(config);
      when(config.isMySQL()).thenReturn(mysql);
      ListFilter filter = new ListFilter();
      filter.addQueryParam("domainId", "11111111-1111-1111-1111-111111111111");
      filter.addQueryParam("domainAccessControl", "true");
      assertFalse(filter.getDomainCondition("classification").contains("provider"));

      filter.addQueryParam(ListFilter.KEEPS_SYSTEM_PROVIDED, "true");
      String provider =
          mysql
              ? "JSON_UNQUOTE(JSON_EXTRACT(classification.json, '$.provider'))"
              : "classification.json->>'provider'";
      assertTrue(
          filter.getDomainCondition("classification").endsWith(" OR " + provider + " = 'system')"),
          filter.getDomainCondition("classification"));
    }
  }

  @Test
  void getDomainCondition_bindsAnIdThatIsNotAUuid() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("domainId", "x') OR ('1'='1");
    String condition = filter.getCondition("table_entity");
    assertTrue(condition.contains("fromId IN (:domainId_0)"));
    assertEquals("x) OR (1=1", filter.getQueryParams().get("domainId_0"));
  }

  @Test
  void getDomainCondition_restrictsMembershipRowsToTheListedType() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("domainId", "11111111-1111-1111-1111-111111111111");
    filter.addQueryParam("domainEntityType", "table");
    assertTrue(
        filter.getCondition("table_entity").contains("entity_relationship.toEntity = 'table'"));

    filter.addQueryParam("domainAccessControl", "true");
    String accessCondition = filter.getCondition("table_entity");
    assertTrue(accessCondition.contains("er.toEntity = 'table'"));
    assertTrue(accessCondition.contains("er2.toEntity = 'table'"));
  }

  @Test
  void getDomainCondition_accessCheckIsOneAntiJoinOnPostgresAndAnOrOnMySql() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("domainId", "11111111-1111-1111-1111-111111111111");
    filter.addQueryParam("domainAccessControl", "true");
    String postgres = filter.getCondition("table_entity");
    assertTrue(postgres.contains("AND NOT EXISTS (SELECT er2.toId"));
    assertTrue(postgres.contains("er2.toId = er.toId"));
    assertFalse(postgres.contains(" OR "));

    try (MockedStatic<DatasourceConfig> ds = mockStatic(DatasourceConfig.class)) {
      DatasourceConfig mysqlConfig = mock(DatasourceConfig.class);
      ds.when(DatasourceConfig::getInstance).thenReturn(mysqlConfig);
      when(mysqlConfig.isMySQL()).thenReturn(true);
      String mysql = filter.getCondition("table_entity");
      assertTrue(mysql.contains(") OR table_entity.id IN (SELECT er2.toId"));
      assertFalse(mysql.contains("er2.toId = er.toId"));
    }
  }

  @Test
  void getDomainCondition_ignoresAnEntityTypeThatIsNotAPlainName() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("domainId", "11111111-1111-1111-1111-111111111111");
    filter.addQueryParam("domainEntityType", "table' OR '1'='1");
    assertFalse(filter.getCondition("table_entity").contains("toEntity"));
  }

  @Test
  void getDomainCondition_appliedWhenEntityTypeUnset_backwardCompatible() {
    // Existing ?domain= callers do not set entityType; that path must keep working unchanged.
    ListFilter filter = new ListFilter();
    filter.addQueryParam("domainId", "11111111-1111-1111-1111-111111111111");
    String condition = filter.getCondition("table_entity");
    assertTrue(
        condition.contains("'11111111-1111-1111-1111-111111111111'"),
        "explicit ?domain= without entityType must still apply (backward-compatible)");
  }

  @Test
  void getAssignee_dottedUsername_hashesNameAsSingleFqnComponent() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("assignee", "john.doe");
    filter.getCondition("task");

    String actual = filter.getQueryParams().get("assigneeFqnHash_0");
    assertEquals(FullyQualifiedName.buildHash(FullyQualifiedName.quoteName("john.doe")), actual);
    assertNotEquals(FullyQualifiedName.buildHash("john.doe"), actual);
  }

  @Test
  void getAssignee_plainUsername_hashUnchanged() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("assignee", "admin");
    filter.getCondition("task");

    assertEquals(
        FullyQualifiedName.buildHash("admin"), filter.getQueryParams().get("assigneeFqnHash_0"));
  }

  @Test
  void test_getAgentTypeCondition_singleAgentType() {
    ListFilter filter = new ListFilter();

    filter.addQueryParam("agentType", "CollateAI");
    String condition = filter.getCondition("app_entity");
    assertTrue(
        condition.contains("JSON_EXTRACT(json, '$.agentType') IN (:agentType_0)")
            || condition.contains("json->>'agentType' IN (:agentType_0)"));
    assertEquals("CollateAI", filter.getQueryParams().get("agentType_0"));
  }

  @Test
  void test_getAgentTypeCondition_multipleAgentTypes() {
    ListFilter filter = new ListFilter();

    filter.addQueryParam("agentType", "CollateAI,Metadata,CollateAITierAgent");
    String condition = filter.getCondition("app_entity");

    assertTrue(condition.contains("IN (:agentType_0,:agentType_1,:agentType_2)"));
    assertFalse(condition.contains(" OR "));
    assertEquals("CollateAI", filter.getQueryParams().get("agentType_0"));
    assertEquals("Metadata", filter.getQueryParams().get("agentType_1"));
    assertEquals("CollateAITierAgent", filter.getQueryParams().get("agentType_2"));
  }

  @Test
  void test_getAgentTypeCondition_withWhitespace() {
    ListFilter filter = new ListFilter();

    filter.addQueryParam("agentType", " CollateAI , Metadata , CollateAITierAgent ");
    String condition = filter.getCondition("app_entity");

    assertTrue(condition.contains("IN (:agentType_0,:agentType_1,:agentType_2)"));
    assertFalse(condition.contains(" OR "));
    assertEquals("CollateAI", filter.getQueryParams().get("agentType_0"));
    assertEquals("Metadata", filter.getQueryParams().get("agentType_1"));
    assertEquals("CollateAITierAgent", filter.getQueryParams().get("agentType_2"));
  }

  @Test
  void test_getAgentTypeCondition_emptyOrNull() {
    ListFilter filter = new ListFilter();

    // Test null agent type
    String condition = filter.getCondition("app_entity");
    assertFalse(condition.contains("agentType"));

    // Test empty agent type
    filter.addQueryParam("agentType", "");
    condition = filter.getCondition("app_entity");
    assertFalse(condition.contains("agentType"));

    // Test whitespace only
    filter = new ListFilter();
    filter.addQueryParam("agentType", "   ");
    condition = filter.getCondition("app_entity");
    assertFalse(condition.contains("agentType"));
  }

  @Test
  void test_getAgentTypeCondition_singleAgentTypeWithComma() {
    ListFilter filter = new ListFilter();

    filter.addQueryParam("agentType", "CollateAI,");
    String condition = filter.getCondition("app_entity");

    assertTrue(condition.contains(":agentType_0"));
    assertEquals("CollateAI", filter.getQueryParams().get("agentType_0"));
    assertNull(filter.getQueryParams().get("agentType_1"));
  }

  @Test
  void test_serverIdConditionAppliesWhenServerIdParamPresent() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("serverId", "mcp-server-1");

    // The MCP execution time-series list/delete path builds its WHERE via the no-arg
    // getCondition() (null table name, to avoid a deleted-column clause time-series tables lack).
    // serverId is an MCP-execution-only query param, so gating the predicate on the table name
    // silently dropped the server scope and leaked other servers' rows into the result.
    assertTrue(filter.getCondition().contains("serverId = :serverId"));
    assertTrue(filter.getCondition("mcp_execution_entity").contains("serverId = :serverId"));

    ListFilter noServerId = new ListFilter();
    assertFalse(noServerId.getCondition().contains("serverId = :serverId"));
  }

  /**
   * `?service=` filtering must bind two related patterns:
   *   - {@code :serviceHash} for "any descendant of the service" — used by every
   *     service-filtered listing's WHERE clause via getFqnPrefixCondition.
   *   - {@code :serviceHashExact} for "the service itself as a parent" — matched against
   *     the generated {@code parentFqnHash} column by the root listing to keep only
   *     direct children.
   *
   * Both binds must reflect the same MD5 prefix; only the trailing LIKE pattern differs.
   * This is the contract that ContainerDAO.listRoot{Before,After,Count} relies on — and
   * {@code serviceHashExact} carries no wildcard precisely so the planner can serve it
   * from idx_storage_container_entity_parent_children (#22530).
   */
  @Test
  void test_getServiceCondition_bindsBothPrefixAndExactParentPatterns() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("service", "aws_s3");

    String condition = filter.getCondition("storage_container_entity");
    assertTrue(
        condition.contains("storage_container_entity.fqnHash LIKE :serviceHash"),
        "WHERE clause should reference the service prefix LIKE bind. Got: " + condition);

    String hashLike = (String) filter.getQueryParams().get("serviceHash");
    String hashExact = (String) filter.getQueryParams().get("serviceHashExact");
    assertNotNull(hashLike, "serviceHash bind must be set when service is filtered");
    assertNotNull(hashExact, "serviceHashExact bind must be set for depth-aware listings");

    // In ContainerDAO.listRoot* the SQL uses them as:
    //   fqnHash       LIKE :serviceHash       -- '<hash>.%' matches all descendants
    //   parentFqnHash LIKE :serviceHashExact  -- '<hash>'   keeps only direct children
    int prefixEnd = hashLike.indexOf('%');
    assertTrue(prefixEnd > 0, "serviceHash should be of form '<hash>.%', got: " + hashLike);
    String prefix = hashLike.substring(0, prefixEnd);
    assertEquals(prefix + "%", hashLike);
    assertEquals(prefix.substring(0, prefix.length() - 1), hashExact);
    assertFalse(
        hashExact.contains("%") || hashExact.contains("_"),
        "serviceHashExact must stay wildcard-free so the LIKE degenerates to an indexable"
            + " equality. Got: "
            + hashExact);
  }

  /**
   * A service whose name contains a dot (e.g. {@code aws.s3}) must hash as a single
   * quoted segment rather than splitting into {@code aws} + {@code s3}. This is the
   * special-char handling the FQN parser provides via {@code quoteName}; the listing
   * SQL relies on the resulting hash matching what ContainerRepository writes at create
   * time. Regression guard: a previous quote-stripping pass produced two hashes for a
   * single dotted name and silently broke {@code ?service=...&root=true}.
   */
  @Test
  void test_getServiceCondition_dottedServiceNameUsesSingleHashedSegment() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("service", "aws.s3");
    filter.getCondition("storage_container_entity");

    String hashLike = (String) filter.getQueryParams().get("serviceHash");
    String hashExact = (String) filter.getQueryParams().get("serviceHashExact");
    assertNotNull(hashLike);
    assertNotNull(hashExact);

    // The MD5 of a single quoted segment is 32 hex chars; with the trailing ".%" suffix
    // the prefix bind is exactly 34 chars. Two-segment-or-more service names would
    // produce a longer prefix because each additional segment adds 33 chars (1 dot +
    // 32 hex). 34 confirms quoteName collapsed the dotted name into one segment.
    int prefixEnd = hashLike.indexOf('%');
    assertEquals(34, prefixEnd + 1, "Dotted service name should hash to exactly one segment");

    // The exact bind must mirror this: the same single 32-char hashed segment, no suffix.
    assertEquals(32, hashExact.length(), "Dotted service name should hash to one 32-char segment");
    assertEquals(hashLike.substring(0, 32), hashExact, "Both binds must share the same hash");
  }

  /**
   * {@code ?root=true} without {@code ?service=} must not bind {@code :serviceHash}
   * either — confirming that the depth bind {@code :serviceHashExact} the
   * {@code ContainerDAO.listRoot*} SQL references is not silently produced by ListFilter
   * for a no-service call. The DAO override has to default this bind itself
   * ({@code rootListingParams}) so the SQL stays runnable. Regression guard for the
   * "GET /containers?root=true (no service) crashes with missing-named-parameter" bug.
   */
  @Test
  void test_noServiceFilter_doesNotBindServicePatterns() {
    ListFilter filter = new ListFilter().addQueryParam("root", "true");
    filter.getCondition("storage_container_entity");

    assertNull(
        filter.getQueryParams().get("serviceHash"),
        "serviceHash must not be bound when ?service= is absent");
    assertNull(
        filter.getQueryParams().get("serviceHashExact"),
        "serviceHashExact must not be bound when ?service= is absent — DAO defaults it");
  }

  /**
   * Confirms the `?include=` flag still routes through the standard <sqlCondition> slot
   * regardless of which entity-specific prefix filter is in use. This is the bridge the
   * Deleted-toggle UI relies on: the user's choice translates to {@code include=} on the
   * URL, which becomes a deleted clause inside the WHERE we share with the depth check.
   */
  @Test
  void test_includeIsHonouredAlongsideServicePrefix() {
    // Default (include = NON_DELETED) → AND deleted = FALSE
    ListFilter ndFilter = new ListFilter(Include.NON_DELETED).addQueryParam("service", "aws_s3");
    String ndCond = ndFilter.getCondition("storage_container_entity");
    assertTrue(ndCond.contains("storage_container_entity.deleted = FALSE"), ndCond);

    // ALL drops the deleted predicate altogether
    ListFilter allFilter = new ListFilter(Include.ALL).addQueryParam("service", "aws_s3");
    String allCond = allFilter.getCondition("storage_container_entity");
    assertFalse(allCond.contains("storage_container_entity.deleted = FALSE"), allCond);
    assertFalse(allCond.contains("storage_container_entity.deleted = TRUE"), allCond);

    // DELETED restricts to soft-deleted rows
    ListFilter delFilter = new ListFilter(Include.DELETED).addQueryParam("service", "aws_s3");
    String delCond = delFilter.getCondition("storage_container_entity");
    assertTrue(delCond.contains("storage_container_entity.deleted = TRUE"), delCond);
  }

  @Test
  void test_getTaskCreatedAtRangeCondition_bothBounds() {
    ListFilter filter = new ListFilter();
    filter.addQueryParam("taskStartTs", "1000");
    filter.addQueryParam("taskEndTs", "2000");
    String condition = filter.getCondition("task_entity");
    assertTrue(condition.contains("task_entity.createdAt >= 1000"), condition);
    assertTrue(condition.contains("task_entity.createdAt <= 2000"), condition);
  }

  @Test
  void test_getTaskCreatedAtRangeCondition_startOnly() {
    ListFilter filter = new ListFilter().addQueryParam("taskStartTs", "1000");
    String condition = filter.getCondition("task_entity");
    assertTrue(condition.contains("task_entity.createdAt >= 1000"), condition);
    assertFalse(condition.contains("createdAt <="), condition);
  }

  @Test
  void test_getTaskCreatedAtRangeCondition_endOnly() {
    ListFilter filter = new ListFilter().addQueryParam("taskEndTs", "2000");
    String condition = filter.getCondition("task_entity");
    assertTrue(condition.contains("task_entity.createdAt <= 2000"), condition);
    assertFalse(condition.contains("createdAt >="), condition);
  }

  @Test
  void test_getTaskCreatedAtRangeCondition_absentWhenNoParams() {
    String condition = new ListFilter().getCondition("task_entity");
    assertFalse(condition.contains("createdAt"), condition);
  }

  @Test
  void test_getFolderCondition_emptyWhenFolderIdAbsent() {
    assertEquals("", new ListFilter(Include.ALL).getFolderCondition());
  }

  @Test
  void test_getFolderCondition_emptyWhenFolderIdBlank() {
    ListFilter filter = new ListFilter(Include.ALL).addQueryParam("folderId", "");
    assertEquals("", filter.getFolderCondition());
  }

  @Test
  void test_getFolderCondition_buildsParameterizedContainsSubquery() {
    ListFilter filter = new ListFilter(Include.ALL).addQueryParam("folderId", "folder-123");

    String expected =
        "(id IN (SELECT entity_relationship.toId FROM entity_relationship "
            + "WHERE entity_relationship.fromId = :folderIdParam "
            + "AND entity_relationship.fromEntity = 'folder' "
            + "AND entity_relationship.toEntity = 'contextFile' "
            + "AND entity_relationship.relation = "
            + Relationship.CONTAINS.ordinal()
            + "))";

    assertEquals(expected, filter.getFolderCondition());
    assertEquals("folder-123", filter.getQueryParam("folderIdParam"));
  }

  @Test
  void test_taskStatusGroup_openIncludesSharedOpenAndDarApproved() {
    ListFilter filter = new ListFilter().addQueryParam("taskStatusGroup", "open");
    String condition = filter.getCondition("task_entity");

    // Shared open statuses. Granted is not here — it's DAR-only and routed to the Closed bucket.
    assertTrue(
        condition.contains(
            "task_entity.status IN ('Open', 'InProgress', 'Pending', 'ManualRevoke')"),
        condition);
    // DAR-only bump: Approved counts as open for DataAccessRequest rows (still awaiting grant).
    assertTrue(
        condition.contains(
            "task_entity.type = 'DataAccessRequest' AND task_entity.status = 'Approved'"),
        condition);
    // Granted must not appear on the open side — the reported UX bug.
    assertFalse(condition.contains("'Granted'"), condition);
  }

  @Test
  void test_taskStatusGroup_closedIncludesTerminalAndGrantedAndNonDarApproved() {
    ListFilter filter = new ListFilter().addQueryParam("taskStatusGroup", "closed");
    String condition = filter.getCondition("task_entity");

    // Shared terminal statuses — Granted is in this list unconditionally because it's
    // DAR-only in practice; keeps the SQL branch count minimal.
    assertTrue(
        condition.contains(
            "task_entity.status IN ('Granted', 'Rejected', 'Completed', 'Cancelled', 'Failed', 'Revoked', 'Expired')"),
        condition);
    // Non-DAR Approved is terminal (Glossary/DescriptionUpdate/etc.) — belongs in Closed tab.
    assertTrue(
        condition.contains(
            "task_entity.type <> 'DataAccessRequest' AND task_entity.status = 'Approved'"),
        condition);
  }

  @Test
  void test_taskStatusGroup_openAndClosedAreDisjoint() {
    // Row-aware buckets: every (type, status) combination lands in exactly one of
    // open/closed so All = Open + Closed for both DAR and non-DAR task types.
    ListFilter openFilter = new ListFilter().addQueryParam("taskStatusGroup", "open");
    ListFilter closedFilter = new ListFilter().addQueryParam("taskStatusGroup", "closed");

    String openCond = openFilter.getCondition("task_entity");
    String closedCond = closedFilter.getCondition("task_entity");

    // Non-DAR Approved lives in closed, never in open.
    assertFalse(
        openCond.contains("<> 'DataAccessRequest' AND task_entity.status = 'Approved'"),
        "Non-DAR Approved must not appear in the open bucket: " + openCond);
    // DAR Approved lives in open, never in closed.
    assertFalse(
        closedCond.contains(
            "task_entity.type = 'DataAccessRequest' AND task_entity.status = 'Approved'"),
        "DAR Approved must not appear in the closed bucket: " + closedCond);
    // DAR Granted lives in closed, never in open (Slack-thread regression guard).
    assertFalse(
        openCond.contains("'Granted'"),
        "Granted must not appear in the open bucket at all: " + openCond);
  }

  @Test
  void test_taskStatusGroup_activeIsUnchanged() {
    // Preserves the existing 'active' definition used by DAR-scoped callers.
    ListFilter filter = new ListFilter().addQueryParam("taskStatusGroup", "active");
    String condition = filter.getCondition("task_entity");

    assertTrue(
        condition.contains(
            "task_entity.status IN ('Open', 'InProgress', 'Pending', 'Approved', 'Granted', 'ManualRevoke')"),
        condition);
  }

  @Test
  void test_getFolderCondition_folderIdIsNotInlined_soNoInjection() {
    String hostile = "x') OR 1=1 --";
    ListFilter filter = new ListFilter(Include.ALL).addQueryParam("folderId", hostile);

    String condition = filter.getFolderCondition();
    assertFalse(condition.contains("OR 1=1"), condition);
    assertTrue(condition.contains(":folderIdParam"), condition);
    assertEquals(hostile, filter.getQueryParam("folderIdParam"));
  }

  @Test
  void test_getServiceCondition_filtersDatabaseHierarchyTables() {
    // The database hierarchy below `databases` is FQN-prefixed by the service, so the
    // generic service condition applies to it unchanged.
    List<String> tableNames =
        List.of("table_entity", "database_schema_entity", "stored_procedure_entity");
    for (String tableName : tableNames) {
      ListFilter filter =
          new ListFilter(Include.NON_DELETED).addQueryParam("service", "my_service");
      assertEquals(tableName + ".fqnHash LIKE :serviceHash", filter.getServiceCondition(tableName));
      assertEquals(
          FullyQualifiedName.buildHash("my_service") + ".%",
          filter.getQueryParams().get("serviceHash"));
    }
  }

  @Test
  void test_getServiceCondition_absentServiceYieldsNoCondition() {
    assertEquals("", new ListFilter(Include.NON_DELETED).getServiceCondition("table_entity"));
  }

  /**
   * The generic list and count paths call {@code getCondition()}, which passes a null table name,
   * so these predicates have to survive that rather than keying off the table.
   */
  @Test
  void test_announcementStatus_derivesTheWindowWithoutATableName() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("announcementStatus", "Expired");

    String condition = filter.getCondition();

    assertTrue(condition.contains("endTime <"), condition);
  }

  @Test
  void test_announcementStatus_scheduledLooksAtStartTime() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("announcementStatus", "Scheduled");

    assertTrue(filter.getCondition().contains("startTime >"));
  }

  /**
   * The stored {@code status} column is a snapshot of the last write, so the announcement filter
   * must never fall through to it - and the generic {@code status} parameter, which other resources
   * share, must keep meaning that column.
   */
  @Test
  void test_announcementStatus_doesNotTouchTheStoredStatusColumn() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("announcementStatus", "Active");

    String condition = filter.getCondition();

    assertFalse(condition.contains("status IN"), condition);
    assertFalse(condition.contains("status LIKE"), condition);
    assertTrue(condition.contains("startTime <="), condition);
    assertTrue(condition.contains("endTime >="), condition);
  }

  @Test
  void test_isTimeDependent_coversTheWindowDerivedFilters() {
    // These two compare the announcement window against the wall clock, so their row set changes
    // with nothing written — ListCountCache has to skip them rather than cache a total that
    // invalidation hooks will never clear.
    ListFilter byStatus = new ListFilter(Include.NON_DELETED);
    byStatus.addQueryParam("announcementStatus", "Active");

    ListFilter byActive = new ListFilter(Include.NON_DELETED);
    byActive.addQueryParam("active", "true");

    assertTrue(byStatus.isTimeDependent());
    assertTrue(byActive.isTimeDependent());
  }

  @Test
  void test_isTimeDependent_isFalseForFiltersDerivedFromStoredState() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("announcementType", "Notice");

    assertFalse(filter.isTimeDependent());
    assertFalse(new ListFilter(Include.NON_DELETED).isTimeDependent());
  }

  @Test
  void test_active_appliesWithoutATableName() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("active", "true");

    String condition = filter.getCondition();

    assertTrue(condition.contains("startTime <="), condition);
    assertTrue(condition.contains("endTime >="), condition);
  }

  @Test
  void test_announcementType_filtersOnTheGeneratedColumn() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("announcementType", "Deprecation");

    assertTrue(filter.getCondition().contains("type = :announcementType"));
  }

  @Test
  void test_systemAnnouncement_true_matchesAnnouncementsWithNoEntityLink() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("systemAnnouncement", "true");

    assertTrue(filter.getCondition().contains("entityLink IS NULL"));
  }

  @Test
  void test_systemAnnouncement_false_matchesEntityAnnouncementsOnly() {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("systemAnnouncement", "false");

    assertTrue(filter.getCondition().contains("entityLink IS NOT NULL"));
  }

  private static final String POSTGRES_ENTITY_LINK_HASH_CONDITION =
      "md5(COALESCE(entityLink, '')) = :entityLinkHash";
  private static final String MYSQL_ENTITY_LINK_HASH_CONDITION = "entityLinkHash = :entityLinkHash";
  private static final String ENTITY_LINK_CONDITION = "entityLink = :entityLink";
  private static final String MD5_CALL = "md5(";
  private static final String ENTITY_LINK_HASH_PARAM = "entityLinkHash";
  private static final String WORKFLOW_INSTANCE_ID_PARAM = "workflowInstanceId";
  private static final String WORKFLOW_INSTANCE_ID_CONDITION =
      "workflowInstanceId = :workflowInstanceId";

  /**
   * The run list for an entity is only an index lookup when its condition is exactly the key of
   * idx_wf_instance_entity_link from the 2.0.7 migration: md5(COALESCE(entityLink, '')) on
   * PostgreSQL, the entityLinkHash virtual column on MySQL. Any drift in either text silently turns
   * the lookup back into a scan of every run.
   */
  @Test
  void entityLinkHashCondition_matchesTheEntityLinkIndexKeyOnEachDialect() {
    final ListFilter filter = new ListFilter(null);
    filter.addQueryParam("entityLink", "<#E::glossaryTerm::g.t>");
    filter.addQueryParam(ENTITY_LINK_HASH_PARAM, "0cc175b9c0f1b6a831c399e269772661");

    final String postgres = filter.getCondition();
    assertTrue(postgres.contains(POSTGRES_ENTITY_LINK_HASH_CONDITION));
    assertTrue(postgres.contains(ENTITY_LINK_CONDITION));

    try (MockedStatic<DatasourceConfig> ds = mockStatic(DatasourceConfig.class)) {
      final DatasourceConfig mysqlConfig = mock(DatasourceConfig.class);
      ds.when(DatasourceConfig::getInstance).thenReturn(mysqlConfig);
      when(mysqlConfig.isMySQL()).thenReturn(true);
      final String mysql = filter.getCondition();
      assertTrue(mysql.contains(MYSQL_ENTITY_LINK_HASH_CONDITION));
      assertFalse(mysql.contains(MD5_CALL));
    }
  }

  @Test
  void entityLinkHashCondition_absentWhenNotRequested() {
    final ListFilter filter = new ListFilter(null);
    filter.addQueryParam("entityLink", "<#E::glossaryTerm::g.t>");
    assertFalse(filter.getCondition().contains(ENTITY_LINK_HASH_PARAM));
  }

  @Test
  void workflowInstanceIdCondition_appliedOnlyWhenRequested() {
    final ListFilter filter = new ListFilter(null);
    assertFalse(filter.getCondition().contains(WORKFLOW_INSTANCE_ID_PARAM));

    filter.addQueryParam(WORKFLOW_INSTANCE_ID_PARAM, "11111111-1111-1111-1111-111111111111");
    assertTrue(filter.getCondition().contains(WORKFLOW_INSTANCE_ID_CONDITION));
  }

  // A null include means "no deletion scoping" — an explicit ALL — never the no-arg
  // NON_DELETED default, whose deleted clause is invalid on the time-series tables that
  // have no deleted column. Consumers of getInclude() must never observe a null.
  @Test
  void aNullIncludeIsAnExplicitAllThatEmitsNoDeletedClause() {
    final ListFilter filter = new ListFilter(null);

    assertEquals(Include.ALL, filter.getInclude());
    assertEquals("", filter.getIncludeCondition(null));
    assertFalse(filter.getCondition().contains("deleted"));
  }

  @Test
  void theNoArgConstructorKeepsTheNonDeletedDefaultForEntityTables() {
    assertEquals(Include.NON_DELETED, new ListFilter().getInclude());
    assertEquals("deleted = FALSE", new ListFilter().getIncludeCondition(null));
    assertEquals("deleted = TRUE", new ListFilter(Include.DELETED).getIncludeCondition(null));
    assertEquals("", new ListFilter(Include.ALL).getIncludeCondition(null));
  }

  // An incident list filtered by a domain covers its sub-domains, so the param holds several ids.
  @Test
  void incidentDomainFilterMatchesEveryGivenDomainId() {
    ListFilter grouped = new ListFilter(Include.ALL).addQueryParam("incidentDomainId", "d1,d2");
    ListFilter flat = new ListFilter(Include.ALL).addQueryParam("incidentListDomainId", "d1,d2");

    String groupedCondition = grouped.getCondition();
    String flatCondition = flat.getCondition();

    assertTrue(groupedCondition.contains(".fromId IN (:incidentDomainId_0,:incidentDomainId_1)"));
    assertTrue(
        flatCondition.contains(".fromId IN (:incidentListDomainId_0,:incidentListDomainId_1)"));
    assertEquals("d2", grouped.getQueryParams().get("incidentDomainId_1"));
    assertFalse(groupedCondition.contains(".fromId = :incidentDomainId"));
  }

  // A domain-only caller reads an incident through its test case's table, so the table's own or
  // inherited domain decides. A caller with no domains may read only incidents in no domain.
  @Test
  void incidentAccessScopeFollowsTheTestedTablesDomain() {
    ListFilter noDomains =
        new ListFilter(Include.ALL).addQueryParam("incidentAccessDomainId", ListFilter.NULL_PARAM);
    ListFilter withDomains =
        new ListFilter(Include.ALL).addQueryParam("incidentAccessDomainId", "d1,d2");

    String noDomainsCondition = noDomains.getCondition();
    String withDomainsCondition = withDomains.getCondition();

    assertTrue(noDomainsCondition.contains("NOT EXISTS (SELECT 1 FROM table_entity da"));
    assertTrue(noDomainsCondition.contains("NOT EXISTS (SELECT 1 FROM dbservice_entity da"));
    assertFalse(noDomainsCondition.contains(":incidentAccessDomainId"));
    assertFalse(noDomains.getQueryParams().containsKey("incidentAccessDomainId_0"));
    assertTrue(
        withDomainsCondition.contains(
            ".fromId IN (:incidentAccessDomainId_0,:incidentAccessDomainId_1)"));
    assertEquals("d2", withDomains.getQueryParams().get("incidentAccessDomainId_1"));
    assertTrue(
        withDomainsCondition.contains("(" + noDomainsCondition.substring("WHERE ".length())),
        "a domain-only caller also reads incidents in no domain");
    assertFalse(
        withDomainsCondition.contains("toEntity = '" + Entity.TEST_CASE + "'"),
        "the authorizer never reads the test case's own domain");
  }
}
