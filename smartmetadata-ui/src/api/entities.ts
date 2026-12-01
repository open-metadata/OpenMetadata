/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import type { JsonPatchOp } from '@/admin/jsonPatch';
import { resolveDetailEndpoint, resolveFollowersPath, resolvePatchPath, resolveVersionsPath } from '@/catalog/entityRoutes';
import { mapTableJoins } from '@/catalog/tableJoins';
import { mapUsageSummary } from '@/catalog/usagePercentile';
import { mapTableAliases, mapTableConstraints, mapTablePartition } from '@/governance/tableWidgets';
import type { AssetDetail, EntityRef, EntityVotes, MlHyperParameter, SchemaRow, TagLabelType, TagRef } from '@/types/api';
import { mapCatalogPipelineStatus, mapPipelineTask } from './catalogPipelines';
import { apiRequest } from './client';
import { asNumber, mapEntityRefs } from './json';

function asRecord(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === 'object' ? (value as Record<string, unknown>) : null;
}

function asString(value: unknown): string {
  return typeof value === 'string' ? value : '';
}

function mapVotes(value: unknown): EntityVotes | undefined {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  return {
    upVotes: asNumber(rec.upVotes),
    downVotes: asNumber(rec.downVotes),
    upVoters: mapOwners(rec.upVoters),
    downVoters: mapOwners(rec.downVoters),
  };
}

function mapOwners(value: unknown): EntityRef[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((item) => {
    const rec = asRecord(item);
    if (!rec) {
      return [];
    }
    const name = asString(rec.displayName) || asString(rec.name) || asString(rec.fullyQualifiedName);
    const id = asString(rec.id);
    if (!name && !id) {
      return [];
    }
    return [
      {
        id: id || undefined,
        name: name || id,
        displayName: asString(rec.displayName) || undefined,
        type: asString(rec.type) || undefined,
        fullyQualifiedName: asString(rec.fullyQualifiedName) || undefined,
      },
    ];
  });
}

/**
 * The five label types the server recognizes on a tag label. Shared home
 * for both tag mappers (this file's mapTags and queries.ts mapQueryTags):
 * the two sites previously spelled the same set twice — once as a literal
 * chain here, once as a local const there — and drifted apart. Import
 * direction is safe: nothing in this file's import graph touches
 * api/queries, and queries.ts is the only other consumer.
 */
export const TAG_LABEL_TYPES: TagLabelType[] = [
  'Automated',
  'Derived',
  'Generated',
  'Manual',
  'Propagated',
];

/**
 * Maps the entity's `certification` object (`assetCertification`
 * `{tagLabel}`) through the same label mapper as `tags`. A missing or
 * FQN-less label maps to undefined (same shape as the service mapper
 * in `api/servicePageData.ts`).
 */
export function mapCertification(
  value: Record<string, unknown> | null,
): AssetDetail['certification'] {
  const tagLabel = value ? mapTags([value.tagLabel])[0] : undefined;
  return tagLabel ? { tagLabel } : undefined;
}

export function mapTags(value: unknown): TagRef[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((item) => {
    const rec = asRecord(item);
    if (!rec) {
      return [];
    }
    const tagFQN = asString(rec.tagFQN);
    const name = asString(rec.name) || tagFQN;
    const source = asString(rec.source);
    const labelType = asString(rec.labelType);
    const state = asString(rec.state);
    return name || tagFQN
      ? [
          {
            tagFQN: tagFQN || name,
            name: name || tagFQN,
            source: source === 'Glossary' || source === 'Classification' ? source : undefined,
            labelType: TAG_LABEL_TYPES.includes(labelType as TagLabelType)
              ? (labelType as TagLabelType)
              : undefined,
            // D-F2: the column write round-trip preserves a Suggested
            // label's state through the mapping, so a later edit does
            // not silently flip it to Confirmed (same validation shape
            // as labelType above).
            state: state === 'Confirmed' || state === 'Suggested' ? state : undefined,
          },
        ]
      : [];
  });
}

