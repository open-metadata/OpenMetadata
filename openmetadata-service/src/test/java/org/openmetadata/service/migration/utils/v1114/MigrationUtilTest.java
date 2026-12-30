package org.openmetadata.service.migration.utils.v1114;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.search.FieldValueBoost;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.BotRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.SearchSettingsMergeUtil;

class MigrationUtilTest {
  private static final String APPS_WITHOUT_BOT_POSTGRES =
      """
          SELECT a.id, a.json->>'name' as name
          FROM installed_apps a
          WHERE NOT EXISTS (
              SELECT 1 FROM entity_relationship er
              WHERE er.fromId = a.id
              AND er.toEntity = 'bot'
              AND er.relation = 0
          )
          """;

  private static final String FIND_BOT_BY_NAME_POSTGRES =
      """
          SELECT id FROM bot_entity
          WHERE json->>'name' = :botName
          """;

  private static final String INSERT_APP_BOT_RELATIONSHIP_POSTGRES =
      """
          INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)
          VALUES (:appId, :botId, 'application', 'bot', :relation)
          ON CONFLICT DO NOTHING
          """;

  private static final String CHECK_POLICY_EXISTS_POSTGRES =
      """
          SELECT COUNT(*) FROM policy_entity
          WHERE json->>'name' = :name
          """;

  private static final String CHECK_ROLE_EXISTS_POSTGRES =
      """
          SELECT COUNT(*) FROM role_entity
          WHERE json->>'name' = :name
          """;

  private static final String FIND_BOT_USER_POSTGRES =
      """
          SELECT id FROM user_entity
          WHERE json->>'name' = :name
          AND (json->>'isBot')::boolean = true
          """;

  private static final String FIND_BOT_USER_MYSQL =
      """
          SELECT id FROM user_entity
          WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) = :name
          AND JSON_EXTRACT(json, '$.isBot') = true
          """;

  private static final String CHECK_ROLE_EXISTS_MYSQL =
      """
          SELECT COUNT(*) FROM role_entity
          WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) = :name
          """;

  private static final String ANY_USER_ROLE_QUERY =
      """
        SELECT COUNT(*) as cnt FROM entity_relationship
        WHERE fromId = :userId
        AND fromEntity = 'user' AND toEntity = 'role' AND relation = :relation
        """;

  private static final String INSERT_USER_ROLE_POSTGRES =
      """
          INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)
          VALUES (:userId, :roleId, 'user', 'role', :relation)
          ON CONFLICT DO NOTHING
          """;

  private static final String INSERT_USER_ROLE_MYSQL =
      """
          INSERT IGNORE INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation)
          VALUES (:userId, :roleId, 'user', 'role', :relation)
          """;

  private static final List<String> SYSTEM_POLICIES =
      List.of(
          "OrganizationPolicy",
          "DataConsumerPolicy",
          "DataStewardPolicy",
          "TeamOnlyPolicy",
          "ApplicationBotPolicy",
          "AutoClassificationBotPolicy",
          "DefaultBotPolicy",
          "DomainOnlyAccessPolicy",
          "IngestionBotPolicy",
          "LineageBotPolicy",
          "ProfilerBotPolicy",
          "QualityBotPolicy",
          "ScimBotPolicy",
          "UsageBotPolicy");

  private static final List<String> SYSTEM_ROLES =
      List.of(
          "DataConsumer",
          "DataSteward",
          "ApplicationBotRole",
          "AutoClassificationBotRole",
          "DataQualityBotRole",
          "DefaultBotRole",
          "DomainOnlyAccessRole",
          "GovernanceBotRole",
          "IngestionBotRole",
          "LineageBotRole",
          "ProfilerBotRole",
          "QualityBotRole",
          "ScimBotRole",
          "UsageBotRole");

