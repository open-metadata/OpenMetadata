package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.runApp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.RUN_POLL_INTERVAL;
import static org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.STARTED_AT_VARIABLE;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.entity.app.AppExtension.ExtensionType;
import org.openmetadata.schema.entity.app.AppRunRecord;
import org.openmetadata.schema.entity.app.AppType;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.DataInsightsAppConfig;
import org.openmetadata.schema.entity.applications.configuration.internal.ModuleConfiguration;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.ApplicationHandler;
import org.openmetadata.service.apps.scheduler.AppAlreadyRunningException;
import org.openmetadata.service.governance.workflows.WorkflowVariableHandler;
import org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.RunWait.Pass;
import org.openmetadata.service.jdbi3.AppRepository;
import org.openmetadata.service.resources.feeds.MessageParser;

/** One pass of the node over Data Insights, an internal app: start it, or read how its run went. */
class RunAppImplTest {
  private static final Pass WAIT = new Pass.Wait(RUN_POLL_INTERVAL);
  private static final Pass SUCCEEDED = new Pass.Done(true);
  private static final Pass FAILED = new Pass.Done(false);
  private static final String APP_NAME = "DataInsightsApplication";
  private static final long TIMEOUT_MILLIS = 60_000;
  private static final MessageParser.EntityLink SERVICE =
      new MessageParser.EntityLink(Entity.DATABASE_SERVICE, "warehouse");

  private final AppRepository repository = mock(AppRepository.class);
  private final ApplicationHandler handler = mock(ApplicationHandler.class);
  private final WorkflowVariableHandler variables = mock(WorkflowVariableHandler.class);
  private final Map<String, Object> nodeVariables = new HashMap<>();
  private final App app =
      new App()
          .withName(APP_NAME)
          .withAppType(AppType.Internal)
          .withAppConfiguration(
              new DataInsightsAppConfig()
                  .withModuleConfiguration(
                      new ModuleConfiguration()
                          .withDataAssets(new DataAssetsConfig().withRetention(7))));
  private MockedStatic<Entity> entity;
  private MockedStatic<ApplicationHandler> applicationHandler;

  @BeforeEach
  void setUp() {
    entity = mockStatic(Entity.class);
    entity.when(() -> Entity.getEntityRepository(Entity.APPLICATION)).thenReturn(repository);
    entity
        .when(() -> Entity.getEntity(eq(SERVICE), anyString(), any()))
        .thenReturn(new DatabaseService().withName("warehouse"));
    applicationHandler = mockStatic(ApplicationHandler.class);
    applicationHandler.when(ApplicationHandler::getInstance).thenReturn(handler);
    when(repository.getByName(any(), eq(APP_NAME), any())).thenReturn(app);
    when(variables.getNodeRunVariable(anyString()))
        .thenAnswer(read -> nodeVariables.get(read.getArgument(0)));
    doAnswer(write -> nodeVariables.put(write.getArgument(0), write.getArgument(1)))
        .when(variables)
        .setNodeRunVariable(anyString(), any());
  }

  @AfterEach
  void tearDown() {
    applicationHandler.close();
    entity.close();
  }

  @Test
  void anAppThisNodeDoesNotRunEndsTheNodeWithSuccessWithoutWaiting() {
    String otherApp = "SearchIndexingApplication";
    when(repository.getByName(any(), eq(otherApp), any()))
        .thenReturn(new App().withName(otherApp).withAppType(AppType.Internal));

    assertEquals(
        SUCCEEDED, new RunAppImpl(null).step(variables, otherApp, true, TIMEOUT_MILLIS, SERVICE));
  }

  @Test
  void anAppStillRunningForSomeoneElseIsStartedOnALaterPassInsteadOfFailingTheNode() {
    doThrow(new AppAlreadyRunningException())
        .doNothing()
        .when(handler)
        .triggerApplicationOnDemand(any(), any(), any(), any(), any());

    assertEquals(WAIT, pass());
    assertEquals(null, nodeVariables.get(STARTED_AT_VARIABLE));
    assertEquals(WAIT, pass());
    assertEquals(Long.class, nodeVariables.get(STARTED_AT_VARIABLE).getClass());
  }

  @Test
  void aRunThatEndedWellIsASuccess() {
    givenTheLatestRun(appRun(AppRunRecord.Status.SUCCESS));
    assertEquals(SUCCEEDED, passAfterTheStart());

    givenTheLatestRun(appRun(AppRunRecord.Status.COMPLETED));
    assertEquals(SUCCEEDED, passAfterTheStart());
  }

  @Test
  void aRunThatFailedIsAFailure() {
    givenTheLatestRun(appRun(AppRunRecord.Status.FAILED));

    assertEquals(FAILED, passAfterTheStart());
  }

  @Test
  void aRunWithNoExecutionTimeOrNoRecordYetIsStillGoing() {
    givenTheLatestRun(new AppRunRecord().withStatus(AppRunRecord.Status.RUNNING));
    assertEquals(WAIT, passAfterTheStart());

    givenNoRun();
    assertEquals(WAIT, passAfterTheStart());
  }

  /**
   * The app runs once at a time, so the run this node started is the first one recorded since it
   * started it: a later run another node started once it ended is never read as this node's.
   */
  @Test
  void aCheckReadsTheFirstRunSinceTheNodeStartedItsRun() {
    givenTheLatestRun(appRun(AppRunRecord.Status.SUCCESS));
    long startedAt = System.currentTimeMillis();
    nodeVariables.put(STARTED_AT_VARIABLE, startedAt);

    assertEquals(SUCCEEDED, pass());
    verify(repository)
        .listAppExtensionInWindowByName(
            app, startedAt, Long.MAX_VALUE, 1, 0, AppRunRecord.class, ExtensionType.STATUS);
  }

  @Test
  void aFailedRunReadFailsThePass() {
    when(repository.listAppExtensionInWindowByName(
            any(), anyLong(), anyLong(), anyInt(), anyInt(), eq(AppRunRecord.class), any()))
        .thenThrow(new IllegalStateException("connection lost"));

    assertThrows(IllegalStateException.class, this::passAfterTheStart);
  }

  private void givenTheLatestRun(AppRunRecord appRunRecord) {
    givenRuns(List.of(appRunRecord));
  }

  private void givenNoRun() {
    givenRuns(List.of());
  }

  private void givenRuns(List<AppRunRecord> runs) {
    when(repository.listAppExtensionInWindowByName(
            any(), anyLong(), anyLong(), anyInt(), anyInt(), eq(AppRunRecord.class), any()))
        .thenReturn(runs);
  }

  private Pass passAfterTheStart() {
    nodeVariables.put(STARTED_AT_VARIABLE, System.currentTimeMillis());
    return pass();
  }

  private Pass pass() {
    return new RunAppImpl(null).step(variables, APP_NAME, true, TIMEOUT_MILLIS, SERVICE);
  }

  private static AppRunRecord appRun(AppRunRecord.Status status) {
    return new AppRunRecord().withStatus(status).withExecutionTime(1L);
  }
}
