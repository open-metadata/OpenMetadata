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

export const SUPPORTED_BULK_IMPORT_EDIT_ENTITY = [
  ResourceEntity.TABLE,
  ResourceEntity.DATABASE_SERVICE,
  ResourceEntity.DATABASE,
  ResourceEntity.DATABASE_SCHEMA,
  ResourceEntity.GLOSSARY_TERM,
  ResourceEntity.GLOSSARY,
  ResourceEntity.METRIC,
  ResourceEntity.TEST_CASE,
  ResourceEntity.CLASSIFICATION,
];

// Entity types are camelCase (`databaseSchema`) but label keys are kebab-case,
// so the bulk import/edit titles look their keys up here.
export const BULK_ENTITY_LABEL_KEYS: Partial<
  Record<string, { singular: string; plural: string }>
> = {
  [EntityType.CLASSIFICATION]: {
    singular: 'label.classification',
    plural: 'label.classification-plural',
  },
  [EntityType.DATABASE]: {
    singular: 'label.database',
    plural: 'label.database-plural',
  },
  [EntityType.DATABASE_SCHEMA]: {
    singular: 'label.database-schema',
    plural: 'label.database-schema-plural',
  },
  [EntityType.DATABASE_SERVICE]: {
    singular: 'label.database-service',
    plural: 'label.database-service-plural',
  },
  [EntityType.GLOSSARY]: {
    singular: 'label.glossary',
    plural: 'label.glossary-plural',
  },
  [EntityType.GLOSSARY_TERM]: {
    singular: 'label.glossary-term',
    plural: 'label.glossary-term-plural',
  },
  [EntityType.METRIC]: {
    singular: 'label.metric',
    plural: 'label.metric-plural',
  },
  [EntityType.TABLE]: { singular: 'label.table', plural: 'label.table-plural' },
  [EntityType.TEST_CASE]: {
    singular: 'label.test-case',
    plural: 'label.test-case-plural',
  },
};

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
