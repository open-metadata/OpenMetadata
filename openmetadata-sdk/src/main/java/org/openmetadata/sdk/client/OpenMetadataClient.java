package org.openmetadata.sdk.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.OpenMetadataHttpClient;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.ai.AIApplicationService;
import org.openmetadata.sdk.services.ai.AISkillService;
import org.openmetadata.sdk.services.ai.LLMModelService;
import org.openmetadata.sdk.services.ai.McpServerService;
import org.openmetadata.sdk.services.ai.PromptTemplateService;
import org.openmetadata.sdk.services.apiservice.APICollectionService;
import org.openmetadata.sdk.services.apiservice.APIEndpointService;
import org.openmetadata.sdk.services.automations.WorkflowService;
import org.openmetadata.sdk.services.bots.BotService;
import org.openmetadata.sdk.services.bulk.BulkAPI;
import org.openmetadata.sdk.services.classification.ClassificationService;
import org.openmetadata.sdk.services.classification.TagService;
import org.openmetadata.sdk.services.dataassets.ChartService;
import org.openmetadata.sdk.services.dataassets.DashboardDataModelService;
import org.openmetadata.sdk.services.dataassets.DashboardService;
import org.openmetadata.sdk.services.dataassets.MetricService;
import org.openmetadata.sdk.services.dataassets.MlModelService;
import org.openmetadata.sdk.services.dataassets.PipelineService;
import org.openmetadata.sdk.services.dataassets.QueryService;
import org.openmetadata.sdk.services.dataassets.ReportService;
import org.openmetadata.sdk.services.dataassets.SearchIndexService;
import org.openmetadata.sdk.services.dataassets.TableService;
import org.openmetadata.sdk.services.dataassets.TopicService;
import org.openmetadata.sdk.services.databases.DatabaseSchemaService;
import org.openmetadata.sdk.services.databases.DatabaseService;
import org.openmetadata.sdk.services.databases.StoredProcedureService;
import org.openmetadata.sdk.services.datacontracts.DataContractService;
import org.openmetadata.sdk.services.domains.DataProductService;
import org.openmetadata.sdk.services.domains.DomainService;
import org.openmetadata.sdk.services.drives.ContextFileService;
import org.openmetadata.sdk.services.drives.FolderService;
import org.openmetadata.sdk.services.events.ChangeEventService;
import org.openmetadata.sdk.services.events.EventSubscriptionService;
import org.openmetadata.sdk.services.events.NotificationTemplateService;
import org.openmetadata.sdk.services.feed.AnnouncementService;
import org.openmetadata.sdk.services.feed.TaskFormSchemaService;
import org.openmetadata.sdk.services.glossary.GlossaryService;
import org.openmetadata.sdk.services.glossary.GlossaryTermService;
import org.openmetadata.sdk.services.governance.AIGovernancePolicyService;
import org.openmetadata.sdk.services.governance.WorkflowDefinitionService;
import org.openmetadata.sdk.services.importexport.ImportExportAPI;
import org.openmetadata.sdk.services.ingestion.IngestionPipelineService;
import org.openmetadata.sdk.services.knowledge.PageService;
import org.openmetadata.sdk.services.lineage.LineageAPI;
import org.openmetadata.sdk.services.ontology.InferenceRuleService;
import org.openmetadata.sdk.services.ontology.OntologyAiService;
import org.openmetadata.sdk.services.ontology.OntologyAxiomService;
import org.openmetadata.sdk.services.ontology.OntologyBulkService;
import org.openmetadata.sdk.services.ontology.OntologyChangeSetService;
import org.openmetadata.sdk.services.ontology.OntologyConceptService;
import org.openmetadata.sdk.services.ontology.OntologyDeclinedDefinitionService;
import org.openmetadata.sdk.services.ontology.OntologyEditLockService;
import org.openmetadata.sdk.services.ontology.OntologyImpactService;
import org.openmetadata.sdk.services.ontology.OntologyPackService;
import org.openmetadata.sdk.services.ontology.OntologyPatternService;
import org.openmetadata.sdk.services.ontology.OntologyPropertyService;
import org.openmetadata.sdk.services.ontology.OntologyReasoningService;
import org.openmetadata.sdk.services.ontology.OntologyReleaseService;
import org.openmetadata.sdk.services.ontology.OntologyService;
import org.openmetadata.sdk.services.ontology.OntologyShapeService;
import org.openmetadata.sdk.services.ontology.RelationshipTypeService;
import org.openmetadata.sdk.services.policies.PolicyService;
import org.openmetadata.sdk.services.search.SearchAPI;
import org.openmetadata.sdk.services.services.APIServiceService;
import org.openmetadata.sdk.services.services.DashboardServiceService;
import org.openmetadata.sdk.services.services.DatabaseServiceService;
import org.openmetadata.sdk.services.services.DriveServiceService;
import org.openmetadata.sdk.services.services.LLMServiceService;
import org.openmetadata.sdk.services.services.McpServiceService;
import org.openmetadata.sdk.services.services.MessagingServiceService;
import org.openmetadata.sdk.services.services.MetadataServiceService;
import org.openmetadata.sdk.services.services.MlModelServiceService;
import org.openmetadata.sdk.services.services.PipelineServiceService;
import org.openmetadata.sdk.services.services.SearchServiceService;
import org.openmetadata.sdk.services.services.StorageServiceService;
import org.openmetadata.sdk.services.storages.ContainerService;
import org.openmetadata.sdk.services.storages.DirectoryService;
import org.openmetadata.sdk.services.storages.FileService;
import org.openmetadata.sdk.services.storages.SpreadsheetService;
import org.openmetadata.sdk.services.storages.WorksheetService;
import org.openmetadata.sdk.services.system.SystemSettingsService;
import org.openmetadata.sdk.services.tasks.TaskService;
import org.openmetadata.sdk.services.teams.PersonaService;
import org.openmetadata.sdk.services.teams.RoleService;
import org.openmetadata.sdk.services.teams.TeamService;
import org.openmetadata.sdk.services.teams.UserService;
import org.openmetadata.sdk.services.tests.TestCaseResolutionStatusService;
import org.openmetadata.sdk.services.tests.TestCaseResultService;
import org.openmetadata.sdk.services.tests.TestCaseService;
import org.openmetadata.sdk.services.tests.TestDefinitionService;
import org.openmetadata.sdk.services.tests.TestSuiteService;

