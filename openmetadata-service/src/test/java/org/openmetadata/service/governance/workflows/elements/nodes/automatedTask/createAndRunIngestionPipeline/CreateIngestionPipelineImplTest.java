package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.createAndRunIngestionPipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.api.configuration.pipelineServiceClient.PipelineServiceClientConfiguration;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineServiceClientResponse;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.DashboardServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.DriveServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.FilterPattern;
import org.openmetadata.schema.metadataIngestion.MessagingServiceAutoClassificationPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.metadataIngestion.StorageServiceAutoClassificationPipeline;
import org.openmetadata.schema.security.client.OpenMetadataJWTClientConfig;
import org.openmetadata.schema.security.secrets.SecretsManagerProvider;
import org.openmetadata.schema.security.ssl.VerifySSL;
import org.openmetadata.schema.services.connections.drive.CustomDriveConnection;
import org.openmetadata.schema.services.connections.drive.GoogleDriveConnection;
import org.openmetadata.schema.services.connections.drive.SftpConnection;
import org.openmetadata.schema.services.connections.drive.SharePointConnection;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.type.DashboardConnection;
import org.openmetadata.schema.type.DriveConnection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MessagingConnection;
import org.openmetadata.schema.type.StorageConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.jdbi3.BotRepository;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.resources.services.ingestionpipelines.IngestionPipelineMapper;
import org.openmetadata.service.secrets.SecretsManager;
import org.openmetadata.service.secrets.SecretsManagerFactory;

/**
 * The create step only saves the agent; the run step deploys it. The connection it deploys is what
 * every scheduled run of the agent authenticates with, so these tests deploy the agent as the run
 * step does and assert on the token in the deployed connection. Each bot gets its own token: a
 * silent fallback to ingestion-bot would otherwise pass for the agent's own bot.
 */
class CreateIngestionPipelineImplTest {

  private static final String USAGE_BOT = "usage-bot";
  private static final String LINEAGE_BOT = "lineage-bot";
  private static final String PROFILER_BOT = "profiler-bot";
  private static final String AUTO_CLASSIFICATION_BOT = "autoClassification-bot";
  private static final List<String> BOTS =
      List.of(
          Entity.INGESTION_BOT_NAME, USAGE_BOT, LINEAGE_BOT, PROFILER_BOT, AUTO_CLASSIFICATION_BOT);

  private final IngestionPipelineRepository pipelineRepository =
      mock(IngestionPipelineRepository.class);
  private final OpenMetadataApplicationConfig appConfig = createApplicationConfig();
  private final DatabaseService service = createDatabaseService();
  private final Map<UUID, IngestionPipeline> saved = new HashMap<>();

  private MockedStatic<Entity> mockedEntity;
  private MockedStatic<SecretsManagerFactory> mockedSecretsManagerFactory;
  private CreateIngestionPipelineImpl createIngestionPipeline;

  @BeforeEach
  void setUp() {
    mockedEntity = mockStatic(Entity.class);
    stubBotLookups();
    stubServiceType(service, Entity.DATABASE_SERVICE);
    final SecretsManager secretsManager = passThroughSecretsManager();
    mockedSecretsManagerFactory = mockStatic(SecretsManagerFactory.class);
    mockedSecretsManagerFactory
        .when(SecretsManagerFactory::getSecretsManager)
        .thenReturn(secretsManager);
    stubPipelineRepository();
    createIngestionPipeline =
        new CreateIngestionPipelineImpl(new IngestionPipelineMapper(appConfig));
  }

  @AfterEach
  void tearDown() {
    mockedSecretsManagerFactory.close();
    mockedEntity.close();
  }

  static Stream<Arguments> agentTypesAndTheirBots() {
    return Stream.of(
        Arguments.of(PipelineType.USAGE, USAGE_BOT),
        Arguments.of(PipelineType.LINEAGE, LINEAGE_BOT),
        Arguments.of(PipelineType.PROFILER, PROFILER_BOT),
        Arguments.of(PipelineType.AUTO_CLASSIFICATION, AUTO_CLASSIFICATION_BOT),
        Arguments.of(PipelineType.METADATA, Entity.INGESTION_BOT_NAME));
  }

  @ParameterizedTest
  @MethodSource("agentTypesAndTheirBots")
  void newAgentIsDeployedAsTheBotOfItsType(
      final PipelineType pipelineType, final String expectedBot) {
    when(pipelineRepository.listAllByParentFqn(anyString())).thenReturn(List.of());

    Optional<UUID> agent = createIngestionPipeline.execute(service, pipelineType);

    verify(pipelineRepository, never()).deployIngestionPipeline(any(), any());
    assertEquals(tokenOf(expectedBot), connectionToken(deployed(agent)));
  }

