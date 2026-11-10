/*
 *  Copyright 2022 Collate.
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

import { Bucket } from 'Models';
import { SearchedDataProps } from '../components/SearchedData/SearchedData.interface';
import { DataInsightIndex } from '../enums/DataInsight.enum';
import { SearchIndex } from '../enums/search.enum';
import { AIApplication } from '../generated/entity/ai/aiApplication';
import { LlmModel } from '../generated/entity/ai/llmModel';
import { MCPExecution } from '../generated/entity/ai/mcpExecution';
import { MCPServer } from '../generated/entity/ai/mcpServer';
import { PromptTemplate } from '../generated/entity/ai/promptTemplate';
import { Tag } from '../generated/entity/classification/tag';
import { APICollection } from '../generated/entity/data/apiCollection';
import { APIEndpoint } from '../generated/entity/data/apiEndpoint';
import { BusinessProcess } from '../generated/entity/data/businessProcess';
import { Chart } from '../generated/entity/data/chart';
import { Container } from '../generated/entity/data/container';
import { ContextFile } from '../generated/entity/data/contextFile';
import { Dashboard } from '../generated/entity/data/dashboard';
import { DashboardDataModel } from '../generated/entity/data/dashboardDataModel';
import {
  Database,
  DatabaseServiceType,
} from '../generated/entity/data/database';
import { DatabaseSchema } from '../generated/entity/data/databaseSchema';
import { DataContract } from '../generated/entity/data/dataContract';
import { Directory } from '../generated/entity/data/directory';
import { File } from '../generated/entity/data/file';
import { Glossary } from '../generated/entity/data/glossary';
import { GlossaryTerm } from '../generated/entity/data/glossaryTerm';
import { Metric } from '../generated/entity/data/metric';
import { Mlmodel } from '../generated/entity/data/mlmodel';
import { Pipeline } from '../generated/entity/data/pipeline';
import { Query } from '../generated/entity/data/query';
import { SearchIndex as SearchIndexEntity } from '../generated/entity/data/searchIndex';
import { Spreadsheet } from '../generated/entity/data/spreadsheet';
import { StoredProcedure } from '../generated/entity/data/storedProcedure';
import { Column as TableColumn, Table } from '../generated/entity/data/table';
import { Topic } from '../generated/entity/data/topic';
import { Worksheet } from '../generated/entity/data/worksheet';
import { DataProduct } from '../generated/entity/domains/dataProduct';
import { Domain } from '../generated/entity/domains/domain';
import { APIService } from '../generated/entity/services/apiService';
import { DashboardService } from '../generated/entity/services/dashboardService';
import { DatabaseService } from '../generated/entity/services/databaseService';
import { DriveService } from '../generated/entity/services/driveService';
import { IngestionPipeline } from '../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { LlmService } from '../generated/entity/services/llmService';
import { MCPService } from '../generated/entity/services/mcpService';
import { MessagingService } from '../generated/entity/services/messagingService';
import { MetadataService } from '../generated/entity/services/metadataService';
import { MlmodelService } from '../generated/entity/services/mlmodelService';
import { PipelineService } from '../generated/entity/services/pipelineService';
import { SearchService } from '../generated/entity/services/searchService';
import { StorageService } from '../generated/entity/services/storageService';
import { Team } from '../generated/entity/teams/team';
import { User } from '../generated/entity/teams/user';
import { EntityReference } from '../generated/entity/type';
import { TestCase, TestCaseResult } from '../generated/tests/testCase';
import { TestCaseResolutionStatus } from '../generated/tests/testCaseResolutionStatus';
import { TestSuite } from '../generated/tests/testSuite';
import { TagLabel } from '../generated/type/tagLabel';
import { QueryFilterInterface } from '../pages/ExplorePage/ExplorePage.interface';
import { AggregatedCostAnalysisReportDataSearchSource } from './data-insight.interface';
import { KnowledgePage } from './knowledge-center.interface';

/**
 * The `keyof` operator, when applied to a union type, expands to the keys are common for
 * all members of the union.
 *
 * keyof { key1: string; key2: string; } | { key1: string } == 'key1'
 *
 * KeysOfUnion expands to the union of all keys from all members of the union.
 *
 * KeysOfUnion<{ key1: string; key2: string; } | { key1: string }> == 'key1' | 'key2'
 */
export type KeysOfUnion<T> = T extends unknown ? keyof T : never;