public class OpenMetadataClient {
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private final OpenMetadataConfig config;
  private final HttpClient httpClient;
  private UUID cachedUserId = null;

  // Data Assets
  private final TableService tables;
  private final DashboardService dashboards;
  private final PipelineService pipelines;
  private final TopicService topics;
  private final QueryService queries;
  private final SearchIndexService searchIndexes;
  private final MlModelService mlModels;
  private final LLMModelService llmModels;

  // Databases
  private final DatabaseService databases;
  private final DatabaseSchemaService databaseSchemas;
  private final StoredProcedureService storedProcedures;

  // Teams
  private final UserService users;
  private final TeamService teams;
  private final PersonaService personas;
  private final RoleService roles;

  // Policies
  private final PolicyService policies;

  // Storages
  private final ContainerService containers;
  private final DirectoryService directories;
  private final FileService files;
  private final SpreadsheetService spreadsheets;
  private final WorksheetService worksheets;

  // Context Center
  private final FolderService folders;
  private final ContextFileService contextFiles;
  private final PageService pages;

  // Glossary
  private final GlossaryService glossaries;
  private final GlossaryTermService glossaryTerms;

  // Ontology
  private final RelationshipTypeService relationshipTypes;
  private final OntologyAxiomService ontologyAxioms;
  private final OntologyShapeService ontologyShapes;
  private final OntologyService ontologies;
  private final OntologyConceptService ontologyConcepts;
  private final OntologyPropertyService ontologyProperties;
  private final OntologyReleaseService ontologyReleases;
  private final OntologyAiService ontologyAi;
  private final OntologyBulkService ontologyBulk;
  private final OntologyChangeSetService ontologyChangeSets;
  private final OntologyDeclinedDefinitionService ontologyDeclinedDefinitions;
  private final OntologyEditLockService ontologyEditLocks;
  private final OntologyImpactService ontologyImpacts;
  private final InferenceRuleService inferenceRules;
  private final OntologyPackService ontologyPacks;
  private final OntologyPatternService ontologyPatterns;
  private final OntologyReasoningService ontologyReasoning;

  // System settings
  private final SystemSettingsService settings;

  // Classification
  private final ClassificationService classifications;
  private final TagService tags;

  // Bots
  private final BotService bots;

  // Additional Data Assets
  private final ChartService charts;
  private final DashboardDataModelService dashboardDataModels;
  private final MetricService metrics;
  private final ReportService reports;

  // Special APIs
  private final SearchAPI searchAPI;
  private final LineageAPI lineageAPI;
  private final BulkAPI bulkAPI;
  private final ImportExportAPI importExportAPI;

