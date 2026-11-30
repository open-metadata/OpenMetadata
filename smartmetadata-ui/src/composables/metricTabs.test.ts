/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
import { describe, expect, it } from 'vitest';
import { officialTabFromParam } from '@/composables/glossaryTabs';
import { getMetricVersionPath, METRIC_TAB_ALIASES, MetricTabs } from './metricTabs';

describe('metricTabs', () => {
  it('rewrites leftover metric tab aliases to official keys', () => {
    expect(officialTabFromParam(undefined, METRIC_TAB_ALIASES, MetricTabs.OVERVIEW)).toBe('overview');
    expect(officialTabFromParam('details', METRIC_TAB_ALIASES, MetricTabs.OVERVIEW)).toBe('overview');
    expect(officialTabFromParam('activity', METRIC_TAB_ALIASES, MetricTabs.OVERVIEW)).toBe('activity_feed');
    expect(officialTabFromParam('lineage', METRIC_TAB_ALIASES, MetricTabs.OVERVIEW)).toBe('lineage');
  });

  it('builds the official entity version path', () => {
    expect(getMetricVersionPath('kpi.mau', '0.1')).toBe('/metric/kpi.mau/versions/0.1');
  });
});
