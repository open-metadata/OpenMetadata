/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 *
 * Official table-details helpers (TableTabsUtils, EntityDataBreadcrumbUtils,
 * DataAssetsHeader.utils getTableHeaderInfo, TableDetailsPageV1).
 */
import type { AssetDetail } from '@/types/api';
import type { EntityBreadcrumb } from '@/features/crud/types';
import {
  getEntityDetailsPath,
  getServiceDetailsPath,
  getVersionPath,
  SERVICE_CATEGORY_DATABASE_SERVICES,
} from '@/utils/fqnPaths';
import { getEntityName } from '@/utils/dataContract';
import { getPartialNameFromTableFQN } from '@/catalog/tableJoins';
import { getUsagePercentile } from '@/catalog/usagePercentile';

export interface TableDataModel {
  sql?: string;
  rawSql?: string;
  path?: string;
  dbtSourceProject?: string;
}

export interface TableLifeCycle {
  created?: { timestamp?: number };
}

export interface TableProfileSummary {
  columnCount?: number;
  rowCount?: number;
}

/** Official isDbtTabHidden (TableTabsUtils.tsx): hide unless a dbt field is set. */
export function isDbtTabHidden(asset?: AssetDetail | null): boolean {
  const dataModel = asset?.dataModel;
  return !(
    dataModel?.sql ||
    dataModel?.rawSql ||
    dataModel?.path ||
    dataModel?.dbtSourceProject
  );
}

/** Official view-definition tab: hidden when schemaDefinition is undefined. */
export function isViewDefinitionTabHidden(asset?: AssetDetail | null): boolean {
  return asset?.schemaDefinition === undefined || asset.schemaDefinition === null;
}

/** Official isViewTableType: tableType === View only (not MaterializedView). */
export function isViewTableType(asset?: AssetDetail | null): boolean {
  return asset?.tableType === 'View';
}

export function dbtSqlQuery(asset?: AssetDetail | null): string {
  return asset?.dataModel?.sql || asset?.dataModel?.rawSql || '';
}

/**
 * Official getBreadcrumbForTable (includeCurrent=false): service → database → schema.
 * The current table is the page title, not a trailing crumb.
 */
export function getBreadcrumbForTable(asset: AssetDetail): EntityBreadcrumb[] {
  const crumbs: EntityBreadcrumb[] = [];
  const serviceName = asset.service?.name;
  if (asset.service) {
    crumbs.push({
      label: getEntityName(asset.service),
      to: serviceName
        ? getServiceDetailsPath(serviceName, SERVICE_CATEGORY_DATABASE_SERVICES)
        : undefined,
    });
  }
  if (asset.database) {
    crumbs.push({
      label: getEntityName(asset.database),
      to: asset.database.fullyQualifiedName
        ? getEntityDetailsPath('database', asset.database.fullyQualifiedName)
        : undefined,
    });
  }
  if (asset.databaseSchema) {
    crumbs.push({
      label: getEntityName(asset.databaseSchema),
      to: asset.databaseSchema.fullyQualifiedName
        ? getEntityDetailsPath('databaseSchema', asset.databaseSchema.fullyQualifiedName)
        : undefined,
    });
  }
  return crumbs;
}

export interface TableHeaderExtraItem {
  label: string;
  value: string;
  testId?: string;
}

/** Official getTableHeaderInfo extraInfo (DataAssetsHeader.utils.tsx). */
export function getTableHeaderExtraInfo(
  asset: AssetDetail,
  t: HeaderTranslate,
): TableHeaderExtraItem[] {
  const items: TableHeaderExtraItem[] = [];
  if (asset.tableType) {
    items.push({ label: t('label.type'), value: asset.tableType });
  }
  const usage = usageExtraItem(asset, t);
  if (usage) {
    items.push(usage);
  }
  const columnCount = asset.profile?.columnCount ?? (asset.schemaRows?.length || undefined);
  if (columnCount) {
    items.push({ label: t('label.column-plural'), value: String(columnCount) });
  }
  const rowCount = asset.profile?.rowCount ?? asset.rowCount;
  if (rowCount) {
    items.push({ label: t('label.row-plural'), value: String(rowCount) });
  }
  const created = asset.lifeCycle?.created?.timestamp;
  if (typeof created === 'number' && created > 0) {
    items.push({
      label: t('label.created-time'),
      value: formatLifeCycleTimestamp(created),
      testId: 'table-created-time',
    });
  }
  return items;
}