  // Domains
  private final DataProductService dataProducts;
  private final DomainService domains;

  // Events
  private final ChangeEventService changeEvents;
  private final EventSubscriptionService eventSubscriptions;
  private final NotificationTemplateService notificationTemplates;

  // Tests
  private final TestCaseService testCases;
  private final TestCaseResultService testCaseResults;
  private final TestCaseResolutionStatusService testCaseResolutionStatuses;
  private final TestSuiteService testSuites;
  private final TestDefinitionService testDefinitions;

  // Data Contracts
  private final DataContractService dataContracts;

  // API Services
  private final APICollectionService apiCollections;
  private final APIEndpointService apiEndpoints;

  // Service Management
  private final DashboardServiceService dashboardServices;
  private final DatabaseServiceService databaseServices;
  private final DriveServiceService driveServices;
  private final MessagingServiceService messagingServices;
  private final MetadataServiceService metadataServices;
  private final MlModelServiceService mlModelServices;
  private final PipelineServiceService pipelineServices;
  private final SearchServiceService searchServices;
  private final StorageServiceService storageServices;
  private final LLMServiceService llmServices;
  private final McpServiceService mcpServices;
  private final APIServiceService apiServices;

  // Ingestion
  private final IngestionPipelineService ingestionPipelines;

  // Automations
  private final WorkflowService workflows;

  // Governance
  private final AIGovernancePolicyService aiGovernancePolicies;
  private final WorkflowDefinitionService workflowDefinitions;

  // AI
  private final AIApplicationService aiApplications;
  private final McpServerService mcpServers;
  private final PromptTemplateService promptTemplates;
  private final AISkillService aiSkills;

  // Tasks
  private final TaskService tasks;

  // Announcements
  private final AnnouncementService announcements;

  // Task Form Schemas
  private final TaskFormSchemaService taskFormSchemas;

