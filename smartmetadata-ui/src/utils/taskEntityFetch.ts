/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { apiRequest } from '@/api/client';
import { getDataProductByName } from '@/api/dataProducts';
import { getGlossaryByFqn } from '@/api/glossaries';
import { getGlossaryTermByFqn } from '@/api/glossaryTerms';
import { getMetricByFqn } from '@/api/metrics';
import { asRecord, asString } from '@/api/json';
import { resolveDetailEndpoint } from '@/catalog/entityRoutes';
import { getEntityName } from '@/utils/dataContract';
import { getEntityDetailsPath } from '@/utils/fqnPaths';
import type { TaskEntityData, TaskEntityRef, TaskTagLabel } from '@/utils/taskField';

export interface TaskBreadcrumbLink {
  label: string;
  to?: string;
}

function mapRef(raw: unknown): TaskEntityRef | undefined {
  const rec = asRecord(raw);
  if (!rec) {
    return undefined;
  }
  const name = asString(rec.name);
  const id = asString(rec.id);
  if (!name && !id) {
    return undefined;
  }
  return {
    id: id || undefined,
    name: name || undefined,
    displayName: asString(rec.displayName) || undefined,
    fullyQualifiedName: asString(rec.fullyQualifiedName) || undefined,
    type: asString(rec.type) || undefined,
  };
}

function mapRefs(raw: unknown): TaskEntityRef[] {
  return Array.isArray(raw) ? raw.map(mapRef).filter((item): item is TaskEntityRef => Boolean(item)) : [];
}

function mapTag(raw: unknown): TaskTagLabel | undefined {
  const rec = asRecord(raw);
  const tagFQN = asString(rec?.tagFQN) || asString(rec?.fullyQualifiedName);
  if (!rec || !tagFQN) {
    return undefined;
  }
  const style = asRecord(rec.style);
  return {
    tagFQN,
    name: asString(rec.name) || undefined,
    displayName: asString(rec.displayName) || undefined,
    description: asString(rec.description) || undefined,
    source: asString(rec.source) || undefined,
    style: style
      ? { color: asString(style.color) || undefined, iconURL: asString(style.iconURL) || undefined }
      : undefined,
  };
}

function mapTags(raw: unknown): TaskTagLabel[] {
  return Array.isArray(raw) ? raw.map(mapTag).filter((item): item is TaskTagLabel => Boolean(item)) : [];
}

function mapColumn(raw: unknown): Record<string, unknown> | undefined {
  const rec = asRecord(raw);
  if (!rec) {
    return undefined;
  }
  const children = Array.isArray(rec.children)
    ? rec.children.map(mapColumn).filter((item): item is Record<string, unknown> => Boolean(item))
    : undefined;
  return {
    name: asString(rec.name) || undefined,
    description: asString(rec.description) || undefined,
    tags: mapTags(rec.tags),
    children,
  };
}

function mapColumns(raw: unknown) {
  return Array.isArray(raw)
    ? raw.map(mapColumn).filter((item): item is Record<string, unknown> => Boolean(item))
    : [];
}

function mapEntity(raw: Record<string, unknown>): TaskEntityData {
  const messageSchema = asRecord(raw.messageSchema);
  const dataModel = asRecord(raw.dataModel);
  const requestSchema = asRecord(raw.requestSchema);
  const responseSchema = asRecord(raw.responseSchema);
  return {
    id: asString(raw.id) || undefined,
    name: asString(raw.name) || undefined,
    displayName: asString(raw.displayName) || undefined,
    fullyQualifiedName: asString(raw.fullyQualifiedName) || undefined,
    description: asString(raw.description) || undefined,
    tags: mapTags(raw.tags),
    owners: mapRefs(raw.owners),
    reviewers: mapRefs(raw.reviewers),
    columns: mapColumns(raw.columns) as TaskEntityData['columns'],
    charts: mapRefs(raw.charts).map((chart, index) => ({
      ...chart,
      tags: Array.isArray(raw.charts) ? mapTags(asRecord(raw.charts[index])?.tags) : [],
    })),
    tasks: mapColumns(raw.tasks) as TaskEntityData['tasks'],
    mlFeatures: mapColumns(raw.mlFeatures) as TaskEntityData['mlFeatures'],
    messageSchema: messageSchema
      ? { schemaFields: mapColumns(messageSchema.schemaFields) as TaskEntityData['columns'] }
      : undefined,
    dataModel: dataModel
      ? { columns: mapColumns(dataModel.columns) as TaskEntityData['columns'] }
      : undefined,
    requestSchema: requestSchema
      ? { schemaFields: mapColumns(requestSchema.schemaFields) as TaskEntityData['columns'] }
      : undefined,
    responseSchema: responseSchema
      ? { schemaFields: mapColumns(responseSchema.schemaFields) as TaskEntityData['columns'] }
      : undefined,
    service: mapRef(raw.service),
    database: mapRef(raw.database),
    databaseSchema: mapRef(raw.databaseSchema),
    apiCollection: mapRef(raw.apiCollection),
    serviceType: asString(raw.serviceType) || undefined,
  };
}

