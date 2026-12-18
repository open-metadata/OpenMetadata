/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.migration.v210;

import static org.mockito.Answers.RETURNS_DEEP_STUBS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EventSubscriptionDAOs.EventSubscriptionDAO;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.api.MigrationProcessImpl;
import org.openmetadata.service.migration.utils.DataMigrationStep;
import org.openmetadata.service.migration.utils.MigrationFile;
import org.openmetadata.service.migration.utils.v208.DataProductDomainContainmentRepair;
import org.openmetadata.service.migration.utils.v208.EntityExtensionCollationAlignment;
import org.openmetadata.service.migration.utils.v208.McpGrantUserNameIndexes;
import org.openmetadata.service.migration.utils.v210.AlertBacklogMigration;
import org.openmetadata.service.migration.utils.v210.AuthenticationSecretsEncryptionMigration;
import org.openmetadata.service.migration.utils.v210.ConsumerIdMigration;
import org.openmetadata.service.migration.utils.v210.ContextFileFqnRepair;
import org.openmetadata.service.migration.utils.v210.ConversationMigration;
import org.openmetadata.service.migration.utils.v210.ConversationReferenceMigration;
import org.openmetadata.service.migration.utils.v210.CustomPropertyReferenceMigration;
import org.openmetadata.service.migration.utils.v210.DataContractEntityReferenceMigration;
import org.openmetadata.service.migration.utils.v210.DeltaLakeRetirementMigration;
import org.openmetadata.service.migration.utils.v210.DestinationIdMigration;
import org.openmetadata.service.migration.utils.v210.GlossaryAutomationReviewMigration;
import org.openmetadata.service.migration.utils.v210.HealthyDataAssetsChartMigration;
import org.openmetadata.service.migration.utils.v210.IncidentWorkflowTransitionMigration;
import org.openmetadata.service.migration.utils.v210.IngestionPipelineMigrationUtil;
import org.openmetadata.service.migration.utils.v210.LineageEdgePipelineCleanupMigration;
import org.openmetadata.service.migration.utils.v210.McpConsentColumns;
import org.openmetadata.service.migration.utils.v210.MigrationUtil;
import org.openmetadata.service.migration.utils.v210.MlFeatureTagBackfill;
import org.openmetadata.service.migration.utils.v210.ODCSCustomPropertiesMigration;
import org.openmetadata.service.migration.utils.v210.OntologyConceptBindingMigration;
import org.openmetadata.service.migration.utils.v210.OntologyMigration;
import org.openmetadata.service.migration.utils.v210.OntologyRolesMigration;
import org.openmetadata.service.migration.utils.v210.SearchTermBoostRepair;
import org.openmetadata.service.migration.utils.v210.ServiceLineagePipelineHopRepairMigration;
import org.openmetadata.service.migration.utils.v210.WebhookSecretsMigration;

class IngestionPipelineMigrationEntryPointTest {