  public OpenMetadataClient(OpenMetadataConfig config) {
    this.config = config;
    this.httpClient = new OpenMetadataHttpClient(config);

    // Initialize data asset services
    this.tables = new TableService(httpClient);
    this.dashboards = new DashboardService(httpClient);
    this.pipelines = new PipelineService(httpClient);
    this.topics = new TopicService(httpClient);
    this.queries = new QueryService(httpClient);
    this.searchIndexes = new SearchIndexService(httpClient);
    this.mlModels = new MlModelService(httpClient);
    this.llmModels = new LLMModelService(httpClient);

    // Initialize database services
    this.databases = new DatabaseService(httpClient);
    this.databaseSchemas = new DatabaseSchemaService(httpClient);
    this.storedProcedures = new StoredProcedureService(httpClient);

    // Initialize team services
    this.users = new UserService(httpClient);
    this.teams = new TeamService(httpClient);
    this.personas = new PersonaService(httpClient);
    this.roles = new RoleService(httpClient);

    // Initialize policy services
    this.policies = new PolicyService(httpClient);

    // Initialize storage services
    this.containers = new ContainerService(httpClient);
    this.directories = new DirectoryService(httpClient);
    this.files = new FileService(httpClient);
    this.spreadsheets = new SpreadsheetService(httpClient);
    this.worksheets = new WorksheetService(httpClient);

    // Initialize Context Center services
    this.folders = new FolderService(httpClient);
    this.contextFiles = new ContextFileService(httpClient);
    this.pages = new PageService(httpClient);

    // Initialize glossary services
    this.glossaries = new GlossaryService(httpClient);
    this.glossaryTerms = new GlossaryTermService(httpClient);
    this.settings = new SystemSettingsService(httpClient);

    // Initialize Ontology services
    this.relationshipTypes = new RelationshipTypeService(httpClient);
    this.ontologyAxioms = new OntologyAxiomService(httpClient);
    this.ontologyShapes = new OntologyShapeService(httpClient);
    this.ontologies = new OntologyService(httpClient);
    this.ontologyConcepts = new OntologyConceptService(httpClient);
    this.ontologyProperties = new OntologyPropertyService(httpClient);
    this.ontologyReleases = new OntologyReleaseService(httpClient);
    this.ontologyAi = new OntologyAiService(httpClient);
    this.ontologyBulk = new OntologyBulkService(httpClient);
    this.ontologyChangeSets = new OntologyChangeSetService(httpClient);
    this.ontologyDeclinedDefinitions = new OntologyDeclinedDefinitionService(httpClient);
    this.ontologyEditLocks = new OntologyEditLockService(httpClient);
    this.ontologyImpacts = new OntologyImpactService(httpClient);
    this.inferenceRules = new InferenceRuleService(httpClient);
    this.ontologyPacks = new OntologyPackService(httpClient);
    this.ontologyPatterns = new OntologyPatternService(httpClient);
    this.ontologyReasoning = new OntologyReasoningService(httpClient);

    // Initialize classification services
    this.classifications = new ClassificationService(httpClient);
    this.tags = new TagService(httpClient);

    // Initialize bot service
    this.bots = new BotService(httpClient);

    // Initialize additional data asset services
    this.charts = new ChartService(httpClient);
    this.dashboardDataModels = new DashboardDataModelService(httpClient);
    this.metrics = new MetricService(httpClient);
    this.reports = new ReportService(httpClient);

    // Initialize special APIs
    this.searchAPI = new SearchAPI(httpClient);
    this.lineageAPI = new LineageAPI(httpClient);
    this.bulkAPI = new BulkAPI(httpClient);
    this.importExportAPI = new ImportExportAPI(httpClient);

    // Initialize domain services
    this.dataProducts = new DataProductService(httpClient);
    this.domains = new DomainService(httpClient);

    // Initialize event services
    this.changeEvents = new ChangeEventService(httpClient);
    this.eventSubscriptions = new EventSubscriptionService(httpClient);
    this.notificationTemplates = new NotificationTemplateService(httpClient);

    // Initialize test services
    this.testCases = new TestCaseService(httpClient);
    this.testCaseResults = new TestCaseResultService(httpClient);
    this.testCaseResolutionStatuses = new TestCaseResolutionStatusService(httpClient);
    this.testSuites = new TestSuiteService(httpClient);
    this.testDefinitions = new TestDefinitionService(httpClient);

    // Initialize data contract services
    this.dataContracts = new DataContractService(httpClient);

    // Initialize API services
    this.apiCollections = new APICollectionService(httpClient);
    this.apiEndpoints = new APIEndpointService(httpClient);

    // Initialize service management
    this.dashboardServices = new DashboardServiceService(httpClient);
    this.databaseServices = new DatabaseServiceService(httpClient);
    this.driveServices = new DriveServiceService(httpClient);
    this.messagingServices = new MessagingServiceService(httpClient);
    this.metadataServices = new MetadataServiceService(httpClient);
    this.mlModelServices = new MlModelServiceService(httpClient);
    this.pipelineServices = new PipelineServiceService(httpClient);
    this.searchServices = new SearchServiceService(httpClient);
    this.storageServices = new StorageServiceService(httpClient);
    this.llmServices = new LLMServiceService(httpClient);
    this.mcpServices = new McpServiceService(httpClient);
    this.apiServices = new APIServiceService(httpClient);

    // Initialize ingestion services
    this.ingestionPipelines = new IngestionPipelineService(httpClient);

    // Initialize automation services
    this.workflows = new WorkflowService(httpClient);

    // Initialize governance services
    this.aiGovernancePolicies = new AIGovernancePolicyService(httpClient);
    this.workflowDefinitions = new WorkflowDefinitionService(httpClient);

    // Initialize AI services
    this.aiApplications = new AIApplicationService(httpClient);
    this.mcpServers = new McpServerService(httpClient);
    this.promptTemplates = new PromptTemplateService(httpClient);
    this.aiSkills = new AISkillService(httpClient);

    // Initialize task services
    this.tasks = new TaskService(httpClient);

    // Initialize announcement services
    this.announcements = new AnnouncementService(httpClient);

    // Initialize task form schema services
    this.taskFormSchemas = new TaskFormSchemaService(httpClient);
  }

  public OpenMetadataConfig getConfig() {
    return config;
  }

  public HttpClient getHttpClient() {
    return httpClient;
  }

  // Data Asset Service Getters
  public TableService tables() {
    return tables;
  }

  public DashboardService dashboards() {
    return dashboards;
  }

  public PipelineService pipelines() {
    return pipelines;
  }

  public TopicService topics() {
    return topics;
  }

  public QueryService queries() {
    return queries;
  }

  public SearchIndexService searchIndexes() {
    return searchIndexes;
  }

  public MlModelService mlModels() {
    return mlModels;
  }

  public LLMModelService llmModels() {
    return llmModels;
  }

  // Database Service Getters
  public DatabaseService databases() {
    return databases;
  }

  public DatabaseSchemaService databaseSchemas() {
    return databaseSchemas;
  }