export type HeaderTranslate = (key: string, values?: Record<string, unknown>) => string;

/** Official ExtraInfoLabel for usage (DataAssetsHeader.utils). Product tests pin asset-usage-percentile. */
export function usageExtraItem(asset: AssetDetail, t: HeaderTranslate): TableHeaderExtraItem | null {
  if (!asset.usageSummary) {
    return null;
  }
  return {
    label: t('label.usage'),
    value: getUsagePercentile(
      asset.usageSummary.weeklyStats?.percentileRank ?? 0,
      false,
      (key) => t(key),
    ).trim(),
    testId: 'asset-usage-percentile',
  };
}

/**
 * Official getDataAssetsHeaderInfo extraInfo for types that show usage or
 * sibling ExtraInfoLabel fields (dashboard / pipeline / mlmodel / topic).
 */
export function getAssetHeaderExtraInfo(
  entityType: string,
  asset: AssetDetail,
  t: HeaderTranslate,
): TableHeaderExtraItem[] {
  if (entityType === 'table') {
    return getTableHeaderExtraInfo(asset, t);
  }
  const items: TableHeaderExtraItem[] = [];
  if (entityType === 'dashboard') {
    if (asset.dashboardType) {
      items.push({
        label: t('label.entity-type-plural', { entity: t('label.dashboard') }),
        value: asset.dashboardType,
      });
    }
    if (asset.project) {
      items.push({ label: t('label.project'), value: asset.project });
    }
  } else if (entityType === 'pipeline') {
    if (asset.pipelineState) {
      items.push({ label: t('label.state'), value: asset.pipelineState });
    }
  } else if (entityType === 'mlmodel') {
    if (asset.algorithm) {
      items.push({ label: t('label.algorithm'), value: asset.algorithm });
    }
    if (asset.target) {
      items.push({ label: t('label.target'), value: asset.target });
    }
  } else if (entityType === 'topic') {
    if (asset.partitions) {
      items.push({ label: t('label.partition-plural'), value: String(asset.partitions) });
    }
    if (asset.replicationFactor) {
      items.push({ label: t('label.replication-factor'), value: String(asset.replicationFactor) });
    }
  }
  const usage = usageExtraItem(asset, t);
  if (usage && (entityType === 'dashboard' || entityType === 'pipeline' || entityType === 'mlmodel')) {
    items.push(usage);
  }
  return items;
}

/** Official getBreadcrumbForEntitiesWithServiceOnly (includeCurrent=false). */
export function getBreadcrumbForEntitiesWithServiceOnly(
  asset: AssetDetail,
  serviceCategory: string,
): EntityBreadcrumb[] {
  const crumbs: EntityBreadcrumb[] = [];
  if (asset.service) {
    const serviceName = asset.service.name;
    crumbs.push({
      label: getEntityName(asset.service),
      to: serviceName ? getServiceDetailsPath(serviceName, serviceCategory) : undefined,
    });
  }
  return crumbs;
}

/** Official getBreadcrumbForDatabase without the service-category settings crumb. */
export function getBreadcrumbForDatabase(asset: AssetDetail): EntityBreadcrumb[] {
  return getBreadcrumbForEntitiesWithServiceOnly(asset, SERVICE_CATEGORY_DATABASE_SERVICES);
}

/**
 * Official getBreadcrumbForDatabaseSchema (includeCurrent=false): service → database.
 * The service-category settings crumb is omitted until the product has that route owner.
 */