interface SearchSourceBase {
  tier?: TagLabel;
  /* Elasticsearch does NOT store a `type` field for these indecencies.
  searchAPI.searchQuery creates a `type` field by copying the value in `entityType`.
  This is done so the types bellow implement EntityReference */
  type: string;
  entityType: string;
}

/*
  The following are interfaces for the objects returned by Elasticsearch.

  All of these extend EntityInterface (as set out in the comments), but explicitly having them
  extend the EntityInterface type is not possible because of type mismatches -
  there are fields which are optional in EntityReference but not in the object interface. By design
  typescript does not allow this for interface extension.
  (More here: https://github.com/microsoft/TypeScript/issues/16936)
 */
export interface TableSearchSource extends SearchSourceBase, Table {
  columnNames?: string[];
} // extends EntityInterface

export interface TableColumnSearchSource extends SearchSourceBase, TableColumn {
  database?: EntityReference;
  databaseSchema?: EntityReference;
  service?: EntityReference;
  table?: EntityReference;
  serviceType?: DatabaseServiceType;
  owners?: EntityReference[];
  domains?: EntityReference[];
  entityType: string;
} // extends EntityInterface

export interface DashboardSearchSource extends SearchSourceBase, Dashboard {} // extends EntityInterface

export interface PipelineSearchSource extends SearchSourceBase, Pipeline {} // extends EntityInterface

export interface MlmodelSearchSource extends SearchSourceBase, Mlmodel {} // extends EntityInterface

export interface AIApplicationSearchSource
  extends SearchSourceBase,
    AIApplication {
  entityType: SearchIndex.AI_APPLICATION;
}

export interface LlmModelSearchSource extends SearchSourceBase, LlmModel {
  entityType: SearchIndex.LLM_MODEL;
}

export interface McpServerSearchSource extends SearchSourceBase, MCPServer {
  entityType: SearchIndex.MCP_SERVER;
}

export interface AuditReportSearchSource extends SearchSourceBase {
  id?: string;
  name: string;
  fullyQualifiedName?: string;
  displayName?: string;
  description?: string;
  status?: string;
  scope?: string;
  format?: string;
  requestedAt?: number;
  completedAt?: number;
  entityType: SearchIndex.AUDIT_REPORT;
}

export interface TopicSearchSource extends SearchSourceBase, Topic {} // extends EntityInterface

export interface UserSearchSource extends SearchSourceBase, User {} // extends EntityInterface

export interface TeamSearchSource extends SearchSourceBase, Team {} // extends EntityInterface

export interface ContainerSearchSource extends SearchSourceBase, Container {} // extends EntityInterface

export interface ChartSearchSource extends SearchSourceBase, Chart {} // extends EntityInterface
export interface DataBaseSchemaSearchSource
  extends SearchSourceBase,
    DatabaseSchema {} // extends EntityInterface
export interface DatabaseSearchSource extends SearchSourceBase, Database {} // extends EntityInterface

export interface DomainSearchSource extends SearchSourceBase, Domain {} // extends EntityInterface
export interface StoredProcedureSearchSource
  extends SearchSourceBase,
    StoredProcedure {} // extends EntityInterface

export interface SearchIndexSearchSource
  extends SearchSourceBase,
    SearchIndexEntity {} // extends EntityInterface
export interface DataProductSearchSource
  extends SearchSourceBase,
    DataProduct {} // extends EntityInterface

export interface DashboardDataModelSearchSource
  extends SearchSourceBase,
    DashboardDataModel {} // extends EntityInterface

export interface TagClassSearchSource extends SearchSourceBase, Tag {
  id: string; // Tag is generated with the `id` field as optional, which is should not
} // extends EntityInterface

export interface GlossarySearchSource extends SearchSourceBase, Glossary {} // extends EntityInterface
export interface GlossaryTermSearchSource
  extends SearchSourceBase,
    GlossaryTerm {} // extends EntityInterface

export interface QuerySearchSource extends SearchSourceBase, Query {} // extends EntityInterface
export interface DataContractSearchSource
  extends SearchSourceBase,
    DataContract {} // extends EntityInterface
export interface TestCaseSearchSource
  extends SearchSourceBase,
    Exclude<TestCase, 'testSuite'> {
  testSuites: TestSuite[];
} // extends EntityInterface
export interface TestSuiteSearchSource extends SearchSourceBase, TestSuite {}

