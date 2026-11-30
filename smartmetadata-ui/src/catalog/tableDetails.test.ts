/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { describe, expect, it } from 'vitest';
import type { AssetDetail } from '@/types/api';
import {
  getAssetHeaderBreadcrumbs,
  getBreadcrumbForDatabase,
  getBreadcrumbForDatabaseSchema,
  getBreadcrumbForTable,
  getTableHeaderExtraInfo,
  isDbtTabHidden,
  isViewDefinitionTabHidden,
  isViewTableType,
  queryWithoutForeignTabParams,
  tableParentSchemaPath,
  tableVersionLocation,
} from './tableDetails';

function asset(overrides: Partial<AssetDetail> = {}): AssetDetail {
  return {
    entityType: 'table',
    name: 'fact_work_order',
    fullyQualifiedName: 'svc.db.schema.fact_work_order',
    owners: [],
    tags: [],
    domains: [],
    schemaRows: [],
    schemaLabel: 'Columns',
    service: { name: 'svc', displayName: 'AetherForge MySQL (demo)', type: 'databaseService' },
    database: { name: 'db', displayName: 'default', fullyQualifiedName: 'svc.db', type: 'database' },
    databaseSchema: {
      name: 'schema',
      displayName: 'aetherforge',
      fullyQualifiedName: 'svc.db.schema',
      type: 'databaseSchema',
    },
    ...overrides,
  };
}

describe('tableDetails official helpers', () => {
  it('hides the dbt tab unless dataModel sql/rawSql/path/dbtSourceProject is set', () => {
    expect(isDbtTabHidden(asset())).toBe(true);
    expect(isDbtTabHidden(asset({ dataModel: { path: 'models/t.sql' } }))).toBe(false);
    expect(isDbtTabHidden(asset({ dataModel: { sql: 'select 1' } }))).toBe(false);
  });

  it('hides view definition when schemaDefinition is missing', () => {
    expect(isViewDefinitionTabHidden(asset())).toBe(true);
    expect(isViewDefinitionTabHidden(asset({ schemaDefinition: 'create view v as select 1' }))).toBe(
      false,
    );
  });

  it('treats only tableType View as a view (official isViewTableType)', () => {
    expect(isViewTableType(asset({ tableType: 'Regular' }))).toBe(false);
    expect(isViewTableType(asset({ tableType: 'MaterializedView' }))).toBe(false);
    expect(isViewTableType(asset({ tableType: 'View' }))).toBe(true);
  });

  it('builds service → database → schema breadcrumbs without the current table', () => {
    const crumbs = getBreadcrumbForTable(asset());
    expect(crumbs.map((c) => c.label)).toEqual(['AetherForge MySQL (demo)', 'default', 'aetherforge']);
    expect(String(crumbs[0]?.to)).toContain('/service/databaseServices/');
    expect(String(crumbs[1]?.to)).toContain('/database/');
    expect(String(crumbs[2]?.to)).toContain('/databaseSchema/');
  });

  it('builds the official version path and no-ops when version is missing', () => {
    expect(tableVersionLocation('table', 'svc.db.schema.t', undefined)).toBeNull();
    const path = tableVersionLocation('table', 'svc.db.schema.t', 0.2);
    expect(path).toContain('/table/');
    expect(path).toContain('/versions/');
    expect(path).toContain('0.2');
  });

  it('navigates hard-delete to the parent database schema', () => {
    expect(tableParentSchemaPath('svc.db.schema.t')).toBe('/databaseSchema/svc.db.schema');
  });

  it('builds official schema breadcrumbs as service → database, not the current schema', () => {
    const schema = asset({
      entityType: 'databaseSchema',
      name: 'marts',
      fullyQualifiedName: 'svc.analytics.marts',
      database: { name: 'analytics', fullyQualifiedName: 'svc.analytics', type: 'database' },
    });
    const crumbs = getBreadcrumbForDatabaseSchema(schema);
    expect(crumbs.map((c) => c.label)).toEqual(['AetherForge MySQL (demo)', 'analytics']);
    expect(getAssetHeaderBreadcrumbs('databaseSchema', schema).map((c) => c.label)).toEqual(
      ['AetherForge MySQL (demo)', 'analytics'],
    );
  });

  it('builds official database breadcrumbs as the parent service only', () => {
    const database = asset({
      entityType: 'database',
      name: 'analytics',
      fullyQualifiedName: 'svc.analytics',
    });
    expect(getBreadcrumbForDatabase(database).map((c) => c.label)).toEqual(['AetherForge MySQL (demo)']);
  });

  it('labels usage extraInfo with the official non-literal percentile and test id', () => {
    const items = getTableHeaderExtraInfo(
      asset({
        usageSummary: { weeklyStats: { percentileRank: 45 } },
      }),
      (key) => ({ 'label.usage': 'Usage', 'usage.ordinalSuffixTh': 'th', 'usage.pctile': 'pctile' }[key] ?? key),
    );
    const usage = items.find((item) => item.testId === 'asset-usage-percentile');
    expect(usage?.label).toBe('Usage');
    expect(usage?.value).toBe('45th pctile');
  });

  it('strips lineage query params when leaving the lineage tab', () => {
    const cleaned = queryWithoutForeignTabParams(
      { mode: 'impact_analysis', dir: 'Upstream', depth: '3', currentPage: '1', keep: '1' },
      'dbt',
    );
    expect(cleaned).toEqual({ keep: '1' });
    const kept = queryWithoutForeignTabParams({ mode: 'impact_analysis', dir: 'Upstream' }, 'lineage');
    expect(kept.mode).toBe('impact_analysis');
  });
});
