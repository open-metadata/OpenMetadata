/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { ENTITY_LINK_SEPARATOR } from '@/utils/entityLink';
import { getEntityName } from '@/utils/dataContract';

/** Official TASK_SANITIZE_VALUE_REGEX (constants/regex.constants.ts). */
export const TASK_SANITIZE_VALUE_REGEX = /^"|"$/g;

const FQN_SEPARATOR_CHAR = '.';

export interface TaskAssigneeOption {
  label: string;
  value: string;
  type?: string;
  name?: string;
  displayName?: string;
}

export interface TaskTagLabel {
  tagFQN: string;
  name?: string;
  displayName?: string;
  description?: string;
  source?: string;
  style?: { color?: string; iconURL?: string };
}

export interface TaskColumn {
  name?: string;
  description?: string;
  tags?: TaskTagLabel[];
  children?: TaskColumn[];
}

export interface TaskEntityRef {
  id?: string;
  name?: string;
  displayName?: string;
  fullyQualifiedName?: string;
  type?: string;
}

export interface TaskEntityData {
  id?: string;
  name?: string;
  displayName?: string;
  fullyQualifiedName?: string;
  description?: string;
  tags?: TaskTagLabel[];
  owners?: TaskEntityRef[];
  reviewers?: TaskEntityRef[];
  columns?: TaskColumn[];
  charts?: Array<TaskEntityRef & { tags?: TaskTagLabel[] }>;
  tasks?: TaskColumn[];
  mlFeatures?: TaskColumn[];
  messageSchema?: { schemaFields?: TaskColumn[] };
  dataModel?: { columns?: TaskColumn[] };
  requestSchema?: { schemaFields?: TaskColumn[] };
  responseSchema?: { schemaFields?: TaskColumn[] };
  service?: TaskEntityRef;
  database?: TaskEntityRef;
  databaseSchema?: TaskEntityRef;
  apiCollection?: TaskEntityRef;
  serviceType?: string;
}

const TASK_FIELD_CONTAINER_MAP: Record<string, string> = {
  'messageSchema.schemaFields': 'messageSchema',
  'dataModel.columns': 'dataModel',
  'requestSchema.schemaFields': 'requestSchema',
  'responseSchema.schemaFields': 'responseSchema',
};

export function getNormalizedTaskFieldContainer(field?: string | null): string | undefined {
  if (!field) {
    return undefined;
  }
  return TASK_FIELD_CONTAINER_MAP[field] ?? field;
}

export function getFormattedTaskFieldValue(value?: string | null): string | undefined {
  if (!value) {
    return undefined;
  }
  if (!value.includes('.') || /^".*"$/.test(value)) {
    return value;
  }
  return `"${value}"`;
}

/**
 * Official getTagTaskFieldPath (TaskFieldUtils.ts): a column/field path
 * when field+value are present, otherwise undefined (entity-level tags).
 */
/**
 * Official getDescriptionTaskFieldPath (TaskFieldUtils.ts): entity-level
 * descriptions use 'description'; column/field paths use the container
 * + formatted value + 'description' with ENTITY_LINK_SEPARATOR.
 */
export function getDescriptionTaskFieldPath(field?: string | null, value?: string | null): string {
  const container = getNormalizedTaskFieldContainer(field);
  const formattedValue = getFormattedTaskFieldValue(value);
  if (!container || !formattedValue) {
    return 'description';
  }
  return `${container}${ENTITY_LINK_SEPARATOR}${formattedValue}${ENTITY_LINK_SEPARATOR}description`;
}

export function getTagTaskFieldPath(field?: string | null, value?: string | null): string | undefined {
  const container = getNormalizedTaskFieldContainer(field);
  const formattedValue = getFormattedTaskFieldValue(value);
  if (!container || !formattedValue) {
    return undefined;
  }
  return `${container}.${formattedValue}`;
}