  @Test
  void rerunningAutoPilotRedeploysAnExistingAgentAsItsOwnBot() {
    final IngestionPipeline existing =
        new IngestionPipeline()
            .withId(UUID.randomUUID())
            .withName("existing-agent")
            .withDisplayName("AutoClassification Agent")
            .withPipelineType(PipelineType.AUTO_CLASSIFICATION)
            .withSourceConfig(new SourceConfig().withConfig(Map.of("type", "AutoClassification")))
            .withOpenMetadataServerConnection(connectionFor(Entity.INGESTION_BOT_NAME));
    when(pipelineRepository.listAllByParentFqn(anyString()))
        .thenReturn(List.of(JsonUtils.pojoToJson(existing)));
    saved.put(existing.getId(), existing);

    Optional<UUID> agent =
        createIngestionPipeline.execute(service, PipelineType.AUTO_CLASSIFICATION);

    assertEquals(Optional.of(existing.getId()), agent);
    assertEquals(tokenOf(AUTO_CLASSIFICATION_BOT), connectionToken(deployed(agent)));
  }

  @Test
  void typeTheServiceDoesNotSupportGetsNoAgent() {
    final DatabaseService metadataOnly =
        new DatabaseService()
            .withId(UUID.randomUUID())
            .withName("metadata_only")
            .withConnection(
                new DatabaseConnection().withConfig(Map.of("supportsMetadataExtraction", true)));
    stubServiceType(metadataOnly, Entity.DATABASE_SERVICE);

    assertEquals(
        Optional.empty(), createIngestionPipeline.execute(metadataOnly, PipelineType.USAGE));

    verify(pipelineRepository, never()).create(any(), any());
  }

  @Test
  void messagingServiceGetsAnAutoClassificationAgentButNoProfilerAgent() {
    final MessagingService messaging =
        new MessagingService()
            .withId(UUID.randomUUID())
            .withName("kafka")
            .withConnection(
                new MessagingConnection()
                    .withConfig(
                        Map.of(
                            "supportsProfiler",
                            true,
                            "topicFilterPattern",
                            Map.of("includes", List.of("orders.*")))));
    stubServiceType(messaging, Entity.MESSAGING_SERVICE);
    when(pipelineRepository.listAllByParentFqn(anyString())).thenReturn(List.of());

    assertEquals(
        Optional.empty(), createIngestionPipeline.execute(messaging, PipelineType.PROFILER));

    final IngestionPipeline agent =
        deployed(createIngestionPipeline.execute(messaging, PipelineType.AUTO_CLASSIFICATION));
    assertEquals(tokenOf(AUTO_CLASSIFICATION_BOT), connectionToken(agent));
    final MessagingServiceAutoClassificationPipeline sourceConfig =
        assertInstanceOf(
            MessagingServiceAutoClassificationPipeline.class, agent.getSourceConfig().getConfig());
    assertEquals(List.of("orders.*"), sourceConfig.getTopicFilterPattern().getIncludes());
  }

  @Test
  void storageServiceGetsAnAutoClassificationAgentAndRejectsOtherTypes() {
    final StorageService storage =
        new StorageService()
            .withId(UUID.randomUUID())
            .withName("s3")
            .withConnection(
                new StorageConnection()
                    .withConfig(
                        Map.of("supportsProfiler", true, "supportsLineageExtraction", true)));
    stubServiceType(storage, Entity.STORAGE_SERVICE);
    when(pipelineRepository.listAllByParentFqn(anyString())).thenReturn(List.of());

    final Optional<UUID> agent =
        createIngestionPipeline.execute(storage, PipelineType.AUTO_CLASSIFICATION);

    assertInstanceOf(
        StorageServiceAutoClassificationPipeline.class, saved(agent).getSourceConfig().getConfig());
    assertThrows(
        IllegalArgumentException.class,
        () -> createIngestionPipeline.execute(storage, PipelineType.LINEAGE));
  }

  @Test
  void otherServicesGetOnlyAMetadataAgent() {
    final DashboardService dashboard =
        new DashboardService()
            .withId(UUID.randomUUID())
            .withName("looker")
            .withConnection(
                new DashboardConnection()
                    .withConfig(
                        Map.of(
                            "supportsMetadataExtraction", true, "supportsUsageExtraction", true)));
    stubServiceType(dashboard, Entity.DASHBOARD_SERVICE);
    when(pipelineRepository.listAllByParentFqn(anyString())).thenReturn(List.of());

    final IngestionPipeline metadata =
        saved(createIngestionPipeline.execute(dashboard, PipelineType.METADATA));
    final IngestionPipeline usage =
        saved(createIngestionPipeline.execute(dashboard, PipelineType.USAGE));

    assertInstanceOf(
        DashboardServiceMetadataPipeline.class, metadata.getSourceConfig().getConfig());
    assertNull(usage.getSourceConfig().getConfig());
  }

