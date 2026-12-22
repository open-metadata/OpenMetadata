package org.openmetadata.service.search;

import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.OntologyEntityInterface;
import org.openmetadata.schema.analytics.ReportData;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AIFrameworkControl;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.entity.ai.AIGovernancePolicy;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AuditReport;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.McpExecution;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.MetricGroup;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.QueryCostRecord;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.data.Spreadsheet;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.data.Worksheet;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.ApiService;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.entity.services.LLMService;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.entity.services.MetadataService;
import org.openmetadata.schema.entity.services.MlModelService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.services.SearchService;
import org.openmetadata.schema.entity.services.SecurityService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.indexes.APICollectionIndex;
import org.openmetadata.service.search.indexes.APIEndpointIndex;
import org.openmetadata.service.search.indexes.APIServiceIndex;
import org.openmetadata.service.search.indexes.AggregatedCostAnalysisReportDataIndex;
import org.openmetadata.service.search.indexes.AiApplicationIndex;
import org.openmetadata.service.search.indexes.AiFrameworkControlIndex;
import org.openmetadata.service.search.indexes.AiGovernanceFrameworkIndex;
import org.openmetadata.service.search.indexes.AiGovernancePolicyIndex;
import org.openmetadata.service.search.indexes.AiSkillIndex;
import org.openmetadata.service.search.indexes.AuditReportIndex;
import org.openmetadata.service.search.indexes.ChartIndex;
import org.openmetadata.service.search.indexes.ClassificationIndex;
import org.openmetadata.service.search.indexes.ContainerIndex;
import org.openmetadata.service.search.indexes.ContextFileIndex;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.indexes.DashboardDataModelIndex;
import org.openmetadata.service.search.indexes.DashboardIndex;
import org.openmetadata.service.search.indexes.DashboardServiceIndex;
import org.openmetadata.service.search.indexes.DataContractIndex;
import org.openmetadata.service.search.indexes.DataProductIndex;
import org.openmetadata.service.search.indexes.DatabaseIndex;
import org.openmetadata.service.search.indexes.DatabaseSchemaIndex;
import org.openmetadata.service.search.indexes.DatabaseServiceIndex;
import org.openmetadata.service.search.indexes.DirectoryIndex;
import org.openmetadata.service.search.indexes.DomainIndex;
import org.openmetadata.service.search.indexes.DriveServiceIndex;
import org.openmetadata.service.search.indexes.EntityReportDataIndex;
import org.openmetadata.service.search.indexes.FileIndex;
import org.openmetadata.service.search.indexes.FolderIndex;
import org.openmetadata.service.search.indexes.GlossaryIndex;
import org.openmetadata.service.search.indexes.GlossaryTermIndex;
import org.openmetadata.service.search.indexes.IngestionPipelineIndex;
import org.openmetadata.service.search.indexes.LlmModelIndex;
import org.openmetadata.service.search.indexes.LlmServiceIndex;
import org.openmetadata.service.search.indexes.McpExecutionIndex;
import org.openmetadata.service.search.indexes.McpServerIndex;
import org.openmetadata.service.search.indexes.McpServiceIndex;
import org.openmetadata.service.search.indexes.MessagingServiceIndex;
import org.openmetadata.service.search.indexes.MetadataServiceIndex;
import org.openmetadata.service.search.indexes.MetricGroupIndex;
import org.openmetadata.service.search.indexes.MetricIndex;
import org.openmetadata.service.search.indexes.MlModelIndex;
import org.openmetadata.service.search.indexes.MlModelServiceIndex;
import org.openmetadata.service.search.indexes.OntologyTermIndex;
import org.openmetadata.service.search.indexes.PageIndex;
import org.openmetadata.service.search.indexes.PipelineExecutionIndex;
import org.openmetadata.service.search.indexes.PipelineIndex;
import org.openmetadata.service.search.indexes.PipelineServiceIndex;
import org.openmetadata.service.search.indexes.PromptTemplateIndex;
import org.openmetadata.service.search.indexes.QueryCostRecordIndex;
import org.openmetadata.service.search.indexes.QueryIndex;
import org.openmetadata.service.search.indexes.RawCostAnalysisReportDataIndex;
import org.openmetadata.service.search.indexes.RelationshipTypeIndex;
import org.openmetadata.service.search.indexes.SearchEntityIndex;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.indexes.SearchServiceIndex;
import org.openmetadata.service.search.indexes.SecurityServiceIndex;
import org.openmetadata.service.search.indexes.SpreadsheetIndex;
import org.openmetadata.service.search.indexes.StorageServiceIndex;
import org.openmetadata.service.search.indexes.StoredProcedureIndex;
import org.openmetadata.service.search.indexes.TableIndex;
import org.openmetadata.service.search.indexes.TagIndex;
import org.openmetadata.service.search.indexes.TeamIndex;
import org.openmetadata.service.search.indexes.TestCaseIndex;
import org.openmetadata.service.search.indexes.TestCaseResolutionStatusIndex;
import org.openmetadata.service.search.indexes.TestCaseResultIndex;
import org.openmetadata.service.search.indexes.TestSuiteIndex;
import org.openmetadata.service.search.indexes.TopicIndex;
import org.openmetadata.service.search.indexes.UserIndex;
import org.openmetadata.service.search.indexes.WebAnalyticEntityViewReportDataIndex;
import org.openmetadata.service.search.indexes.WebAnalyticUserActivityReportDataIndex;
import org.openmetadata.service.search.indexes.WorksheetIndex;