export interface TestCaseResolutionStatusSearchSource
  extends SearchSourceBase,
    TestCaseResolutionStatus {
  name: string;
  displayName: string;
  fullyQualifiedName: string;
  serviceType: string;
  description: string;
}
export interface TestCaseResultSearchSource
  extends SearchSourceBase,
    TestCaseResult {
  name: string;
  displayName: string;
  fullyQualifiedName: string;
  serviceType: string;
  description: string;
}

export interface IngestionPipelineSearchSource
  extends SearchSourceBase,
    IngestionPipeline {}

export interface DatabaseServiceSearchSource
  extends SearchSourceBase,
    DatabaseService {}
export interface MessagingServiceSearchSource
  extends SearchSourceBase,
    MessagingService {}
export interface DashboardServiceSearchSource
  extends SearchSourceBase,
    DashboardService {}
export interface PipelineServiceSearchSource
  extends SearchSourceBase,
    PipelineService {}
export interface MlModelServiceSearchSource
  extends SearchSourceBase,
    MlmodelService {}

export interface SearchServiceSearchSource
  extends SearchSourceBase,
    SearchService {}

export interface StorageServiceSearchSource
  extends SearchSourceBase,
    StorageService {}

export interface APIServiceSearchSource extends SearchSourceBase, APIService {}

export interface MetadataServiceSearchSource
  extends SearchSourceBase,
    MetadataService {}

export interface DriveServiceSearchSource
  extends SearchSourceBase,
    DriveService {}

export interface APICollectionSearchSource
  extends SearchSourceBase,
    APICollection {}

export interface APIEndpointSearchSource
  extends SearchSourceBase,
    APIEndpoint {}

export interface MetricSearchSource extends SearchSourceBase, Metric {}
export interface BusinessProcessSearchSource
  extends SearchSourceBase,
    BusinessProcess {
  /** true once published, including a published process with unpublished changes */
  published?: boolean;
  revision?: number;
  stepCount?: number;
  /** the later of the last entity update and the last draft save */
  lastEditedAt?: number;
  lastEditedBy?: string;
}

export interface DirectorySearchSource extends SearchSourceBase, Directory {}

export interface FileSearchSource extends SearchSourceBase, File {}

export interface SpreadsheetSearchSource
  extends SearchSourceBase,
    Spreadsheet {}

export interface WorksheetSearchSource extends SearchSourceBase, Worksheet {}

export interface KnowledgePageSearchSource
  extends SearchSourceBase,
    KnowledgePage {}

export interface DriveFileSearchSource extends SearchSourceBase, ContextFile {}

export type ExploreSearchSource =
  | TableSearchSource
  | DashboardSearchSource
  | MlmodelSearchSource
  | TopicSearchSource
  | PipelineSearchSource
  | ContainerSearchSource
  | GlossarySearchSource
  | QuerySearchSource
  | UserSearchSource
  | TeamSearchSource
  | TagClassSearchSource
  | StoredProcedureSearchSource
  | DashboardDataModelSearchSource
  | TestCaseSearchSource
  | DatabaseSearchSource
  | DataBaseSchemaSearchSource
  | DatabaseServiceSearchSource
  | DashboardServiceSearchSource
  | PipelineServiceSearchSource
  | MlModelServiceSearchSource
  | MessagingServiceSearchSource
  | SearchServiceSearchSource
  | StorageServiceSearchSource
  | DriveServiceSearchSource
  | DomainSearchSource
  | SearchIndexSearchSource
  | APIServiceSearchSource
  | APICollectionSearchSource
  | APIEndpointSearchSource
  | MetricSearchSource
  | BusinessProcessSearchSource
  | TableColumnSearchSource
  | KnowledgePageSearchSource;