export function getEntityColumnsDetails(entityType: string, entityData: TaskEntityData): TaskColumn[] {
  switch (entityType) {
    case 'topic':
      return entityData.messageSchema?.schemaFields ?? [];
    case 'dashboard':
      return (entityData.charts ?? []).map((chart) => ({
        name: chart.name,
        tags: chart.tags,
      }));
    case 'pipeline':
      return entityData.tasks ?? [];
    case 'mlmodel':
      return entityData.mlFeatures ?? [];
    case 'container':
      return entityData.dataModel?.columns ?? [];
    case 'apiEndpoint': {
      const requestSchemaFields = entityData.requestSchema?.schemaFields ?? [];
      const responseSchemaFields = entityData.responseSchema?.schemaFields ?? [];
      return [...requestSchemaFields, ...responseSchemaFields];
    }
    default:
      return entityData.columns ?? [];
  }
}

export function getTaskFieldColumns(
  entityType: string,
  entityData: TaskEntityData,
  field?: string | null,
): TaskColumn[] {
  switch (field) {
    case 'messageSchema.schemaFields':
      return entityData.messageSchema?.schemaFields ?? [];
    case 'dataModel.columns':
      return entityData.dataModel?.columns ?? [];
    case 'requestSchema.schemaFields':
      return entityData.requestSchema?.schemaFields ?? [];
    case 'responseSchema.schemaFields':
      return entityData.responseSchema?.schemaFields ?? [];
    default:
      return getEntityColumnsDetails(entityType, entityData);
  }
}

export function getColumnObjectByPath(
  pathSegments: string[],
  columns: TaskColumn[],
  entityType: string,
  chartData: Array<{ name?: string; tags?: TaskTagLabel[] }> = [],
): { description: string; tags: TaskTagLabel[] } {
  const [currentSegment, ...remainingSegments] = pathSegments;
  const matchedColumn = columns.find((column) => column.name === currentSegment);
  if (!matchedColumn) {
    return { description: '', tags: [] };
  }
  if (remainingSegments.length === 0) {
    return {
      description: matchedColumn.description ?? '',
      tags:
        matchedColumn.tags ??
        (entityType === 'dashboard'
          ? chartData.find((item) => item.name === currentSegment)?.tags ?? []
          : []),
    };
  }
  return getColumnObjectByPath(
    remainingSegments,
    matchedColumn.children ?? [],
    entityType,
    chartData,
  );
}

/**
 * Official getEntityTableName: a dotted path stays as-is; a simple
 * column/field name is replaced with the entity display name when
 * that column is on the record.
 */
function getEntityTableName(entityType: string, sanitizeValue: string, entityData: TaskEntityData): string {
  if (sanitizeValue.includes(FQN_SEPARATOR_CHAR)) {
    return sanitizeValue;
  }
  const column = getTaskFieldColumns(entityType, entityData).find(
    (item) => item.name === sanitizeValue,
  );
  if (!column) {
    return sanitizeValue;
  }
  return getEntityName(column);
}

/**
 * Official getTaskMessage (TaskFieldUtils.ts). startMessage is the
 * official hardcoded English prefix ("Request tags" / "Update tags").
 */
export function getTaskMessage({
  value,
  entityType,
  entityData,
  field,
  startMessage,
}: {
  value: string | null;
  entityType: string;
  entityData: TaskEntityData;
  field: string | null;
  startMessage: string;
}): string {
  const sanitizeValue = value?.replaceAll(TASK_SANITIZE_VALUE_REGEX, '') ?? '';
  const entityColumnsName = field
    ? `${field}/${getEntityTableName(entityType, sanitizeValue, entityData)}`
    : '';
  return `${startMessage} for ${entityType} ${getEntityName(entityData)} ${entityColumnsName}`;
}

/** Official getTaskAssignee: reviewers first, otherwise owners. */
export function getTaskAssignee(entityData: TaskEntityData): TaskAssigneeOption[] {
  const reviewerList = entityData.reviewers ?? [];
  const ownerList = entityData.owners ?? [];
  const assignee = reviewerList.length > 0 ? reviewerList : ownerList;
  return assignee.map((item) => ({
    label: getEntityName(item),
    value: item.id || '',
    type: item.type,
    name: item.name,
    displayName: item.displayName,
  }));
}

/**
 * Official getTaskEntityFQN: a table FQN is truncated to
 * service.database.schema.table so a column-level FQN still addresses
 * the table entity.
 */
export function getTaskEntityFQN(entityType: string, fqn: string): string {
  if (entityType === 'table') {
    return fqn.split(FQN_SEPARATOR_CHAR).slice(0, 4).join(FQN_SEPARATOR_CHAR);
  }
  return fqn;
}