@Slf4j
public class SearchIndexFactory {

  /**
   * Returns the minimal set of fields the reindex path must request from
   * {@code EntityRepository.setFields} for the given entity type. Probes the corresponding
   * index class via {@link #buildIndex(String, Object)} with a {@code null} entity and calls
   * {@link SearchIndex#getRequiredReindexFields()}. Index constructors must be safe with a null
   * entity for this probe to work — they are today because field declarations are static.
   */
  public java.util.Set<String> getReindexFieldsFor(String entityType) {
    try {
      SearchIndex probe = buildIndex(entityType, null);
      if (probe != null) {
        return probe.getRequiredReindexFields();
      }
    } catch (Exception e) {
      LOG.warn(
          "Failed to probe reindex fields for entity type {}; falling back to common set: {}",
          entityType,
          e.getMessage());
    }
    return SearchIndex.COMMON_REINDEX_FIELDS;
  }

  /**
   * {@link SearchIndex#getFieldsLoadedOnWrite()} for the given entity type, probed the same way as
   * {@link #getReindexFieldsFor(String)}. Asked on every live write, so a failed probe loads
   * nothing rather than failing the write.
   */
  public java.util.Set<String> getFieldsLoadedOnWriteFor(String entityType) {
    java.util.Set<String> fields = java.util.Set.of();
    try {
      SearchIndex probe = buildIndex(entityType, null);
      if (probe != null) {
        fields = probe.getFieldsLoadedOnWrite();
      }
    } catch (Exception e) {
      LOG.debug("Failed to probe fields loaded on write for {}: {}", entityType, e.getMessage());
    }
    return fields;
  }