  @Test
  void updateSearchSettingsBoostConfigurationSavesMergedDefaults() {
    Settings storedSettings = new Settings();
    SearchSettings currentSettings = searchSettings(0.05);
    SearchSettings defaultSettings = searchSettings(1.0);

    try (MockedStatic<SearchSettingsMergeUtil> mergeUtil =
        mockStatic(SearchSettingsMergeUtil.class, CALLS_REAL_METHODS)) {
      mergeUtil
          .when(SearchSettingsMergeUtil::getSearchSettingsFromDatabase)
          .thenReturn(storedSettings);
      mergeUtil
          .when(() -> SearchSettingsMergeUtil.loadSearchSettings(storedSettings))
          .thenReturn(currentSettings);
      mergeUtil
          .when(SearchSettingsMergeUtil::loadSearchSettingsFromFile)
          .thenReturn(defaultSettings);
      mergeUtil
          .when(() -> SearchSettingsMergeUtil.saveSearchSettings(storedSettings, currentSettings))
          .thenAnswer(invocation -> null);

      MigrationUtil.updateSearchSettingsBoostConfiguration();

      mergeUtil.verify(
          () -> SearchSettingsMergeUtil.saveSearchSettings(storedSettings, currentSettings));
    }
  }

  @Test
  void updateSearchSettingsBoostConfigurationSkipsMissingOrUnchangedSettings() {
    SearchSettings currentSettings = searchSettings(0.05);
    SearchSettings defaultSettings = searchSettings(1.0);

    try (MockedStatic<SearchSettingsMergeUtil> mergeUtil =
        mockStatic(SearchSettingsMergeUtil.class, CALLS_REAL_METHODS)) {
      mergeUtil.when(SearchSettingsMergeUtil::getSearchSettingsFromDatabase).thenReturn(null);

      assertDoesNotThrow(MigrationUtil::updateSearchSettingsBoostConfiguration);
    }

    Settings storedSettings = new Settings();
    try (MockedStatic<SearchSettingsMergeUtil> mergeUtil =
        mockStatic(SearchSettingsMergeUtil.class, CALLS_REAL_METHODS)) {
      mergeUtil
          .when(SearchSettingsMergeUtil::getSearchSettingsFromDatabase)
          .thenReturn(storedSettings);
      mergeUtil
          .when(() -> SearchSettingsMergeUtil.loadSearchSettings(storedSettings))
          .thenReturn(currentSettings);
      mergeUtil
          .when(SearchSettingsMergeUtil::loadSearchSettingsFromFile)
          .thenReturn(defaultSettings);
      mergeUtil
          .when(() -> SearchSettingsMergeUtil.saveSearchSettings(storedSettings, currentSettings))
          .thenAnswer(invocation -> null);

      currentSettings.getGlobalSettings().getFieldValueBoosts().getFirst().setFactor(0.25);

      MigrationUtil.updateSearchSettingsBoostConfiguration();

      mergeUtil.verify(
          () -> SearchSettingsMergeUtil.saveSearchSettings(storedSettings, currentSettings),
          never());
    }
  }

  @Test
  void updateSearchSettingsBoostConfigurationPropagatesUnexpectedFailures() {
    try (MockedStatic<SearchSettingsMergeUtil> mergeUtil =
        mockStatic(SearchSettingsMergeUtil.class)) {
      mergeUtil
          .when(SearchSettingsMergeUtil::getSearchSettingsFromDatabase)
          .thenThrow(new IllegalStateException("settings repository unavailable"));

      RuntimeException exception =
          assertThrows(
              RuntimeException.class, MigrationUtil::updateSearchSettingsBoostConfiguration);
      assertEquals(
          "Failed to update search settings percentileRank factors", exception.getMessage());
    }
  }

