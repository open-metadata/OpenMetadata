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

import { EntityType } from '../../../enums/entity.enum';
import { APICollection } from '../../../generated/entity/data/apiCollection';
import { APIEndpoint } from '../../../generated/entity/data/apiEndpoint';
import { Chart } from '../../../generated/entity/data/chart';
import { Container } from '../../../generated/entity/data/container';
import { Dashboard } from '../../../generated/entity/data/dashboard';
import { DashboardDataModel } from '../../../generated/entity/data/dashboardDataModel';
import { Database } from '../../../generated/entity/data/database';
import { DatabaseSchema } from '../../../generated/entity/data/databaseSchema';
import { Directory } from '../../../generated/entity/data/directory';
import { File } from '../../../generated/entity/data/file';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { Metric } from '../../../generated/entity/data/metric';
import { Mlmodel } from '../../../generated/entity/data/mlmodel';
import { Pipeline } from '../../../generated/entity/data/pipeline';
import { SearchIndex } from '../../../generated/entity/data/searchIndex';
import { Spreadsheet } from '../../../generated/entity/data/spreadsheet';
import { StoredProcedure } from '../../../generated/entity/data/storedProcedure';
import { Table } from '../../../generated/entity/data/table';
import { Topic } from '../../../generated/entity/data/topic';
import { Worksheet } from '../../../generated/entity/data/worksheet';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../generated/entity/domains/domain';
import { Team } from '../../../generated/entity/teams/team';
import { User } from '../../../generated/entity/teams/user';
import { EntityReference } from '../../../generated/entity/type';
import { Hyperlink } from '../../../generated/type/customProperties/complexTypes';
import { KnowledgePage } from '../../../interface/knowledge-center.interface';
import type { CustomPropertiesWidgetSettings } from './CustomPropertiesWidget/CustomPropertiesWidget.interface';

import type { AIApplication } from '../../../generated/entity/ai/aiApplication';
import type { AISkill } from '../../../generated/entity/ai/aiSkill';
import type { LlmModel } from '../../../generated/entity/ai/llmModel';
import type { MCPServer } from '../../../generated/entity/ai/mcpServer';
import type { PromptTemplate } from '../../../generated/entity/ai/promptTemplate';

export type ExtentionEntities = {
  [EntityType.AI_APPLICATION]: AIApplication;
  [EntityType.AI_SKILL]: AISkill;
  [EntityType.LLM_MODEL]: LlmModel;
  [EntityType.MCP_SERVER]: MCPServer;
  [EntityType.PROMPT_TEMPLATE]: PromptTemplate;
  [EntityType.TABLE]: Table;
  [EntityType.TOPIC]: Topic;
  [EntityType.DASHBOARD]: Dashboard;
  [EntityType.PIPELINE]: Pipeline;
  [EntityType.MLMODEL]: Mlmodel;
  [EntityType.CONTAINER]: Container;
  [EntityType.SEARCH_INDEX]: SearchIndex;
  [EntityType.STORED_PROCEDURE]: StoredProcedure;
  [EntityType.GLOSSARY_TERM]: GlossaryTerm;
  [EntityType.DATABASE]: Database;
  [EntityType.DATABASE_SCHEMA]: DatabaseSchema;
  [EntityType.DASHBOARD_DATA_MODEL]: DashboardDataModel;
  [EntityType.API_COLLECTION]: APICollection;
  [EntityType.API_ENDPOINT]: APIEndpoint;
  [EntityType.DATA_PRODUCT]: DataProduct;
  [EntityType.METRIC]: Metric;
  [EntityType.DOMAIN]: Domain;
  [EntityType.CHART]: Chart;
  [EntityType.DIRECTORY]: Directory;
  [EntityType.FILE]: File;
  [EntityType.SPREADSHEET]: Spreadsheet;
  [EntityType.WORKSHEET]: Worksheet;
  [EntityType.TEAM]: Team;
  [EntityType.USER]: User;
  [EntityType.KNOWLEDGE_PAGE]: KnowledgePage;
};

export type ExtentionEntitiesKeys = keyof ExtentionEntities;

export interface CustomPropertyProps<T extends ExtentionEntitiesKeys> {
  isVersionView?: boolean;
  entityType: T;
  hasEditAccess: boolean;
  className?: string;
  hasPermission: boolean;
  maxDataCap?: number;
  isRenderedInRightPanel?: boolean;
  /**
   * Team and user detail pages are not part of the customizable-page system, so they have
   * no GenericProvider to read the entity from. They pass it and its update handler here
   * instead; every other caller keeps using the surrounding generic context.
   */
  entityDetails?: ExtentionEntities[T];
  onEntityUpdate?: (
    updatedData: ExtentionEntities[T],
    key?: keyof ExtentionEntities[T]
  ) => Promise<void>;
  /** Persona widget settings; only read with isRenderedInRightPanel. */
  widgetSettings?: CustomPropertiesWidgetSettings;
  /** Layout id of the persona widget instance, used to hide it when empty. */
  widgetKey?: string;
}

export type TimeIntervalType = {
  start: number;
  end: number;
};

export type TableTypePropertyValueType = {
  columns: string[];
  rows: Record<string, string>[];
};

export type PropertyValueType =
  | string
  | number
  | string[]
  | EntityReference
  | EntityReference[]
  | TimeIntervalType
  | TableTypePropertyValueType
  | Hyperlink;
