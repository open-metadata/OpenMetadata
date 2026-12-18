/*
 *  Copyright 2026 Collate.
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
import { nestedChildrenTestData } from '../constant/nestedColumnUpdates';

type EntityTypes = InstanceType<
  (typeof nestedChildrenTestData)[keyof typeof nestedChildrenTestData]['CreationClass']
>;

/**
 * The nested-children shape each entity response exposes under a different key.
 * Declared required so the per-type branches below can read the one key that
 * entity actually carries without a guard for the keys it never has.
 */
type NestedChildrenNode = {
  name: string;
  fullyQualifiedName?: string;
  children?: NestedChildrenNode[];
};

type NestedChildrenResponse = {
  fullyQualifiedName: string;
  columns?: NestedChildrenNode[];
  fields?: NestedChildrenNode[];
  requestSchema?: { schemaFields?: NestedChildrenNode[] };
  messageSchema?: { schemaFields?: NestedChildrenNode[] };
  dataModel?: { columns?: NestedChildrenNode[] };
};

export const getNestedColumnDetails = (type: string, data: EntityTypes) => {
  const entityData =
    data.entityResponseData as unknown as NestedChildrenResponse;
  const fqn = entityData.fullyQualifiedName;

  switch (type) {
    case 'API Endpoint': {
      const field0 = (entityData.requestSchema?.schemaFields ?? [])[0];
      const field1 = (field0.children ?? [])[0];
      const field2 = (field1.children ?? [])[0];
      return {
        level0Key:
          field0.fullyQualifiedName ?? `${fqn}.requestSchema.${field0.name}`,
        level1Key:
          field1.fullyQualifiedName ??
          `${fqn}.requestSchema.${field0.name}.${field1.name}`,
        level2Key:
          field2.fullyQualifiedName ??
          `${fqn}.requestSchema.${field0.name}.${field1.name}.${field2.name}`,
        expand: true,
      };
    }
    case 'Topic': {
      const field0 = (entityData.messageSchema?.schemaFields ?? [])[0];
      const field1 = (field0.children ?? [])[0];
      const field2 = (field1.children ?? [])[0];
      return {
        level0Key: field0.fullyQualifiedName ?? field0.name,
        level1Key: field1.fullyQualifiedName ?? field1.name,
        level2Key: field2.fullyQualifiedName ?? field2.name,
        expand: false,
      };
    }
    case 'Container': {
      const field0 = (entityData.dataModel?.columns ?? [])[3];
      const field1 = (field0.children ?? [])[0];
      const field2 = (field1.children ?? [])[0];
      return {
        level0Key: field0.fullyQualifiedName ?? `${fqn}.${field0.name}`,
        level1Key:
          field1.fullyQualifiedName ?? `${fqn}.${field0.name}.${field1.name}`,
        level2Key:
          field2.fullyQualifiedName ??
          `${fqn}.${field0.name}.${field1.name}.${field2.name}`,
        expand: true,
      };
    }
    case 'Data Model': {
      const field0 = (entityData.columns ?? [])[1];
      const field1 = (field0.children ?? [])[0];
      const field2 = (field1.children ?? [])[0];
      return {
        level0Key: field0.fullyQualifiedName ?? `${fqn}.${field0.name}`,
        level1Key:
          field1.fullyQualifiedName ?? `${fqn}.${field0.name}.${field1.name}`,
        level2Key:
          field2.fullyQualifiedName ??
          `${fqn}.${field0.name}.${field1.name}.${field2.name}`,
        expand: true,
      };
    }
    case 'File':
    case 'Worksheet': {
      const field0 = (entityData.columns ?? [])[1];
      const field1 = (field0.children ?? [])[0];
      const field2 = (field1.children ?? [])[0];
      return {
        level0Key: field0.fullyQualifiedName ?? `${fqn}.${field0.name}`,
        level1Key:
          field1.fullyQualifiedName ?? `${fqn}.${field0.name}.${field1.name}`,
        level2Key:
          field2.fullyQualifiedName ??
          `${fqn}.${field0.name}.${field1.name}.${field2.name}`,
        expand: true,
      };
    }
    case 'Search Index': {
      const field0 = (entityData.fields ?? [])[3];
      const field1 = (field0.children ?? [])[0];
      const field2 = (field1.children ?? [])[0];
      return {
        level0Key: field0.fullyQualifiedName ?? `${fqn}.${field0.name}`,
        level1Key:
          field1.fullyQualifiedName ?? `${fqn}.${field0.name}.${field1.name}`,
        level2Key:
          field2.fullyQualifiedName ??
          `${fqn}.${field0.name}.${field1.name}.${field2.name}`,
        expand: true,
      };
    }
    case 'Table': {
      const field0 = (entityData.columns ?? [])[2];
      const field1 = (field0.children ?? [])[1];
      const field2 = (field1.children ?? [])[0];
      return {
        level0Key: field0.fullyQualifiedName ?? `${fqn}.${field0.name}`,
        level1Key:
          field1.fullyQualifiedName ?? `${fqn}.${field0.name}.${field1.name}`,
        level2Key:
          field2.fullyQualifiedName ??
          `${fqn}.${field0.name}.${field1.name}.${field2.name}`,
        expand: false,
      };
    }
    default:
      return { level0Key: '', level1Key: '', level2Key: '', expand: true };
  }
};