const METRIC_TASK_FIELDS = 'owners,tags';

/**
 * Official fetchEntityDetail (TaskEntityFetchUtils.ts): load the entity
 * addressed by type + FQN with the fields the tag task form needs
 * (owners, tags, reviewers, and type-specific schema/column fields).
 */
export async function fetchEntityDetail(entityType: string, entityFqn: string): Promise<TaskEntityData> {
  if (entityType === 'glossary') {
    const glossary = await getGlossaryByFqn(entityFqn);
    return {
      id: glossary.id,
      name: glossary.name,
      displayName: glossary.displayName,
      fullyQualifiedName: glossary.fullyQualifiedName,
      description: glossary.description,
      tags: (glossary.tags ?? []) as TaskTagLabel[],
      owners: (glossary.owners ?? []) as TaskEntityRef[],
      reviewers: (glossary.reviewers ?? []) as TaskEntityRef[],
    };
  }
  if (entityType === 'glossaryTerm') {
    const term = await getGlossaryTermByFqn(entityFqn);
    return {
      id: term.id,
      name: term.name,
      displayName: term.displayName,
      fullyQualifiedName: term.fullyQualifiedName,
      description: term.description,
      tags: (term.tags ?? []) as TaskTagLabel[],
      owners: (term.owners ?? []) as TaskEntityRef[],
      reviewers: (term.reviewers ?? []) as TaskEntityRef[],
    };
  }
  if (entityType === 'dataProduct') {
    const product = await getDataProductByName(entityFqn);
    return {
      id: product.id,
      name: product.name,
      displayName: product.displayName,
      fullyQualifiedName: product.fullyQualifiedName,
      description: product.description,
      tags: (product.tags ?? []) as TaskTagLabel[],
      owners: (product.owners ?? []) as TaskEntityRef[],
    };
  }
  if (entityType === 'metric') {
    const metric = await getMetricByFqn(entityFqn, METRIC_TASK_FIELDS);
    return {
      id: metric.id,
      name: metric.name,
      displayName: metric.displayName,
      fullyQualifiedName: metric.fullyQualifiedName,
      description: metric.description,
      tags: (metric.tags ?? []) as TaskTagLabel[],
      owners: (metric.owners ?? []) as TaskEntityRef[],
    };
  }

  const spec = resolveDetailEndpoint(entityType, entityFqn);
  if (!spec) {
    throw new Error(`Unsupported entity type for a tag task: ${entityType}`);
  }
  const fields = spec.fields.includes('reviewers') ? spec.fields : `${spec.fields},reviewers`;
  const raw = await apiRequest<Record<string, unknown>>(spec.path, { query: { fields } });
  const mapped = mapEntity(raw);
  if (!mapped.id && !mapped.name) {
    throw new Error('Entity response was missing id and name');
  }
  return mapped;
}

/**
 * Official getBreadCrumbList, reduced to the trail the tag-task form
 * shows: service / parent / entity (or the glossary / metrics list).
 * Links use official entity detail paths.
 */
export function getBreadCrumbList(entityData: TaskEntityData, entityType: string): TaskBreadcrumbLink[] {
  const active: TaskBreadcrumbLink = {
    label: getEntityName(entityData),
    to: entityData.fullyQualifiedName
      ? entityType === 'glossary' || entityType === 'glossaryTerm'
        ? `/glossary/${encodeURIComponent(entityData.fullyQualifiedName)}`
        : getEntityDetailsPath(entityType, entityData.fullyQualifiedName)
      : undefined,
  };
  if (entityType === 'glossary' || entityType === 'glossaryTerm') {
    return [{ label: 'Glossary', to: '/glossary' }, active];
  }
  if (entityType === 'metric') {
    return [{ label: 'Metrics', to: '/metrics' }, { label: getEntityName(entityData) }];
  }
  if (entityType === 'dataProduct') {
    return [{ label: 'Data Products', to: '/dataProduct' }, active];
  }

  const crumbs: TaskBreadcrumbLink[] = [];
  if (entityData.service?.name || entityData.service?.displayName) {
    // Official links the service via getServiceDetailsPath(category).
    // Category is not always on the entity record, so the label stays
    // and the link is omitted rather than inventing a category path.
    crumbs.push({ label: getEntityName(entityData.service) });
  }
  if (entityData.database?.fullyQualifiedName) {
    crumbs.push({
      label: getEntityName(entityData.database),
      to: getEntityDetailsPath('database', entityData.database.fullyQualifiedName),
    });
  }
  if (entityData.databaseSchema?.fullyQualifiedName) {
    crumbs.push({
      label: getEntityName(entityData.databaseSchema),
      to: getEntityDetailsPath('databaseSchema', entityData.databaseSchema.fullyQualifiedName),
    });
  }
  if (entityData.apiCollection?.fullyQualifiedName) {
    crumbs.push({
      label: getEntityName(entityData.apiCollection),
      to: getEntityDetailsPath('apiCollection', entityData.apiCollection.fullyQualifiedName),
    });
  }
  crumbs.push(active);
  return crumbs;
}
