/*
 *  Copyright 2024 Collate.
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
import { EntityType } from '../enums/entity.enum';
import { ResourceEntity } from '../enums/permissions.enum';

// Services whose assets can be exported and updated through CSV, each at
// /services/{entityType}s/name/{fqn}/importAsync|exportAsync. Drive services have only the
// synchronous endpoints, so they are not offered here.
export const SERVICE_ENTITY_TYPES_WITH_CSV = [
  EntityType.DATABASE_SERVICE,
  EntityType.DASHBOARD_SERVICE,
  EntityType.PIPELINE_SERVICE,
  EntityType.MESSAGING_SERVICE,
  EntityType.MLMODEL_SERVICE,
  EntityType.STORAGE_SERVICE,
  EntityType.SEARCH_SERVICE,
  EntityType.API_SERVICE,
  EntityType.LLM_SERVICE,
  EntityType.MCP_SERVICE,
];

export const SUPPORTED_BULK_IMPORT_EDIT_ENTITY = [
  ResourceEntity.TABLE,
  ResourceEntity.DATABASE_SERVICE,
  ResourceEntity.DASHBOARD_SERVICE,
  ResourceEntity.PIPELINE_SERVICE,
  ResourceEntity.MESSAGING_SERVICE,
  ResourceEntity.ML_MODEL_SERVICE,
  ResourceEntity.STORAGE_SERVICE,
  ResourceEntity.SEARCH_SERVICE,
  ResourceEntity.API_SERVICE,
  ResourceEntity.LLM_SERVICE,
  ResourceEntity.MCP_SERVICE,
  ResourceEntity.DATABASE,
  ResourceEntity.DATABASE_SCHEMA,
  ResourceEntity.GLOSSARY_TERM,
  ResourceEntity.GLOSSARY,
  ResourceEntity.METRIC,
  ResourceEntity.TEST_CASE,
  ResourceEntity.CLASSIFICATION,
];

// Problems found in the browser are listed up to this many; the rest are counted.
export const CSV_UPLOAD_VISIBLE_ISSUES = 5;

export enum VALIDATION_STEP {
  UPLOAD = 0,
  EDIT_VALIDATE = 1,
  UPDATE = 2,
}

export const ENTITY_IMPORT_STEPS = [
  {
    name: 'label.upload',
    step: VALIDATION_STEP.UPLOAD,
  },
  {
    name: 'label.preview-and-validate',
    step: VALIDATION_STEP.EDIT_VALIDATE,
  },
  {
    name: 'label.import',
    step: VALIDATION_STEP.UPDATE,
  },
];

export const ENTITY_TYPE_OPTIONS = [
  {
    label: 'label.database',
    value: EntityType.DATABASE,
  },
  {
    label: 'label.database-schema',
    value: EntityType.DATABASE_SCHEMA,
  },
  {
    label: 'label.stored-procedure',
    value: EntityType.STORED_PROCEDURE,
  },
  {
    label: 'label.table',
    value: EntityType.TABLE,
  },
  {
    label: 'label.column',
    value: 'column',
  },
];