/**
 * Maps columns recursively: a STRUCT column's nested columns become its
 * children, following the official SchemaTable's two guards — empty children
 * are dropped rather than attached, so leaf columns never draw an expand
 * icon for an empty list. Tags, the column FQN and the positional path are
 * carried (D-F2): tags feed the Tags / Glossary Terms columns, the FQN
 * feeds the single-column PUT, and the index path feeds the PATCH group's
 * JSON Patch path for nested fields. Exported for D-2 batch 3: the
 * server-fetched column pages (Table / DataModel) are mapped with the
 * same function as the detail payload rows.
 */
export function mapColumns(value: unknown, prefix = '', path: number[] = []): SchemaRow[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((item, index) => {
    const rec = asRecord(item);
    if (!rec) {
      return [];
    }
    const name = asString(rec.name);
    if (!name) {
      return [];
    }
    const key = prefix ? `${prefix}.${name}` : name;
    const indexPath = [...path, index];
    const children = mapColumns(rec.children, key, indexPath);
    const tags = mapTags(rec.tags);
    const extension = asRecord(rec.extension);
    return [
      {
        key,
        name,
        displayName: asString(rec.displayName) || undefined,
        constraint: asString(rec.constraint) || undefined,
        dataType: asString(rec.dataTypeDisplay) || asString(rec.dataType),
        description: asString(rec.description) || undefined,
        extension: extension ?? undefined,
        children: children.length ? children : undefined,
        tags: tags.length ? tags : undefined,
        fullyQualifiedName: asString(rec.fullyQualifiedName) || undefined,
        indexPath,
      },
    ];
  });
}

/**
 * Returns a copy of `rows` with the tags of the row whose `key` matches
 * replaced by `tags` (D-F2 write回写): the match may sit at any nesting
 * depth, and only that row is touched. The replacement list is the row's
 * full tag list (both sources merged, as the official TagsContainerV2
 * sends it), never a single-source subset.
 */
export function updateSchemaRowTags(rows: SchemaRow[], key: string, tags: TagRef[]): SchemaRow[] {
  return rows.map((row) => {
    if (row.key === key) {
      return { ...row, tags: tags.length ? [...tags] : undefined };
    }
    if (row.children?.length) {
      return { ...row, children: updateSchemaRowTags(row.children, key, tags) };
    }
    return row;
  });
}

/**
 * D-2 batch 3 write-back for the PATCH group (topic / container /
 * searchIndex description + display-name writes): the same key match as
 * `updateSchemaRowTags`, merging a partial row patch instead of only
 * tags, so a successful PATCH is reflected without a refetch.
 */
export function updateSchemaRowField(
  rows: SchemaRow[],
  key: string,
  patch: Partial<SchemaRow>,
): SchemaRow[] {
  return rows.map((row) => {
    if (row.key === key) {
      return { ...row, ...patch };
    }
    if (row.children?.length) {
      return { ...row, children: updateSchemaRowField(row.children, key, patch) };
    }
    return row;
  });
}

function schemaRowsFor(entityType: string, body: Record<string, unknown>): { rows: SchemaRow[]; label: string } {
  if (entityType === 'table') {
    return { rows: mapColumns(body.columns), label: 'Columns' };
  }
  if (entityType === 'topic') {
    const schema = asRecord(body.messageSchema);
    return { rows: mapColumns(schema?.schemaFields), label: 'Schema fields' };
  }
  if (entityType === 'container') {
    const model = asRecord(body.dataModel);
    return { rows: mapColumns(model?.columns), label: 'Columns' };
  }
  if (entityType === 'searchIndex') {
    return { rows: mapColumns(body.fields), label: 'Fields' };
  }
  if (entityType === 'dashboardDataModel') {
    return { rows: mapColumns(body.columns), label: 'Columns' };
  }
  // D-TAB-2 (host lane): pin File/Worksheet detail pages request
  // `columns` in their defaultFields (FileDetailsUtils.tsx,
  // WorksheetDetailsUtils.tsx) and render them in the schema tab
  // (FileColumnsTable / WorksheetColumnsTable).
  if (entityType === 'file' || entityType === 'worksheet') {
    return { rows: mapColumns(body.columns), label: 'Columns' };
  }
  return { rows: [], label: 'Schema' };
}