  public SearchIndex buildIndex(String entityType, Object entity) {
    return switch (entityType) {
      case Entity.TABLE -> new TableIndex((Table) entity);
      case Entity.DASHBOARD -> new DashboardIndex((Dashboard) entity);
      case Entity.TOPIC -> new TopicIndex((Topic) entity);
      case Entity.PIPELINE -> new PipelineIndex((Pipeline) entity);
      case Entity.INGESTION_PIPELINE -> new IngestionPipelineIndex((IngestionPipeline) entity);
      case Entity.USER -> new UserIndex((User) entity);
      case Entity.TEAM -> new TeamIndex((Team) entity);
      case Entity.METRIC -> new MetricIndex((Metric) entity);
      case Entity.METRIC_GROUP -> new MetricGroupIndex((MetricGroup) entity);
      case Entity.GLOSSARY -> new GlossaryIndex((Glossary) entity);
      case Entity.GLOSSARY_TERM -> new GlossaryTermIndex((GlossaryTerm) entity);
      case Entity.ONTOLOGY_CONCEPT, Entity.ONTOLOGY_PROPERTY -> new OntologyTermIndex(
          (OntologyEntityInterface) entity);
      case Entity.RELATIONSHIP_TYPE -> new RelationshipTypeIndex((RelationshipType) entity);
      case Entity.MLMODEL -> new MlModelIndex((MlModel) entity);
      case Entity.LLM_MODEL -> new LlmModelIndex((LLMModel) entity);
      case Entity.AI_APPLICATION -> new AiApplicationIndex((AIApplication) entity);
      case Entity.AI_SKILL -> new AiSkillIndex((AISkill) entity);
      case Entity.PROMPT_TEMPLATE -> new PromptTemplateIndex((PromptTemplate) entity);
      case Entity.AI_GOVERNANCE_POLICY -> new AiGovernancePolicyIndex((AIGovernancePolicy) entity);
      case Entity.AI_GOVERNANCE_FRAMEWORK -> new AiGovernanceFrameworkIndex(
          (AIGovernanceFramework) entity);
      case Entity.AI_FRAMEWORK_CONTROL -> new AiFrameworkControlIndex((AIFrameworkControl) entity);
      case Entity.AUDIT_REPORT -> new AuditReportIndex((AuditReport) entity);
      case Entity.MCP_SERVER -> new McpServerIndex((McpServer) entity);
      case Entity.MCP_EXECUTION -> new McpExecutionIndex((McpExecution) entity);
      case Entity.TAG -> new TagIndex((Tag) entity);
      case Entity.CLASSIFICATION -> new ClassificationIndex((Classification) entity);
      case Entity.QUERY -> new QueryIndex((Query) entity);
      case Entity.QUERY_COST_RECORD -> new QueryCostRecordIndex((QueryCostRecord) entity);
      case Entity.CONTAINER -> new ContainerIndex((Container) entity);
      case Entity.DATABASE -> new DatabaseIndex((Database) entity);
      case Entity.DATABASE_SCHEMA -> new DatabaseSchemaIndex((DatabaseSchema) entity);
      case Entity.TEST_CASE -> new TestCaseIndex((TestCase) entity);
      case Entity.TEST_SUITE -> new TestSuiteIndex((TestSuite) entity);
      case Entity.CHART -> new ChartIndex((Chart) entity);
      case Entity.DASHBOARD_DATA_MODEL -> new DashboardDataModelIndex((DashboardDataModel) entity);
      case Entity.API_COLLECTION -> new APICollectionIndex((APICollection) entity);
      case Entity.API_ENDPOINT -> new APIEndpointIndex((APIEndpoint) entity);
      case Entity.DASHBOARD_SERVICE -> new DashboardServiceIndex((DashboardService) entity);
      case Entity.DATABASE_SERVICE -> new DatabaseServiceIndex((DatabaseService) entity);
      case Entity.MESSAGING_SERVICE -> new MessagingServiceIndex((MessagingService) entity);
      case Entity.MLMODEL_SERVICE -> new MlModelServiceIndex((MlModelService) entity);
      case Entity.LLM_SERVICE -> new LlmServiceIndex((LLMService) entity);
      case Entity.MCP_SERVICE -> new McpServiceIndex((McpService) entity);
      case Entity.SEARCH_SERVICE -> new SearchServiceIndex((SearchService) entity);
      case Entity.SECURITY_SERVICE -> new SecurityServiceIndex((SecurityService) entity);
      case Entity.API_SERVICE -> new APIServiceIndex((ApiService) entity);
      case Entity.SEARCH_INDEX -> new SearchEntityIndex(
          (org.openmetadata.schema.entity.data.SearchIndex) entity);
      case Entity.PIPELINE_SERVICE -> new PipelineServiceIndex((PipelineService) entity);
      case Entity.STORAGE_SERVICE -> new StorageServiceIndex((StorageService) entity);
      case Entity.DRIVE_SERVICE -> new DriveServiceIndex((DriveService) entity);
      case Entity.DOMAIN -> new DomainIndex((Domain) entity);
      case Entity.STORED_PROCEDURE -> new StoredProcedureIndex((StoredProcedure) entity);
      case Entity.DIRECTORY -> new DirectoryIndex((Directory) entity);
      case Entity.FILE -> new FileIndex((File) entity);
      case Entity.SPREADSHEET -> new SpreadsheetIndex((Spreadsheet) entity);
      case Entity.WORKSHEET -> new WorksheetIndex((Worksheet) entity);
      case Entity.FOLDER -> new FolderIndex((Folder) entity);
      case Entity.CONTEXT_FILE -> new ContextFileIndex((ContextFile) entity);
      case Entity.CONTEXT_MEMORY -> new ContextMemoryIndex((ContextMemory) entity);
      case Entity.PAGE -> new PageIndex((Page) entity);
      case Entity.DATA_CONTRACT -> new DataContractIndex((DataContract) entity);
      case Entity.DATA_PRODUCT -> new DataProductIndex((DataProduct) entity);
      case Entity.METADATA_SERVICE -> new MetadataServiceIndex((MetadataService) entity);
      case Entity.ENTITY_REPORT_DATA -> new EntityReportDataIndex((ReportData) entity);
      case Entity.WEB_ANALYTIC_ENTITY_VIEW_REPORT_DATA -> new WebAnalyticEntityViewReportDataIndex(
          (ReportData) entity);
      case Entity
          .WEB_ANALYTIC_USER_ACTIVITY_REPORT_DATA -> new WebAnalyticUserActivityReportDataIndex(
          (ReportData) entity);
      case Entity.RAW_COST_ANALYSIS_REPORT_DATA -> new RawCostAnalysisReportDataIndex(
          (ReportData) entity);
      case Entity.AGGREGATED_COST_ANALYSIS_REPORT_DATA -> new AggregatedCostAnalysisReportDataIndex(
          (ReportData) entity);
      case Entity.TEST_CASE_RESOLUTION_STATUS -> new TestCaseResolutionStatusIndex(
          (TestCaseResolutionStatus) entity);
      case Entity.TEST_CASE_RESULT -> new TestCaseResultIndex((TestCaseResult) entity);
      case Entity.PIPELINE_EXECUTION -> {
        PipelineExecutionIndex.PipelineExecutionData data =
            (PipelineExecutionIndex.PipelineExecutionData) entity;
        yield data == null
            ? new PipelineExecutionIndex(null, null)
            : new PipelineExecutionIndex(data.getPipeline(), data.getPipelineStatus());
      }
      default -> buildExternalIndexes(entityType, entity);
    };
  }

  protected SearchIndex buildExternalIndexes(String entityType, Object entity) {
    throw new IllegalArgumentException(
        String.format(
            "Entity Type [%s] is not valid for Index Factory, Entity: %s", entityType, entity));
  }
}