  @Test
  void restoreBotRelationshipsIfMissingInsertsOnlyWhenMatchingBotsExist() {
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    when(handle.createQuery(APPS_WITHOUT_BOT_POSTGRES).mapToMap().list())
        .thenReturn(
            List.of(
                Map.of("id", "app-1", "name", "Profiler"),
                Map.of("id", "app-2", "name", "Missing")));
    when(handle
            .createQuery(FIND_BOT_BY_NAME_POSTGRES)
            .bind("botName", "ProfilerBot")
            .mapToMap()
            .list())
        .thenReturn(List.of(Map.of("id", "bot-1")));
    when(handle
            .createQuery(FIND_BOT_BY_NAME_POSTGRES)
            .bind("botName", "MissingBot")
            .mapToMap()
            .list())
        .thenReturn(List.of());

    MigrationUtil.restoreBotRelationshipsIfMissing(handle, ConnectionType.POSTGRES);

    verify(
            handle
                .createUpdate(INSERT_APP_BOT_RELATIONSHIP_POSTGRES)
                .bind("appId", "app-1")
                .bind("botId", "bot-1")
                .bind("relation", 0))
        .execute();
    verify(
            handle
                .createUpdate(INSERT_APP_BOT_RELATIONSHIP_POSTGRES)
                .bind("appId", "app-2")
                .bind("botId", "bot-1")
                .bind("relation", 0),
            never())
        .execute();
  }

  @Test
  void restoreBotUserRolesGivesBuiltInBotWithoutRoleItMappedRole() {
    Handle handle = botRoleHandle("ingestion-bot", "user-1", "IngestionBotRole", "role-1", 0);

    runRestoreBotUserRoles(handle, ConnectionType.POSTGRES, "ingestion-bot");

    verify(insertUserRole(handle, INSERT_USER_ROLE_POSTGRES, "user-1", "role-1")).execute();
  }

  @Test
  void restoreBotUserRolesGivesApplicationBotWithoutRoleApplicationBotRole() {
    Handle handle =
        botRoleHandle("searchindexingapplicationbot", "user-2", "ApplicationBotRole", "role-2", 0);

    runRestoreBotUserRoles(handle, ConnectionType.POSTGRES, "SearchIndexingApplicationBot");

    verify(insertUserRole(handle, INSERT_USER_ROLE_POSTGRES, "user-2", "role-2")).execute();
  }

  @Test
  void restoreBotUserRolesLeavesApplicationBotThatHoldsAnotherRole() {
    Handle handle =
        botRoleHandle("narrowedapplicationbot", "user-3", "ApplicationBotRole", "role-2", 1);

    runRestoreBotUserRoles(handle, ConnectionType.POSTGRES, "NarrowedApplicationBot");

    verify(insertUserRole(handle, INSERT_USER_ROLE_POSTGRES, "user-3", "role-2"), never())
        .execute();
  }

  @Test
  void restoreBotUserRolesLeavesBotThatAlreadyHoldsItsDefaultRole() {
    Handle handle = botRoleHandle("lineage-bot", "user-4", "LineageBotRole", "role-4", 1);

    runRestoreBotUserRoles(handle, ConnectionType.POSTGRES, "lineage-bot");

    verify(insertUserRole(handle, INSERT_USER_ROLE_POSTGRES, "user-4", "role-4"), never())
        .execute();
  }

  @Test
  void restoreBotUserRolesChecksAnyRoleWithHasRelationOnMysql() {
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    when(handle.createQuery(FIND_BOT_USER_MYSQL).bind("name", "profiler-bot").mapToMap().list())
        .thenReturn(List.of(Map.of("id", "user-5")));
    when(handle
            .createQuery(CHECK_ROLE_EXISTS_MYSQL.replace("COUNT(*)", "id"))
            .bind("name", "ProfilerBotRole")
            .mapToMap()
            .list())
        .thenReturn(List.of(Map.of("id", "role-5")));
    when(handle
            .createQuery(ANY_USER_ROLE_QUERY)
            .bind("userId", "user-5")
            .bind("relation", 10)
            .mapTo(Integer.class)
            .one())
        .thenReturn(0);

    runRestoreBotUserRoles(handle, ConnectionType.MYSQL, "profiler-bot");

    verify(insertUserRole(handle, INSERT_USER_ROLE_MYSQL, "user-5", "role-5")).execute();
  }