  public StoredProcedureService storedProcedures() {
    return storedProcedures;
  }

  // Team Service Getters
  public UserService users() {
    return users;
  }

  public TeamService teams() {
    return teams;
  }

  public RoleService roles() {
    return roles;
  }

  public PolicyService policies() {
    return policies;
  }

  public PersonaService personas() {
    return personas;
  }

  // Storage Service Getters
  public ContainerService containers() {
    return containers;
  }

  public DirectoryService directories() {
    return directories;
  }

  public FileService files() {
    return files;
  }

  public SpreadsheetService spreadsheets() {
    return spreadsheets;
  }

  public WorksheetService worksheets() {
    return worksheets;
  }

  // Context Center Service Getters
  public FolderService folders() {
    return folders;
  }

  public ContextFileService contextFiles() {
    return contextFiles;
  }

  public PageService pages() {
    return pages;
  }

  // Glossary Service Getters
  public GlossaryService glossaries() {
    return glossaries;
  }

  public GlossaryTermService glossaryTerms() {
    return glossaryTerms;
  }

  public RelationshipTypeService relationshipTypes() {
    return relationshipTypes;
  }

  public OntologyAxiomService ontologyAxioms() {
    return ontologyAxioms;
  }

  public OntologyShapeService ontologyShapes() {
    return ontologyShapes;
  }

  public OntologyService ontologies() {
    return ontologies;
  }

  public OntologyReleaseService ontologyReleases() {
    return ontologyReleases;
  }

  public OntologyConceptService ontologyConcepts() {
    return ontologyConcepts;
  }

  public OntologyPropertyService ontologyProperties() {
    return ontologyProperties;
  }

  public OntologyAiService ontologyAi() {
    return ontologyAi;
  }

  public OntologyBulkService ontologyBulk() {
    return ontologyBulk;
  }

  public OntologyChangeSetService ontologyChangeSets() {
    return ontologyChangeSets;
  }

  public OntologyDeclinedDefinitionService ontologyDeclinedDefinitions() {
    return ontologyDeclinedDefinitions;
  }

  public OntologyEditLockService ontologyEditLocks() {
    return ontologyEditLocks;
  }

  public OntologyImpactService ontologyImpacts() {
    return ontologyImpacts;
  }

  public InferenceRuleService inferenceRules() {
    return inferenceRules;
  }

  public OntologyPackService ontologyPacks() {
    return ontologyPacks;
  }

  public OntologyPatternService ontologyPatterns() {
    return ontologyPatterns;
  }

  public OntologyReasoningService ontologyReasoning() {
    return ontologyReasoning;
  }

  public SystemSettingsService settings() {
    return settings;
  }

  // Classification Service Getters
  public ClassificationService classifications() {
    return classifications;
  }

  public TagService tags() {
    return tags;
  }

  // Bot Service Getter
  public BotService bots() {
    return bots;
  }

  // Additional Data Asset Service Getters
  public ChartService charts() {
    return charts;
  }

  public DashboardDataModelService dashboardDataModels() {
    return dashboardDataModels;
  }

  public MetricService metrics() {
    return metrics;
  }

  public ReportService reports() {
    return reports;
  }

  // Special API Getters
  public SearchAPI search() {
    return searchAPI;
  }

  public LineageAPI lineage() {
    return lineageAPI;
  }

  public BulkAPI bulk() {
    return bulkAPI;
  }

  public ImportExportAPI importExport() {
    return importExportAPI;
  }

  // Domain Service Getters
  public DataProductService dataProducts() {
    return dataProducts;
  }

  public DomainService domains() {
    return domains;
  }

  // Event Service Getters
  public ChangeEventService changeEvents() {
    return changeEvents;
  }

  public EventSubscriptionService eventSubscriptions() {
    return eventSubscriptions;
  }

  public NotificationTemplateService notificationTemplates() {
    return notificationTemplates;
  }

  // Test Service Getters
  public TestCaseService testCases() {
    return testCases;
  }

  public TestCaseResultService testCaseResults() {
    return testCaseResults;
  }

  public TestCaseResolutionStatusService testCaseResolutionStatuses() {
    return testCaseResolutionStatuses;
  }

  public TestSuiteService testSuites() {
    return testSuites;
  }

  public TestDefinitionService testDefinitions() {
    return testDefinitions;
  }

  // Data Contract Service Getters
  public DataContractService dataContracts() {
    return dataContracts;
  }

  // API Service Getters
  public APICollectionService apiCollections() {
    return apiCollections;
  }