function mapHyperParameters(value: unknown): MlHyperParameter[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((item) => {
    const rec = asRecord(item);
    if (!rec) {
      return [];
    }
    const name = asString(rec.name);
    if (!name) {
      return [];
    }
    return [
      {
        name,
        value: asString(rec.value) || undefined,
        description: asString(rec.description) || undefined,
      },
    ];
  });
}

function mapStoredProcedureCode(value: unknown): AssetDetail['storedProcedureCode'] {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  const language = asString(rec.language) || undefined;
  const code = asString(rec.code) || undefined;
  if (!language && !code) {
    return undefined;
  }
  return { language, code };
}

function relatedRefsFor(entityType: string, body: Record<string, unknown>): EntityRef[] {
  if (entityType === 'chart') {
    return mapEntityRefs(body.dashboards);
  }
  if (entityType === 'database') {
    return mapEntityRefs(body.databaseSchemas);
  }
  if (entityType === 'databaseSchema') {
    return mapEntityRefs(body.tables);
  }
  // D-TAB-2 (host lane): pin SpreadsheetDetailsUtils requests
  // `worksheets` in its defaultFields; the spreadsheet's worksheets are
  // the related rows of its first tab, like a directory's children.
  if (entityType === 'spreadsheet') {
    return mapEntityRefs(body.worksheets);
  }
  return mapEntityRefs(body.children);
}

function mapStringList(value: unknown): string[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.filter((item): item is string => typeof item === 'string' && item.length > 0);
}

function mapRef(value: unknown): EntityRef | undefined {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  const name = asString(rec.displayName) || asString(rec.name) || asString(rec.fullyQualifiedName);
  const id = asString(rec.id);
  if (!name && !id) {
    return undefined;
  }
  return {
    id: id || undefined,
    name: name || id,
    displayName: asString(rec.displayName) || undefined,
    type: asString(rec.type) || undefined,
    fullyQualifiedName: asString(rec.fullyQualifiedName) || undefined,
  };
}

export interface FetchAssetDetailOptions {
  /**
   * Permission-gated fields appended to the endpoint's field set (e.g.
   * `usageSummary`, only when the viewer holds VIEW_USAGE). The caller
   * decides; this function never requests a gated field on its own.
   */
  extraFields?: string[];
  /** Official version pages fetch the current entity with Include.All so a soft-deleted asset still resolves. */
  include?: 'all' | 'non-deleted' | 'deleted';
}

/**
 * Hover-prefetch cache (B2-E6, D24). Pin `ExploreSearchCard.tsx`
 * `handlePrefetch` warms the React Query cache so the click that
 * follows hits an already-populated slot; the product has no query
 * cache, so the warmed slot lives here: `prefetchAssetDetail` stores
 * the in-flight `fetchAssetDetail` promise and `fetchAssetDetail`
 * reuses it. The requested field set is part of the key on purpose —
 * pin's `tableQueryKey(fqn, fields)` rationale: a lite caller must
 * never read a heavy caller's cached body, and a detail page that
 * appends permission-gated `extraFields` must not be served the
 * prefetch's base field set. Bounded (oldest entry evicted first);
 * a failed prefetch is dropped so a later click retries for real.
 * A prefetched entry is consumed exactly once: ordinary
 * `fetchAssetDetail` calls never populate the cache, so explicit
 * refetches (after a vote, a patch, a navigation) always hit the
 * network instead of serving a stale hover snapshot.
 */
const PREFETCH_CACHE_MAX = 50;
const prefetchedAssetDetails = new Map<string, Promise<AssetDetail>>();

function prefetchCacheKey(entityType: string, fqn: string, extraFields: string[], include?: string): string {
  return [entityType, fqn, [...extraFields].sort().join(','), include ?? ''].join('\0');
}