  @Test
  void driveMetadataAgentPreservesAllDefaultFilters() {
    final DriveService drive =
        createDriveService(
            new GoogleDriveConnection()
                .withDirectoryFilterPattern(
                    new FilterPattern().withIncludes(List.of("my_directory")))
                .withFileFilterPattern(new FilterPattern().withExcludes(List.of("excluded_file")))
                .withSpreadsheetFilterPattern(
                    new FilterPattern().withIncludes(List.of("my_spreadsheet")))
                .withWorksheetFilterPattern(
                    new FilterPattern().withExcludes(List.of("excluded_worksheet"))));

    final IngestionPipeline agent =
        deployed(createIngestionPipeline.execute(drive, PipelineType.METADATA));
    final DriveServiceMetadataPipeline sourceConfig =
        assertInstanceOf(DriveServiceMetadataPipeline.class, agent.getSourceConfig().getConfig());
    assertEquals(List.of("my_directory"), sourceConfig.getDirectoryFilterPattern().getIncludes());
    assertEquals(List.of("excluded_file"), sourceConfig.getFileFilterPattern().getExcludes());
    assertEquals(
        List.of("my_spreadsheet"), sourceConfig.getSpreadsheetFilterPattern().getIncludes());
    assertEquals(
        List.of("excluded_worksheet"), sourceConfig.getWorksheetFilterPattern().getExcludes());
    assertEquals(tokenOf(Entity.INGESTION_BOT_NAME), connectionToken(agent));
  }

  @Test
  void sftpMetadataAgentPreservesDirectoryAndFileFilters() {
    final DriveService drive =
        createDriveService(
            new SftpConnection()
                .withDirectoryFilterPattern(
                    new FilterPattern().withIncludes(List.of("my_directory")))
                .withFileFilterPattern(new FilterPattern().withExcludes(List.of("excluded_file"))));

    final IngestionPipeline agent =
        saved(createIngestionPipeline.execute(drive, PipelineType.METADATA));

    final DriveServiceMetadataPipeline sourceConfig =
        assertInstanceOf(DriveServiceMetadataPipeline.class, agent.getSourceConfig().getConfig());
    assertEquals(List.of("my_directory"), sourceConfig.getDirectoryFilterPattern().getIncludes());
    assertEquals(List.of("excluded_file"), sourceConfig.getFileFilterPattern().getExcludes());
    assertNull(sourceConfig.getSpreadsheetFilterPattern());
    assertNull(sourceConfig.getWorksheetFilterPattern());
  }

  static Stream<Object> driveConnections() {
    return Stream.of(
        new GoogleDriveConnection(),
        new SharePointConnection(),
        new SftpConnection(),
        new CustomDriveConnection());
  }

  @ParameterizedTest
  @MethodSource("driveConnections")
  void driveMetadataAgentCanBeCreatedWithoutDefaultFilters(final Object connection) {
    final DriveService drive = createDriveService(connection);

    final IngestionPipeline agent =
        saved(createIngestionPipeline.execute(drive, PipelineType.METADATA));

    final DriveServiceMetadataPipeline sourceConfig =
        assertInstanceOf(DriveServiceMetadataPipeline.class, agent.getSourceConfig().getConfig());
    assertNull(sourceConfig.getDirectoryFilterPattern());
    assertNull(sourceConfig.getFileFilterPattern());
    assertNull(sourceConfig.getSpreadsheetFilterPattern());
    assertNull(sourceConfig.getWorksheetFilterPattern());
  }

  private DriveService createDriveService(final Object connection) {
    final DriveService drive =
        new DriveService()
            .withId(UUID.randomUUID())
            .withName("my_drive")
            .withFullyQualifiedName("my_drive")
            .withConnection(new DriveConnection().withConfig(connection));
    stubServiceType(drive, Entity.DRIVE_SERVICE);
    when(pipelineRepository.listAllByParentFqn(anyString())).thenReturn(List.of());
    return drive;
  }