export function getBreadcrumbForDatabaseSchema(asset: AssetDetail): EntityBreadcrumb[] {
  const crumbs = getBreadcrumbForEntitiesWithServiceOnly(asset, SERVICE_CATEGORY_DATABASE_SERVICES);
  if (asset.database) {
    crumbs.push({
      label: getEntityName(asset.database),
      to: asset.database.fullyQualifiedName
        ? getEntityDetailsPath('database', asset.database.fullyQualifiedName)
        : undefined,
    });
  }
  return crumbs;
}

const SERVICE_ONLY_CATEGORY: Record<string, string> = {
  topic: 'messagingServices',
  dashboard: 'dashboardServices',
  dashboardDataModel: 'dashboardServices',
  chart: 'dashboardServices',
  pipeline: 'pipelineServices',
  mlmodel: 'mlmodelServices',
  searchIndex: 'searchServices',
  storedProcedure: 'databaseServices',
  container: 'storageServices',
  directory: 'driveServices',
  file: 'driveServices',
  spreadsheet: 'driveServices',
  worksheet: 'driveServices',
  apiCollection: 'apiServices',
  apiEndpoint: 'apiServices',
};

/** Official getDataAssetsHeaderInfo breadcrumbs (includeCurrent=false). */
export function getAssetHeaderBreadcrumbs(entityType: string, asset: AssetDetail): EntityBreadcrumb[] {
  if (entityType === 'table') {
    return getBreadcrumbForTable(asset);
  }
  if (entityType === 'database') {
    return getBreadcrumbForDatabase(asset);
  }
  if (entityType === 'databaseSchema') {
    return getBreadcrumbForDatabaseSchema(asset);
  }
  const category = SERVICE_ONLY_CATEGORY[entityType];
  if (category) {
    return getBreadcrumbForEntitiesWithServiceOnly(asset, category);
  }
  if (asset.service || asset.database || asset.databaseSchema) {
    return getBreadcrumbForTable(asset);
  }
  return [];
}

export function formatLifeCycleTimestamp(millis: number): string {
  return new Date(millis).toLocaleString();
}

/**
 * Official versionHandler: no-op when version is missing; otherwise
 * /{entityType}/{encodedFqn}/versions/{version}.
 */
export function tableVersionLocation(
  entityType: string,
  fqn: string,
  version: number | string | undefined | null,
): string | null {
  if (version === undefined || version === null || version === '') {
    return null;
  }
  return getVersionPath(entityType, fqn, String(version));
}

/** Official hard-delete afterDeleteAction: parent database schema. */
export function tableParentSchemaPath(tableFqn: string): string {
  const schemaFqn = getPartialNameFromTableFQN(
    tableFqn,
    ['service', 'database', 'schema'],
    '.',
  );
  return getEntityDetailsPath('databaseSchema', schemaFqn);
}

export const LINEAGE_QUERY_KEYS = ['mode', 'dir', 'depth', 'currentPage'] as const;
export const PROFILER_QUERY_KEYS = ['startTs', 'endTs', 'activeColumnFqn'] as const;

/** Official tab URLs do not keep lineage/profiler search params on other tabs. */
export function queryWithoutForeignTabParams(
  query: Record<string, unknown>,
  nextTab: string,
): Record<string, unknown> {
  const next = { ...query };
  delete next.tab;
  delete next.subTab;
  if (nextTab !== 'lineage') {
    for (const key of LINEAGE_QUERY_KEYS) {
      delete next[key];
    }
  }
  if (nextTab !== 'profiler') {
    for (const key of PROFILER_QUERY_KEYS) {
      delete next[key];
    }
  }
  return next;
}

export const ANNOUNCEMENT_ENTITY_TYPES = new Set([
  'table',
  'dashboard',
  'topic',
  'pipeline',
  'mlmodel',
  'container',
  'dashboardDataModel',
  'storedProcedure',
  'searchIndex',
  'database',
  'databaseSchema',
]);