function storePrefetched(key: string, promise: Promise<AssetDetail>): Promise<AssetDetail> {
  if (prefetchedAssetDetails.size >= PREFETCH_CACHE_MAX && !prefetchedAssetDetails.has(key)) {
    const oldest = prefetchedAssetDetails.keys().next();
    if (!oldest.done) {
      prefetchedAssetDetails.delete(oldest.value);
    }
  }
  prefetchedAssetDetails.set(key, promise);
  // A failure must not poison the slot: drop it so the click retries.
  void promise.catch(() => {
    if (prefetchedAssetDetails.get(key) === promise) {
      prefetchedAssetDetails.delete(key);
    }
  });
  return promise;
}

/**
 * Warm the detail slot for a table / dashboard / pipeline / topic FQN,
 * for a hover/focus handler. Fire-and-forget: errors are swallowed
 * (pin `prefetchTableByFqn` rationale — the user didn't ask for
 * anything, so a failed prefetch must not surface); the detail page's
 * own fetch surfaces the error if it really matters.
 */
export function prefetchAssetDetail(entityType: string, fqn: string): void {
  if (!resolveDetailEndpoint(entityType, fqn)) {
    return;
  }
  const key = prefetchCacheKey(entityType, fqn, []);
  if (!prefetchedAssetDetails.has(key)) {
    void storePrefetched(key, fetchAssetDetail(entityType, fqn)).catch(() => undefined);
  }
}

export async function fetchAssetDetail(
  entityType: string,
  fqn: string,
  options: FetchAssetDetailOptions = {},
): Promise<AssetDetail> {
  const endpoint = resolveDetailEndpoint(entityType, fqn);
  if (!endpoint) {
    throw new Error(`No Phase 1 detail endpoint for entity type "${entityType}"`);
  }
  const fields = [...endpoint.fields.split(','), ...(options.extraFields ?? [])]
    .filter((field, index, all) => field && all.indexOf(field) === index)
    .join(',');
  const extraFields = options.extraFields ?? [];
  const key = prefetchCacheKey(entityType, fqn, extraFields, options.include);
  const cached = prefetchedAssetDetails.get(key);
  if (cached) {
    // Consume-once: the warmed slot serves the click that follows the
    // hover, and no later refetch is served a stale snapshot.
    prefetchedAssetDetails.delete(key);
    return cached;
  }
  const body = await apiRequest<Record<string, unknown>>(endpoint.path, {
    query: { fields, include: options.include },
  });
  return finishAssetDetail(entityType, fqn, body);
}

function mapTableDataModel(value: unknown): AssetDetail['dataModel'] {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  const sql = asString(rec.sql) || undefined;
  const rawSql = asString(rec.rawSql) || undefined;
  const modelPath = asString(rec.path) || undefined;
  const dbtSourceProject = asString(rec.dbtSourceProject) || undefined;
  if (!sql && !rawSql && !modelPath && !dbtSourceProject) {
    return undefined;
  }
  return { sql, rawSql, path: modelPath, dbtSourceProject };
}

function mapLifeCycle(value: unknown): AssetDetail['lifeCycle'] {
  const rec = asRecord(value);
  const created = rec ? asRecord(rec.created) : null;
  const timestamp = created ? asNumber(created.timestamp) : undefined;
  if (timestamp === undefined) {
    return undefined;
  }
  return { created: { timestamp } };
}

function mapTableProfileSummary(value: unknown): AssetDetail['profile'] {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  const columnCount = asNumber(rec.columnCount);
  const rowCount = asNumber(rec.rowCount);
  if (columnCount === undefined && rowCount === undefined) {
    return undefined;
  }
  return { columnCount, rowCount };
}