  // OpenMetadataConnectionBuilder resolves each bot and its user through Entity; every bot gets a
  // token of its own, so a silent fallback to ingestion-bot fails the assertion.
  private void stubBotLookups() {
    final BotRepository botRepository = mock(BotRepository.class);
    final UserRepository userRepository = mock(UserRepository.class);
    for (final String bot : BOTS) {
      when(botRepository.getByName(isNull(), eq(bot), any())).thenReturn(botWithUser(bot));
      when(userRepository.getByName(isNull(), eq(bot), any())).thenReturn(jwtBotUser(bot));
    }
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.BOT)).thenReturn(botRepository);
    mockedEntity.when(() -> Entity.getEntityRepository(Entity.USER)).thenReturn(userRepository);
  }

  private void stubPipelineRepository() {
    mockedEntity
        .when(() -> Entity.getEntityRepository(Entity.INGESTION_PIPELINE))
        .thenReturn(pipelineRepository);
    when(pipelineRepository.getOpenMetadataApplicationConfig()).thenReturn(appConfig);
    when(pipelineRepository.create(isNull(), any(IngestionPipeline.class)))
        .thenAnswer(
            invocation -> {
              final IngestionPipeline created = invocation.getArgument(1);
              saved.put(created.getId(), created);
              return created;
            });
    when(pipelineRepository.get(isNull(), any(UUID.class), any()))
        .thenAnswer(invocation -> saved.get(invocation.<UUID>getArgument(1)));
    when(pipelineRepository.deployIngestionPipeline(any(), any()))
        .thenReturn(new PipelineServiceClientResponse().withCode(200));
  }

  private static SecretsManager passThroughSecretsManager() {
    final SecretsManager secretsManager = mock(SecretsManager.class);
    when(secretsManager.getSecretsManagerProvider()).thenReturn(SecretsManagerProvider.IN_MEMORY);
    when(secretsManager.encryptOpenMetadataConnection(any(), eq(false)))
        .thenAnswer(invocation -> invocation.getArgument(0));
    return secretsManager;
  }

  private void stubServiceType(
      final ServiceEntityInterface serviceEntity, final String entityType) {
    mockedEntity.when(() -> Entity.getEntityTypeFromObject(serviceEntity)).thenReturn(entityType);
  }

  private IngestionPipeline saved(final Optional<UUID> agent) {
    return saved.get(agent.orElseThrow());
  }

  /** The agent as the run step deploys it. */
  private IngestionPipeline deployed(final Optional<UUID> agent) {
    new RunIngestionPipelineImpl(mock(PipelineServiceClientInterface.class), pipelineRepository)
        .deploy(agent.orElseThrow());
    final ArgumentCaptor<IngestionPipeline> deployed =
        ArgumentCaptor.forClass(IngestionPipeline.class);
    verify(pipelineRepository).deployIngestionPipeline(deployed.capture(), any());
    return deployed.getValue();
  }

  private static String connectionToken(final IngestionPipeline pipeline) {
    return pipeline.getOpenMetadataServerConnection().getSecurityConfig().getJwtToken();
  }

  private static String tokenOf(final String bot) {
    return "%s-token".formatted(bot);
  }

  private static OpenMetadataConnection connectionFor(final String bot) {
    return new OpenMetadataConnection()
        .withSecurityConfig(new OpenMetadataJWTClientConfig().withJwtToken(tokenOf(bot)));
  }

  private static Bot botWithUser(final String bot) {
    return new Bot().withName(bot).withBotUser(new EntityReference().withFullyQualifiedName(bot));
  }

  private static User jwtBotUser(final String bot) {
    return new User()
        .withName(bot)
        .withFullyQualifiedName(bot)
        .withAuthenticationMechanism(
            new AuthenticationMechanism()
                .withAuthType(AuthenticationMechanism.AuthType.JWT)
                .withConfig(new JWTAuthMechanism().withJWTToken(tokenOf(bot))));
  }

  private static DatabaseService createDatabaseService() {
    return new DatabaseService()
        .withId(UUID.randomUUID())
        .withName("autopilot_service")
        .withFullyQualifiedName("autopilot_service")
        .withConnection(
            new DatabaseConnection()
                .withConfig(
                    Map.of(
                        "supportsMetadataExtraction", true,
                        "supportsUsageExtraction", true,
                        "supportsLineageExtraction", true,
                        "supportsProfiler", true)));
  }

  private static OpenMetadataApplicationConfig createApplicationConfig() {
    final PipelineServiceClientConfiguration pipelineConfig =
        new PipelineServiceClientConfiguration();
    pipelineConfig.setMetadataApiEndpoint("http://localhost:8585/api");
    pipelineConfig.setVerifySSL(VerifySSL.NO_SSL);
    final OpenMetadataApplicationConfig config = new OpenMetadataApplicationConfig();
    config.setPipelineServiceClientConfiguration(pipelineConfig);
    return config;
  }
}