  @ParameterizedTest(name = "{0}")
  @MethodSource("migrationEntryPoints")
  void runDataMigrationRunsSharedSettingsRepairs(
      String database, Function<MigrationFile, MigrationProcessImpl> createMigration)
      throws Exception {
    MigrationProcessImpl migration = createMigration.apply(mock(MigrationFile.class));
    CollectionDAO collectionDAO = mock(CollectionDAO.class);
    EventSubscriptionDAO eventSubscriptionDAO = mock(EventSubscriptionDAO.class);
    when(collectionDAO.eventSubscriptionDAO()).thenReturn(eventSubscriptionDAO);
    when(eventSubscriptionDAO.listAllEventsSubscriptions()).thenReturn(List.of());
    Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    when(handle.createQuery(anyString()).mapTo(String.class).list()).thenReturn(List.of());
    setField(migration, "handle", handle);
    setField(migration, "collectionDAO", collectionDAO);
    MigrationDAO migrationDAO = mock(MigrationDAO.class);
    setField(migration, "migrationDAO", migrationDAO);

    try (MockedStatic<ConversationMigration> conversationMigration =
            mockStatic(ConversationMigration.class);
        MockedStatic<ConversationReferenceMigration> conversationReferenceMigration =
            mockStatic(ConversationReferenceMigration.class);
        MockedStatic<MigrationUtil> migrationUtil = mockStatic(MigrationUtil.class);
        MockedStatic<OntologyMigration> ontologyMigration = mockStatic(OntologyMigration.class);
        MockedStatic<OntologyConceptBindingMigration> bindingMigration =
            mockStatic(OntologyConceptBindingMigration.class);
        MockedStatic<DataContractEntityReferenceMigration> dataContractMigration =
            mockStatic(DataContractEntityReferenceMigration.class);
        MockedStatic<ODCSCustomPropertiesMigration> odcsCustomPropertiesMigration =
            mockStatic(ODCSCustomPropertiesMigration.class);
        MockedStatic<CustomPropertyReferenceMigration> referenceMigration =
            mockStatic(CustomPropertyReferenceMigration.class);
        MockedStatic<IngestionPipelineMigrationUtil> ingestionPipelineMigration =
            mockStatic(IngestionPipelineMigrationUtil.class);
        MockedStatic<MlFeatureTagBackfill> mlFeatureTagBackfill =
            mockStatic(MlFeatureTagBackfill.class);
        MockedStatic<SearchTermBoostRepair> searchTermBoostRepair =
            mockStatic(SearchTermBoostRepair.class);
        MockedStatic<AlertBacklogMigration> alertBacklogMigration =
            mockStatic(AlertBacklogMigration.class);
        MockedStatic<AuthenticationSecretsEncryptionMigration> authenticationSecretsMigration =
            mockStatic(AuthenticationSecretsEncryptionMigration.class);
        MockedStatic<HealthyDataAssetsChartMigration> healthyDataAssetsChartMigration =
            mockStatic(HealthyDataAssetsChartMigration.class);
        MockedStatic<ConsumerIdMigration> consumerIdMigration =
            mockStatic(ConsumerIdMigration.class);
        MockedStatic<OntologyRolesMigration> ontologyRoles =
            mockStatic(OntologyRolesMigration.class);
        MockedStatic<DestinationIdMigration> destinationIdMigration =
            mockStatic(DestinationIdMigration.class);
        MockedStatic<WebhookSecretsMigration> webhookSecretsMigration =
            mockStatic(WebhookSecretsMigration.class);
        MockedStatic<DeltaLakeRetirementMigration> deltaLakeRetirement =
            mockStatic(DeltaLakeRetirementMigration.class);
        MockedStatic<GlossaryAutomationReviewMigration> glossaryAutomationReview =
            mockStatic(GlossaryAutomationReviewMigration.class);
        MockedStatic<IncidentWorkflowTransitionMigration> incidentWorkflowMigration =
            mockStatic(IncidentWorkflowTransitionMigration.class);
        MockedStatic<LineageEdgePipelineCleanupMigration> lineageEdgeCleanup =
            mockStatic(LineageEdgePipelineCleanupMigration.class);
        MockedStatic<ServiceLineagePipelineHopRepairMigration> serviceLineageHopRepair =
            mockStatic(ServiceLineagePipelineHopRepairMigration.class);
        MockedStatic<WorkflowHandler> workflowHandler = mockStatic(WorkflowHandler.class);
        MockedStatic<McpGrantUserNameIndexes> grantUserNameIndexes =
            mockStatic(McpGrantUserNameIndexes.class);
        MockedStatic<McpConsentColumns> consentColumns = mockStatic(McpConsentColumns.class);
        MockedStatic<DataProductDomainContainmentRepair> containmentRepair =
            mockStatic(DataProductDomainContainmentRepair.class);
        MockedStatic<EntityExtensionCollationAlignment> collationAlignment =
            mockStatic(EntityExtensionCollationAlignment.class);
        MockedStatic<ContextFileFqnRepair> contextFileFqnRepair =
            mockStatic(ContextFileFqnRepair.class);
        // v206 and v210 each have a MigrationUtil; the v210 one is imported above.
        MockedStatic<org.openmetadata.service.migration.utils.v206.MigrationUtil>
            v206MigrationUtil =
                mockStatic(org.openmetadata.service.migration.utils.v206.MigrationUtil.class)) {
      migration.runDataMigration();

      ConnectionType connectionType =
          "MySQL".equals(database) ? ConnectionType.MYSQL : ConnectionType.POSTGRES;
      // The conversation cutover runs through runOnce so a re-run (triggered by a code fingerprint
      // change or migrate --force) does not resurrect conversations, replies and mentions deleted
      // through the V2 API after the first run.
      conversationMigration.verify(() -> ConversationMigration.migrate(handle, connectionType));
      verify(migrationDAO)
          .upsertServerMigrationSQL(
              migration.getVersion(),
              "-- data migration step " + ConversationMigration.STEP_NAME,
              DataMigrationStep.markerFor(migration.getVersion(), ConversationMigration.STEP_NAME));

      deltaLakeRetirement.verify(
          () -> DeltaLakeRetirementMigration.retireDeltaLakeServices(any(), any(), any()));
      ingestionPipelineMigration.verify(
          () -> IngestionPipelineMigrationUtil.backfillSourceConfigTypes(collectionDAO));
      searchTermBoostRepair.verify(SearchTermBoostRepair::repairTermBoostSettings);
      referenceMigration.verify(
          () -> CustomPropertyReferenceMigration.migrate(handle, collectionDAO, connectionType));
      bindingMigration.verify(
          () -> OntologyConceptBindingMigration.copyConceptBindingsToRows(handle, connectionType));
      authenticationSecretsMigration.verify(
          () ->
              AuthenticationSecretsEncryptionMigration.encryptAuthenticationSecrets(collectionDAO));
      healthyDataAssetsChartMigration.verify(
          HealthyDataAssetsChartMigration::repairHealthyDataAssetsCharts);
      // 2.1.0 databases skip 2.0.8's data migration, so 2.1.0 repairs containment too.
      containmentRepair.verify(
          () -> DataProductDomainContainmentRepair.repairAll(handle, collectionDAO));
      // A value a 2.1 pre-release bound to its destination opens for the destination's id, so ids
      // are settled before the secrets are encrypted.
      InOrder idsThenSecrets = inOrder(DestinationIdMigration.class, WebhookSecretsMigration.class);
      idsThenSecrets.verify(
          destinationIdMigration,
          () -> DestinationIdMigration.giveEveryDestinationItsOwnId(collectionDAO));
      idsThenSecrets.verify(
          webhookSecretsMigration,
          () ->
              WebhookSecretsMigration.encryptProfileWebhookSecrets(
                  handle, migration.getVersion(), connectionType));
      idsThenSecrets.verify(
          webhookSecretsMigration,
          () ->
              WebhookSecretsMigration.encryptAlertDestinationSecrets(
                  handle, migration.getVersion(), connectionType));
      // 2.1.0 databases skip 2.0.6's data migration, so 2.1.0 must apply the alert step too.
      v206MigrationUtil.verify(
          () ->
              org.openmetadata.service.migration.utils.v206.MigrationUtil
                  .addContractAndStatusToActivityFeedAlert(handle));
      if (connectionType == ConnectionType.MYSQL) {
        consentColumns.verify(() -> McpConsentColumns.addOnMySql(handle));
        grantUserNameIndexes.verify(() -> McpGrantUserNameIndexes.addOnMySql(handle));
        // A database that recorded 2.0.8 before this step existed does not run it there.
        collationAlignment.verify(() -> EntityExtensionCollationAlignment.alignOnMySql(handle));
      }
      // `migrate` runs before Flowable starts, so the step that deploys a workflow starts it.
      workflowHandler.verify(() -> WorkflowHandler.initialize(any(), eq(true)), times(2));
      InOrder initializedBeforeIncidentMigration =
          inOrder(WorkflowHandler.class, IncidentWorkflowTransitionMigration.class);
      initializedBeforeIncidentMigration.verify(
          workflowHandler, () -> WorkflowHandler.initialize(any(), eq(true)), times(2));
      initializedBeforeIncidentMigration.verify(
          incidentWorkflowMigration,
          IncidentWorkflowTransitionMigration::addAssignedStatusTransitions);
      glossaryAutomationReview.verify(
          GlossaryAutomationReviewMigration::sendAutomationProposalsToPeople);
      lineageEdgeCleanup.verify(
          () ->
              LineageEdgePipelineCleanupMigration.clearNonPipelineEdgePipelines(
                  handle, connectionType));
      serviceLineageHopRepair.verify(
          () ->
              ServiceLineagePipelineHopRepairMigration.repairPipelineServiceHopRefcounts(
                  collectionDAO));
      // Released versions stored misnamed Context Center files, so both engines repair them.
      contextFileFqnRepair.verify(() -> ContextFileFqnRepair.repairAll(handle, connectionType));
    }
  }

  private static Stream<Arguments> migrationEntryPoints() {
    return Stream.of(
        Arguments.of(
            "MySQL",
            (Function<MigrationFile, MigrationProcessImpl>)
                org.openmetadata.service.migration.mysql.v210.Migration::new),
        Arguments.of(
            "PostgreSQL",
            (Function<MigrationFile, MigrationProcessImpl>)
                org.openmetadata.service.migration.postgres.v210.Migration::new));
  }

  private static void setField(MigrationProcessImpl migration, String fieldName, Object value)
      throws ReflectiveOperationException {
    Field field = MigrationProcessImpl.class.getDeclaredField(fieldName);
    field.setAccessible(true);
    field.set(migration, value);
  }
}