function finishAssetDetail(entityType: string, fqn: string, body: Record<string, unknown>): AssetDetail {
  const schema = schemaRowsFor(entityType, body);
  const code =
    mapStoredProcedureCode(body.storedProcedureCode) ?? mapStoredProcedureCode(body.metricExpression);
  const tablePartition = mapTablePartition(body.tablePartition);
  const tableConstraints = mapTableConstraints(body.tableConstraints);
  const aliases = mapTableAliases(body.aliases);
  const partitionCount = tablePartition?.columns.length ?? 0;
  const relatedChildren = relatedRefsFor(entityType, body);
  const tasks = Array.isArray(body.tasks)
    ? body.tasks.flatMap((item) => {
        const mapped = mapPipelineTask(item);
        return mapped ? [mapped] : [];
      })
    : [];
  const pipelineStatus = mapCatalogPipelineStatus(body.pipelineStatus) ?? undefined;
  return {
    entityType,
    id: asString(body.id) || undefined,
    name: asString(body.name) || asString(body.displayName) || fqn,
    displayName: asString(body.displayName) || undefined,
    fullyQualifiedName: asString(body.fullyQualifiedName) || fqn,
    description: asString(body.description) || undefined,
    tableType: asString(body.tableType) || undefined,
    serviceType: asString(body.serviceType) || undefined,
    service: mapRef(body.service),
    database: mapRef(body.database),
    databaseSchema: mapRef(body.databaseSchema),
    // The Table schema carries no `partitions` count field, so the
    // overview count is derived from the partition columns when the
    // server sends none (a topic's own `partitions` number still wins).
    partitions:
      typeof body.partitions === 'number'
        ? body.partitions
        : entityType === 'table' && partitionCount > 0
          ? partitionCount
          : undefined,
    tablePartition,
    tableConstraints: tableConstraints.length > 0 ? tableConstraints : undefined,
    aliases: aliases.length > 0 ? aliases : undefined,
    sourceUrl: asString(body.sourceUrl) || undefined,
    scheduleInterval: asString(body.scheduleInterval) || undefined,
    pipelineState: asString(body.state) || undefined,
    project: asString(body.project) || undefined,
    dashboardType: asString(body.dashboardType) || undefined,
    chartType: asString(body.chartType) || undefined,
    metricType: asString(body.metricType) || undefined,
    unitOfMeasurement: asString(body.unitOfMeasurement) || undefined,
    customUnitOfMeasurement: asString(body.customUnitOfMeasurement) || undefined,
    granularity: asString(body.granularity) || undefined,
    dataModelType: asString(body.dataModelType) || undefined,
    algorithm: asString(body.algorithm) || undefined,
    target: asString(body.target) || undefined,
    server: asString(body.server) || undefined,
    dashboard: mapRef(body.dashboard),
    prefix: asString(body.prefix) || undefined,
    numberOfObjects: asNumber(body.numberOfObjects),
    size: asNumber(body.size),
    fileFormats: mapStringList(body.fileFormats),
    indexType: asString(body.indexType) || undefined,
    storedProcedureType: asString(body.storedProcedureType) || undefined,
    storedProcedureCode: code,
    parent: mapRef(body.parent),
    children: relatedChildren,
    charts: mapEntityRefs(body.charts),
    dataModels: mapEntityRefs(body.dataModels),
    mlFeatures: mapColumns(body.mlFeatures),
    mlFeaturesRaw: Array.isArray(body.mlFeatures) ? [...body.mlFeatures] : undefined,
    mlHyperParameters: mapHyperParameters(body.mlHyperParameters),
    tasks,
    pipelineStatus,
    owners: mapOwners(body.owners),
    followers: mapOwners(body.followers),
    votes: mapVotes(body.votes),
    tags: mapTags(body.tags),
    domains: mapOwners(body.domains),
    // D-2 batch 2: spec fields the product never requested before
    // (see BENCHMARK §9/§11). Certification maps through the same tag
    // mapper as `tags`; a missing or FQN-less label maps to undefined.
    // D-2 batch 5b: data products the asset belongs to (official
    // EntityReference list), read side for the default-panel row and
    // the DATA_PRODUCTS grid cell.
    dataProducts: mapEntityRefs(body.dataProducts),
    certification: mapCertification(asRecord(body.certification)),
    schemaRows: schema.rows,
    schemaLabel: schema.label,
    /** Topic TEXT view (pin TopicSchema `schemaText`, read-only code). */
    schemaText:
      entityType === 'topic'
        ? asString(asRecord(body.messageSchema)?.schemaText) || undefined
        : undefined,
    // P2 B5: API endpoint detail fields (entity/data/apiEndpoint.json).
    apiEndpointUrl: asString(body.endpointURL) || undefined,
    apiRequestMethod: asString(body.requestMethod) || undefined,
    apiRequestSchema: asRecord(body.requestSchema) || undefined,
    apiResponseSchema: asRecord(body.responseSchema) || undefined,
    // E-3a preview overview rows (pin DataAssetSummaryPanelUtils
    // explore-visible builders): topic sizing, drive counts/versions,
    // and the API endpoint's parent collection.
    replicationFactor: asNumber(body.replicationFactor),
    retentionSize: asNumber(body.retentionSize),
    cleanupPolicies: mapStringList(body.cleanupPolicies),
    maximumMessageSize: asNumber(body.maximumMessageSize),
    messageSchemaType: asString(asRecord(body.messageSchema)?.schemaType) || undefined,
    numberOfFiles: asNumber(body.numberOfFiles),
    numberOfSubDirectories: asNumber(body.numberOfSubDirectories),
    fileExtension: asString(body.fileExtension) || undefined,
    fileType: asString(body.fileType) || undefined,
    fileVersion: asString(body.fileVersion) || undefined,
    rowCount: asNumber(body.rowCount),
    apiCollection: mapRef(body.apiCollection),
    extension: asRecord(body.extension) || undefined,
    dataModel: mapTableDataModel(body.dataModel),
    schemaDefinition: asString(body.schemaDefinition) || undefined,
    retentionPeriod: asString(body.retentionPeriod) || undefined,
    lifeCycle: mapLifeCycle(body.lifeCycle),
    profile: mapTableProfileSummary(body.profile),
        usageSummary: mapUsageSummary(body.usageSummary),
    joins: mapTableJoins(body.joins),
    testSuite: mapRef(body.testSuite),
    relatedMetrics: mapEntityRefs(body.relatedMetrics),
    deleted: typeof body.deleted === 'boolean' ? body.deleted : undefined,
    version: typeof body.version === 'number' || typeof body.version === 'string' ? body.version : undefined,
    changeDescription: mapChangeDescription(body.changeDescription),
  };
}