  @ParameterizedTest
  @EnumSource(ConnectionType.class)
  void restoreBotUserRolesLeavesBotWithAnyRoleOnEveryEngine(ConnectionType connectionType) {
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    boolean mysql = connectionType == ConnectionType.MYSQL;
    String findUser = mysql ? FIND_BOT_USER_MYSQL : FIND_BOT_USER_POSTGRES;
    String findRole = mysql ? CHECK_ROLE_EXISTS_MYSQL : CHECK_ROLE_EXISTS_POSTGRES;
    String insert = mysql ? INSERT_USER_ROLE_MYSQL : INSERT_USER_ROLE_POSTGRES;
    when(handle.createQuery(findUser).bind("name", "usage-bot").mapToMap().list())
        .thenReturn(List.of(Map.of("id", "user-6")));
    when(handle
            .createQuery(findRole.replace("COUNT(*)", "id"))
            .bind("name", "UsageBotRole")
            .mapToMap()
            .list())
        .thenReturn(List.of(Map.of("id", "role-6")));
    when(handle
            .createQuery(ANY_USER_ROLE_QUERY)
            .bind("userId", "user-6")
            .bind("relation", 10)
            .mapTo(Integer.class)
            .one())
        .thenReturn(1);

    runRestoreBotUserRoles(handle, connectionType, "usage-bot");

    verify(insertUserRole(handle, insert, "user-6", "role-6"), never()).execute();
  }

  private Handle botRoleHandle(
      String userName, String userId, String roleName, String roleId, int roleCount) {
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    when(handle.createQuery(FIND_BOT_USER_POSTGRES).bind("name", userName).mapToMap().list())
        .thenReturn(List.of(Map.of("id", userId)));
    when(handle
            .createQuery(CHECK_ROLE_EXISTS_POSTGRES.replace("COUNT(*)", "id"))
            .bind("name", roleName)
            .mapToMap()
            .list())
        .thenReturn(List.of(Map.of("id", roleId)));
    when(handle
            .createQuery(ANY_USER_ROLE_QUERY)
            .bind("userId", userId)
            .bind("relation", 10)
            .mapTo(Integer.class)
            .one())
        .thenReturn(roleCount);
    return handle;
  }

  private org.jdbi.v3.core.statement.Update insertUserRole(
      Handle handle, String insert, String userId, String roleId) {
    return handle
        .createUpdate(insert)
        .bind("userId", userId)
        .bind("roleId", roleId)
        .bind("relation", 10);
  }