export type SearchIndexSearchSourceMapping = {
  [SearchIndex.ALL]: TableSearchSource;
  [SearchIndex.DATA_ASSET]: TableSearchSource;
  [SearchIndex.SERVICE]: DatabaseServiceSearchSource;
  [SearchIndex.TABLE]: TableSearchSource;
  [SearchIndex.CHART]: ChartSearchSource;
  [SearchIndex.MLMODEL]: MlmodelSearchSource;
  [SearchIndex.AI_APPLICATION]: AIApplicationSearchSource;
  [SearchIndex.LLM_MODEL]: LlmModelSearchSource;
  [SearchIndex.MCP_SERVER]: McpServerSearchSource;
  [SearchIndex.MCP_EXECUTION]: SearchSourceBase & MCPExecution;
  [SearchIndex.PROMPT_TEMPLATE]: SearchSourceBase & PromptTemplate;
  [SearchIndex.AUDIT_REPORT]: AuditReportSearchSource;
  [SearchIndex.PIPELINE]: PipelineSearchSource;
  [SearchIndex.DASHBOARD]: DashboardSearchSource;
  [SearchIndex.GLOSSARY]: GlossarySearchSource;
  [SearchIndex.GLOSSARY_TERM]: GlossaryTermSearchSource;
  [SearchIndex.TEAM]: TeamSearchSource;
  [SearchIndex.USER]: UserSearchSource;
  [SearchIndex.TOPIC]: TopicSearchSource;
  [SearchIndex.TAG]: TagClassSearchSource;
  [SearchIndex.CONTAINER]: ContainerSearchSource;
  [SearchIndex.QUERY]: QuerySearchSource;
  [SearchIndex.DATA_CONTRACT]: DataContractSearchSource;
  [SearchIndex.TEST_CASE]: TestCaseSearchSource;
  [SearchIndex.DATABASE_SCHEMA]: DataBaseSchemaSearchSource;
  [SearchIndex.DATABASE]: DatabaseSearchSource;
  [SearchIndex.DATABASE_SERVICE]: DatabaseServiceSearchSource;
  [SearchIndex.DASHBOARD_SERVICE]: DashboardServiceSearchSource;
  [SearchIndex.PIPELINE_SERVICE]: PipelineServiceSearchSource;
  [SearchIndex.ML_MODEL_SERVICE]: MlModelServiceSearchSource;
  [SearchIndex.LLM_SERVICE]: SearchSourceBase & LlmService;
  [SearchIndex.MCP_SERVICE]: SearchSourceBase & MCPService;
  [SearchIndex.MESSAGING_SERVICE]: MessagingServiceSearchSource;
  [SearchIndex.SEARCH_SERVICE]: SearchServiceSearchSource;
  [SearchIndex.STORAGE_SERVICE]: StorageServiceSearchSource;
  [SearchIndex.DRIVE_SERVICE]: DriveServiceSearchSource;
  [SearchIndex.DOMAIN]: DomainSearchSource;
  [SearchIndex.SEARCH_INDEX]: SearchIndexSearchSource;
  [SearchIndex.STORED_PROCEDURE]: StoredProcedureSearchSource;
  [SearchIndex.DASHBOARD_DATA_MODEL]: DashboardDataModelSearchSource;
  [SearchIndex.DATA_PRODUCT]: DataProductSearchSource;
  [SearchIndex.TEST_SUITE]: TestSuiteSearchSource;
  [SearchIndex.INGESTION_PIPELINE]: IngestionPipelineSearchSource;
  [SearchIndex.API_SERVICE]: APIServiceSearchSource;
  [SearchIndex.METADATA_SERVICE]: MetadataServiceSearchSource;
  [SearchIndex.API_COLLECTION]: APICollectionSearchSource;
  [SearchIndex.API_ENDPOINT]: APIEndpointSearchSource;
  [SearchIndex.METRIC]: MetricSearchSource;
  [SearchIndex.BUSINESS_PROCESS]: BusinessProcessSearchSource;
  [SearchIndex.DIRECTORY]: DirectorySearchSource;
  [SearchIndex.FILE]: FileSearchSource;
  [SearchIndex.SPREADSHEET]: SpreadsheetSearchSource;
  [SearchIndex.WORKSHEET]: WorksheetSearchSource;
  [SearchIndex.COLUMN]: TableColumnSearchSource;
  [SearchIndex.KNOWLEDGE_PAGE_INDEX]: KnowledgePageSearchSource;
  [SearchIndex.DRIVE_FILE]: DriveFileSearchSource;
  [SearchIndex.MARKETPLACE]: DataProductSearchSource | DomainSearchSource;
};

export type SearchIndexValue<SI extends SearchIndex | SearchIndex[]> =
  SI extends SearchIndex[] ? SI[number] : SI;

export type SearchSourceFields<SI extends SearchIndex | SearchIndex[]> =
  KeysOfUnion<SearchIndexSearchSourceMapping[SearchIndexValue<SI>]>;