export interface ChangeField {
  field?: string;
  oldValue?: unknown;
  newValue?: unknown;
}

export interface ChangeDescription {
  fieldsAdded?: ChangeField[];
  fieldsDeleted?: ChangeField[];
  fieldsUpdated?: ChangeField[];
  /** Version this change supersedes (EntityHistory previousVersion); drives the Major badge. */
  previousVersion?: string;
}

export interface EntityVersion {
  version?: number | string;
  updatedAt?: number;
  updatedBy?: string;
  changeDescription?: ChangeDescription;
  /** Present on official glossary version JSON; drives official getSummary glossary-term copy. */
  glossary?: unknown;
}

/**
 * Official EntityHistory.versions items are JSON strings
 * (`EntityRepository.listVersions` stores `pojoToJson` / `getEntityJson`).
 * Official UI does `JSON.parse(version)`. Already-parsed objects are also accepted.
 * Invalid items are dropped, never invented.
 */
export function parseEntityHistoryVersion(item: unknown): EntityVersion | undefined {
  let rec: Record<string, unknown> | undefined;
  if (typeof item === "string") {
    try {
      const parsed: unknown = JSON.parse(item);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
        rec = parsed as Record<string, unknown>;
      }
    } catch {
      return undefined;
    }
  } else if (item && typeof item === "object" && !Array.isArray(item)) {
    rec = item as Record<string, unknown>;
  }
  if (!rec) {
    return undefined;
  }
  return {
    version: typeof rec.version === "number" || typeof rec.version === "string" ? rec.version : undefined,
    updatedAt: typeof rec.updatedAt === "number" ? rec.updatedAt : undefined,
    updatedBy: typeof rec.updatedBy === "string" ? rec.updatedBy : undefined,
    changeDescription: mapChangeDescription(rec.changeDescription),
    glossary: rec.glossary,
  };
}

