/*
 *  Copyright 2025 Collate.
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
export enum ECustomizedDataAssets {
  TABLE = 'Table',
  TOPIC = 'Topic',
  DASHBOARD = 'Dashboard',
  ML_MODEL = 'Ml Model',
  PIPELINE = 'Pipeline',
  DASHBOARD_DATA_MODEL = 'Dashboard Data Model',
  API_COLLECTION = 'API Collection',
  SEARCH_INDEX = 'Search Index',
  CONTAINER = 'Container',
  DATABASE = 'Database',
  DATABASE_SCHEMA = 'Database Schema',
  STORED_PROCEDURE = 'Stored Procedure',
  API_ENDPOINT = 'API Endpoint',
}

export enum ECustomizedGovernance {
  DOMAIN = 'Domain',
  DATA_PRODUCT = 'Data Product',
  GLOSSARY = 'Glossary',
  GLOSSARY_TERM = 'Glossary Term',
}

export enum EntityTabs {
  SCHEMA = 'schema',
  SCHEMAS = 'schemas',
  ACTIVITY_FEED = 'activity_feed',
  SAMPLE_DATA = 'sample_data',
  TABLE_QUERIES = 'table_queries',
  PROFILER = 'profiler',
  LINEAGE = 'lineage',
  KNOWLEDGE_GRAPH = 'knowledge_graph',
  DBT = 'dbt',
  VIEW_DEFINITION = 'view_definition',
  SCHEMA_DEFINITION = 'schema_definition',
  CUSTOM_PROPERTIES = 'custom_properties',
  MODEL = 'model',
  FEATURES = 'features',
  TASKS = 'tasks',
  CONFIG = 'config',
  DETAILS = 'details',
  CHILDREN = 'children',
  EXECUTIONS = 'executions',
  TABLE = 'table',
  TEST_CASES = 'test-cases',
  PIPELINE = 'pipeline',
  DATA_Model = 'data-model',
  AGENTS = 'agents',
  CONNECTION = 'connection',
  SQL = 'sql',
  FIELDS = 'fields',
  SEARCH_INDEX_SETTINGS = 'search-index-settings',
  STORED_PROCEDURE = 'stored_procedure',
  CODE = 'code',
  API_COLLECTION = 'apiCollection',
  API_ENDPOINT = 'apiEndpoint',
  OVERVIEW = 'overview',
  INCIDENTS = 'incidents',
  TERMS = 'terms',
  GLOSSARY_TERMS = 'glossary_terms',
  ASSETS = 'assets',
  INPUT_OUTPUT_PORTS = 'input_output_ports',
  EXPRESSION = 'expression',
  INSIGHTS = 'insights',
  DASHBOARD = 'dashboard',
  DOCUMENTATION = 'documentation',
  DATA_PRODUCTS = 'data_products',
  SUBDOMAINS = 'subdomains',
  CONTRACT = 'contract',
  ER_DIAGRAM = 'erDiagram',
  RELATIONS_GRAPH = 'relations_graph',
  REVIEW = 'review',
  DATA_OBSERVABILITY = 'data_observability',
}

export const TABLE_DEFAULT_TABS = [
  EntityTabs.ACTIVITY_FEED,
  EntityTabs.CONTRACT,
  EntityTabs.CUSTOM_PROPERTIES,
  EntityTabs.PROFILER,
  EntityTabs.LINEAGE,
  ...(process.env.PLAYWRIGHT_IS_OSS ? [] : [EntityTabs.ER_DIAGRAM]),
  EntityTabs.TABLE_QUERIES,
  EntityTabs.SAMPLE_DATA,
  EntityTabs.SCHEMA,
  EntityTabs.VIEW_DEFINITION,
  EntityTabs.DBT,
];

export const MLMODEL_DEFAULT_TABS = [
  EntityTabs.FEATURES,
  EntityTabs.ACTIVITY_FEED,
  EntityTabs.DETAILS,
  EntityTabs.LINEAGE,
  EntityTabs.CONTRACT,
  EntityTabs.CUSTOM_PROPERTIES,
];

export const DASHBOARD_DATAMODEL_DEFAULT_TABS = [
  EntityTabs.MODEL,
  EntityTabs.ACTIVITY_FEED,
  EntityTabs.SQL,
  EntityTabs.LINEAGE,
  EntityTabs.CONTRACT,
  EntityTabs.CUSTOM_PROPERTIES,
];

export const DATABASE_SCHEMA_DEFAULT_TABS = [
  EntityTabs.TABLE,
  EntityTabs.STORED_PROCEDURE,
  EntityTabs.ACTIVITY_FEED,
  EntityTabs.CONTRACT,
  ...(process.env.PLAYWRIGHT_IS_OSS ? [] : [EntityTabs.ER_DIAGRAM]),
  EntityTabs.CUSTOM_PROPERTIES,
];