  private void runRestoreBotUserRoles(
      Handle handle, ConnectionType connectionType, String botName) {
    BotRepository botRepository = mock(BotRepository.class);
    when(botRepository.listAll(any(), any(ListFilter.class)))
        .thenReturn(List.of(new Bot().withName(botName)));
    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.BOT)).thenReturn(botRepository);
      MigrationUtil.restoreBotUserRolesIfMissing(handle, connectionType);
    }
  }

  @Test
  void checkAndLogDataLossSymptomsHandlesCountsAndQueryFailuresGracefully() {
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    when(handle.createQuery("SELECT COUNT(*) FROM role_entity").mapTo(Integer.class).one())
        .thenReturn(0);
    when(handle.createQuery("SELECT COUNT(*) FROM policy_entity").mapTo(Integer.class).one())
        .thenReturn(0);
    when(handle.createQuery("SELECT COUNT(*) FROM installed_apps").mapTo(Integer.class).one())
        .thenReturn(2);
    when(handle.createQuery("SELECT COUNT(*) FROM bot_entity").mapTo(Integer.class).one())
        .thenReturn(0);

    assertDoesNotThrow(() -> MigrationUtil.checkAndLogDataLossSymptoms(handle));

    Handle brokenHandle = mock(Handle.class, RETURNS_DEEP_STUBS);
    when(brokenHandle.createQuery("SELECT COUNT(*) FROM role_entity").mapTo(Integer.class).one())
        .thenThrow(new IllegalStateException("count failed"));

    assertDoesNotThrow(() -> MigrationUtil.checkAndLogDataLossSymptoms(brokenHandle));
  }

  @Test
  void reseedRolesAndPoliciesIfMissingSeedsDefaultsOnceThresholdIsReached() throws Exception {
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    stubSystemCounts(handle, SYSTEM_POLICIES, CHECK_POLICY_EXISTS_POSTGRES, 0);
    stubSystemCounts(handle, SYSTEM_ROLES, CHECK_ROLE_EXISTS_POSTGRES, 0);

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.policies.Policy> policyRepository =
        mock(EntityRepository.class);
    @SuppressWarnings("unchecked")
    EntityRepository<Role> roleRepository = mock(EntityRepository.class);

    var policyA = new org.openmetadata.schema.entity.policies.Policy().withName("PolicyA");
    var policyB = new org.openmetadata.schema.entity.policies.Policy().withName("PolicyB");
    var roleA = new Role().withName("RoleA");
    var roleB = new Role().withName("RoleB");
    when(policyRepository.getEntitiesFromSeedData()).thenReturn(List.of(policyA, policyB));
    when(roleRepository.getEntitiesFromSeedData()).thenReturn(List.of(roleA, roleB));

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.POLICY)).thenReturn(policyRepository);
      entity.when(() -> Entity.getEntityRepository(Entity.ROLE)).thenReturn(roleRepository);

      MigrationUtil.reseedRolesAndPoliciesIfMissing(handle, ConnectionType.POSTGRES);

      verify(policyRepository).initializeEntity(policyA);
      verify(policyRepository).initializeEntity(policyB);
      verify(roleRepository).initializeEntity(roleA);
      verify(roleRepository).initializeEntity(roleB);
    }
  }

  @Test
  void reseedRolesAndPoliciesIfMissingSkipsWhenBelowThreshold() {
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    stubSystemCounts(handle, SYSTEM_POLICIES, CHECK_POLICY_EXISTS_POSTGRES, 1);
    stubSystemCounts(handle, SYSTEM_ROLES, CHECK_ROLE_EXISTS_POSTGRES, 1);
    when(handle
            .createQuery(CHECK_POLICY_EXISTS_POSTGRES)
            .bind("name", SYSTEM_POLICIES.getFirst())
            .mapTo(Integer.class)
            .one())
        .thenReturn(0);
    when(handle
            .createQuery(CHECK_ROLE_EXISTS_POSTGRES)
            .bind("name", SYSTEM_ROLES.getFirst())
            .mapTo(Integer.class)
            .one())
        .thenReturn(0);

    @SuppressWarnings("unchecked")
    EntityRepository<org.openmetadata.schema.entity.policies.Policy> policyRepository =
        mock(EntityRepository.class);
    @SuppressWarnings("unchecked")
    EntityRepository<Role> roleRepository = mock(EntityRepository.class);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(() -> Entity.getEntityRepository(Entity.POLICY)).thenReturn(policyRepository);
      entity.when(() -> Entity.getEntityRepository(Entity.ROLE)).thenReturn(roleRepository);

      MigrationUtil.reseedRolesAndPoliciesIfMissing(handle, ConnectionType.POSTGRES);

      verify(policyRepository, never()).initializeEntity(any());
      verify(roleRepository, never()).initializeEntity(any());
    }
  }

  private SearchSettings searchSettings(double factor) {
    FieldValueBoost boost =
        new FieldValueBoost()
            .withField("usageSummary.weeklyStats.percentileRank")
            .withFactor(factor);
    return new SearchSettings()
        .withGlobalSettings(new GlobalSettings().withFieldValueBoosts(List.of(boost)));
  }

  private void stubSystemCounts(Handle handle, List<String> names, String query, int count) {
    for (String name : names) {
      when(handle.createQuery(query).bind("name", name).mapTo(Integer.class).one())
          .thenReturn(count);
    }
  }
}