function mapChangeFields(value: unknown): ChangeField[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((item) => {
    const rec = asRecord(item);
    if (!rec) {
      return [];
    }
    return [
      {
        field: asString(rec.name) || asString(rec.field) || undefined,
        oldValue: rec.oldValue,
        newValue: rec.newValue,
      },
    ];
  });
}

export function mapChangeDescription(value: unknown): ChangeDescription | undefined {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  const fieldsAdded = mapChangeFields(rec.fieldsAdded);
  const fieldsDeleted = mapChangeFields(rec.fieldsDeleted);
  const fieldsUpdated = mapChangeFields(rec.fieldsUpdated);
  // The wire shape is numeric (auditLogs maps it with asNumber); the
  // interface keeps the string form the diff module parses, so coerce
  // numbers instead of dropping them the way asString would.
  const rawPrevious = rec.previousVersion;
  const previousVersion =
    typeof rawPrevious === 'number'
      ? String(rawPrevious)
      : asString(rawPrevious) || undefined;
  if (!fieldsAdded.length && !fieldsDeleted.length && !fieldsUpdated.length) {
    return previousVersion ? { fieldsAdded, fieldsDeleted, fieldsUpdated, previousVersion } : undefined;
  }
  return { fieldsAdded, fieldsDeleted, fieldsUpdated, previousVersion };
}

/**
 * Official add/remove-follower pattern, per collection:
 * PUT /v1/{collection}/{id}/followers (body: userId),
 * DELETE /v1/{collection}/{id}/followers/{userId}.
 */
export async function followAsset(entityType: string, id: string, userId: string): Promise<unknown> {
  const path = resolveFollowersPath(entityType, id);
  if (!path) {
    throw new Error(`No followers endpoint for entity type "${entityType}"`);
  }
  return apiRequest(path, { method: 'PUT', json: userId });
}

export async function unfollowAsset(entityType: string, id: string, userId: string): Promise<unknown> {
  const path = resolveFollowersPath(entityType, id);
  if (!path) {
    throw new Error(`No followers endpoint for entity type "${entityType}"`);
  }
  return apiRequest(`${path}/${encodeURIComponent(userId)}`, { method: 'DELETE' });
}

/**
 * Version history for an entity, following the official per-entity
 * /v1/{collection}/{id}/versions endpoint shape (EntityHistory.versions).
 * The caller owns the empty/error states: a backend that does not serve
 * versions must surface as an honest empty, never as invented rows.
 */
export async function listEntityVersions(entityType: string, id: string): Promise<EntityVersion[]> {
  const versionsPath = resolveVersionsPath(entityType, id);
  if (!versionsPath) {
    throw new Error(`No version endpoint for entity type "${entityType}"`);
  }
  const body = await apiRequest<Record<string, unknown>>(versionsPath);
  const versions = body.versions;
  if (!Array.isArray(versions)) {
    return [];
  }
  return versions.flatMap((item) => {
    const parsed = parseEntityHistoryVersion(item);
    return parsed ? [parsed] : [];
  });
}

/**
 * Official per-entity version snapshot: GET /v1/{collection}/{id}/versions/{version}.
 */
export async function getEntityVersion(
  entityType: string,
  id: string,
  version: string,
): Promise<AssetDetail> {
  const versionsPath = resolveVersionsPath(entityType, id);
  if (!versionsPath) {
    throw new Error(`No version endpoint for entity type "${entityType}"`);
  }
  const body = await apiRequest<Record<string, unknown>>(
    `${versionsPath}/${encodeURIComponent(version)}`,
  );
  const fqn = asString(body.fullyQualifiedName) || id;
  return finishAssetDetail(entityType, fqn, body);
}

export function patchAsset(entityType: string, id: string, patch: JsonPatchOp[]): Promise<unknown> {
  const path = resolvePatchPath(entityType, id);
  if (!path) {
    throw new Error(`No Phase 4 patch endpoint for entity type "${entityType}"`);
  }
  return apiRequest(path, {
    method: 'PATCH',
    json: patch,
    contentType: 'application/json-patch+json',
  });
}
