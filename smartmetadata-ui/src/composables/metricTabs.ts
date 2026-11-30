/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official MetricDetailsPage tab keys (MetricDetailsClassBase
 * getMetricDetailPageTabsIds) and the official entity version path
 * (`ENTITY_VERSION_DETAILS` → `/metric/:fqn/versions/:version`).
 * Versions is a standalone official page, not a metric detail tab.
 */
export const MetricTabs = {
  OVERVIEW: 'overview',
  LINEAGE: 'lineage',
  ASSETS: 'assets',
  ACTIVITY_FEED: 'activity_feed',
  CUSTOM_PROPERTIES: 'custom_properties',
} as const;

export const METRIC_TAB_ALIASES: Record<string, string> = {
  details: MetricTabs.OVERVIEW,
  activity: MetricTabs.ACTIVITY_FEED,
  customProperties: MetricTabs.CUSTOM_PROPERTIES,
};

const OFFICIAL_METRIC_ROUTE_NAMES = new Set([
  'metric-official',
  'metric-official-tab',
  'metric-official-subtab',
]);

export function isOfficialMetricRouteName(name: unknown): boolean {
  return typeof name === 'string' && OFFICIAL_METRIC_ROUTE_NAMES.has(name);
}

export function getMetricVersionPath(fqn: string, version: string): string {
  return `/metric/${encodeURIComponent(fqn)}/versions/${encodeURIComponent(version)}`;
}