export type SearchRequest<
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI> = SearchSourceFields<SI>
> = {
  signal?: AbortSignal;
  pageNumber?: number;
  pageSize?: number;
  searchIndex?: SI;
  query?: string;
  queryFilter?: Record<string, unknown>;
  postFilter?: Record<string, unknown>;
  sortField?: string;
  sortOrder?: string;
  includeDeleted?: boolean;
  trackTotalHits?: boolean;
  explain?: boolean;
  filters?: string;
  excludeSourceFields?: string[];
  /** Pickers inside a form search every domain, not just the selected navbar domain. */
  skipDomainFilter?: boolean;
} & (
  | {
      fetchSource: true;
      includeFields?: TIncludeFields[];
    }
  | {
      fetchSource?: false;
    }
);

export type SuggestRequest<
  SI extends SearchIndex | SearchIndex[],
  TIncludeFields extends SearchSourceFields<SI>
> = {
  query?: string;
  searchIndex?: SI;
  field?: string;
} & (
  | {
      fetchSource: true;
      includeFields?: TIncludeFields[];
    }
  | {
      fetchSource: false;
    }
);

export interface SearchHitBody<SI extends SearchIndex | DataInsightIndex, T> {
  _index: SI;
  _type?: string;
  _id: string;
  _score?: number;
  _explanation?: SearchExplanation;
  highlight?: Record<string, string[]>;
  matched_queries?: string[];
  sort?: number[];
  _source: T;
}

export interface SearchExplanation {
  value: number;
  description: string;
  details?: SearchExplanation[];
}

type SearchIndexSearchHitBodyMapping<
  TIncludeFields extends KeysOfUnion<
    SearchIndexSearchSourceMapping[SearchIndex]
  >
> = {
  [SI in SearchIndex]: SearchHitBody<
    SI,
    Pick<
      SearchIndexSearchSourceMapping[SI],
      TIncludeFields & keyof SearchIndexSearchSourceMapping[SI]
    >
  >;
};

export interface SearchResponse<
  SI extends SearchIndex,
  TIncludeFields extends KeysOfUnion<
    SearchIndexSearchSourceMapping[SI]
  > = KeysOfUnion<SearchIndexSearchSourceMapping[SI]>
> {
  took?: number;
  timed_out?: boolean;
  hits: {
    total: {
      value: number;
      relation?: string;
    };
    hits: SearchIndexSearchHitBodyMapping<TIncludeFields>[SI][];
  };
  aggregations: Aggregations;
  applied_quick_filters?: QueryFilterInterface;
}

export type Aggregations = Record<string, { buckets: Bucket[] }>;

export type DataInsightSearchResponse = {
  took?: number;
  timed_out?: boolean;
  hits: {
    total: {
      value: number;
      relation?: string;
    };
    hits: SearchHitBody<
      DataInsightIndex,
      AggregatedCostAnalysisReportDataSearchSource
    >[];
  };
  aggregations: Aggregations;
};

export type AggregationType = {
  title: string;
  buckets: Bucket[];
};
export interface SuggestOption<SI extends SearchIndex, T> {
  text: string;
  _index: SI;
  _id: string;
  _source: T;
}

type SearchIndexSuggestHitBodyMapping<
  TIncludeFields extends KeysOfUnion<
    SearchIndexSearchSourceMapping[SearchIndex]
  >
> = {
  [SI in SearchIndex]: SuggestOption<
    SI,
    Pick<
      SearchIndexSearchSourceMapping[SI],
      TIncludeFields & keyof SearchIndexSearchSourceMapping[SI]
    >
  >;
};

export type SuggestResponse<
  SI extends SearchIndex,
  TIncludeFields extends KeysOfUnion<
    SearchIndexSearchSourceMapping[SI]
  > = KeysOfUnion<SearchIndexSearchSourceMapping[SI]>
> = SearchIndexSuggestHitBodyMapping<TIncludeFields>[SI][];

export type RawSuggestResponse<
  SI extends SearchIndex,
  TIncludeFields extends KeysOfUnion<
    SearchIndexSearchSourceMapping[SI]
  > = KeysOfUnion<SearchIndexSearchSourceMapping[SI]>
> = {
  suggest: {
    'metadata-suggest': Array<{
      options: SuggestResponse<SI, TIncludeFields>;
    }>;
  };
};

export type SearchSourceAlias = SearchedDataProps['data'][number]['_source'];