  public APIEndpointService apiEndpoints() {
    return apiEndpoints;
  }

  // Service Management Getters
  public DashboardServiceService dashboardServices() {
    return dashboardServices;
  }

  public DatabaseServiceService databaseServices() {
    return databaseServices;
  }

  public DriveServiceService driveServices() {
    return driveServices;
  }

  public MessagingServiceService messagingServices() {
    return messagingServices;
  }

  public MetadataServiceService metadataServices() {
    return metadataServices;
  }

  public MlModelServiceService mlModelServices() {
    return mlModelServices;
  }

  public PipelineServiceService pipelineServices() {
    return pipelineServices;
  }

  public SearchServiceService searchServices() {
    return searchServices;
  }

  public StorageServiceService storageServices() {
    return storageServices;
  }

  public LLMServiceService llmServices() {
    return llmServices;
  }

  public McpServiceService mcpServices() {
    return mcpServices;
  }

  public APIServiceService apiServices() {
    return apiServices;
  }

  // Ingestion Service Getters
  public IngestionPipelineService ingestionPipelines() {
    return ingestionPipelines;
  }

  public WorkflowService workflows() {
    return workflows;
  }

  public AIGovernancePolicyService aiGovernancePolicies() {
    return aiGovernancePolicies;
  }

  public WorkflowDefinitionService workflowDefinitions() {
    return workflowDefinitions;
  }

  // AI Service Getters
  public AIApplicationService aiApplications() {
    return aiApplications;
  }

  public McpServerService mcpServers() {
    return mcpServers;
  }

  public PromptTemplateService promptTemplates() {
    return promptTemplates;
  }

  public AISkillService aiSkills() {
    return aiSkills;
  }

  // Task Service Getter
  public TaskService tasks() {
    return tasks;
  }

  // Announcement Service Getter
  public AnnouncementService announcements() {
    return announcements;
  }

  // Task Form Schema Service Getter
  public TaskFormSchemaService taskFormSchemas() {
    return taskFormSchemas;
  }

  /**
   * Get the current user ID by determining it from the authentication token.
   * In test mode with email auth, fetches the user by username.
   * For production JWT tokens, would need to decode or call a /users/me endpoint.
   */
  public UUID getCurrentUserId() {
    // Try to determine user from authentication
    String auth = config.getAccessToken();
    if (auth == null) {
      return null;
    }

    try {
      // Check if it's an email (test mode)
      if (auth.contains("@")) {
        // The auth is an email, fetch the user by name
        String username = auth.split("@")[0];
        var user = users().getByName(username);
        if (user != null && user.getId() != null) {
          return user.getId();
        }
      } else if (auth.startsWith("ey")) {
        // Looks like a JWT token (starts with base64 encoded '{"')
        // For JWT, we would need to decode it, but for now we fetch current user from API
        // This would require a /users/me endpoint or similar
        // For now, return null and let WebSocket be unavailable for JWT auth
        return null;
      }
    } catch (Exception e) {
      // Ignore - WebSocket will not be available
    }

    return null;
  }

  /**
   * Get the WebSocket URL for async operations.
   * Derives from the server URL, replacing http with ws.
   */
  public String getWebSocketUrl() {
    String serverUrl = config.getServerUrl();
    if (serverUrl != null) {
      // Convert http(s)://host:port/api to ws(s)://host:port
      return serverUrl.replace("https://", "wss://").replace("http://", "ws://");
    }
    return null;
  }

  /**
   * Get the server URL.
   */
  public String getServerUrl() {
    return config.getServerUrl();
  }

  /**
   * Get the user ID of the logged-in user.
   * This is fetched on-demand from the server and cached.
   * Only called when WebSocket functionality is needed.
   */
  public UUID getUserId() {
    if (cachedUserId != null) {
      return cachedUserId;
    }

    try {
      // Fetch logged-in user info from the server
      String response =
          httpClient.executeForString(
              HttpMethod.GET,
              "/users/loggedInUser",
              null,
              RequestOptions.builder().queryParam("fields", "profile").build());

      // Parse the response to get the user ID
      JsonNode jsonResponse = OBJECT_MAPPER.readTree(response);

      if (jsonResponse.has("id")) {
        cachedUserId = UUID.fromString(jsonResponse.get("id").asText());
        return cachedUserId;
      }
    } catch (Exception e) {
      // Log but don't fail - WebSocket features will gracefully degrade
      // Return null if we can't get the user ID
    }

    return null;
  }
}
