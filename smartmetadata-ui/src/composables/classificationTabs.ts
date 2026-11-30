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
 * Official TagsPage / TagPage helpers (openmetadata-ui TagsPage.tsx,
 * TagPage.tsx, TagClassBase.ts, constants TIER_CATEGORY). Official
 * ClassificationDetails has no tab IA; official TagPage tabs are
 * overview / assets / activity_feed / data_observability.
 */
export const CLASSIFICATION_LIST_LIMIT = 1000;

export const TIER_CATEGORY = 'Tier';

export const TagTabs = {
  OVERVIEW: 'overview',
  ASSETS: 'assets',
  ACTIVITY_FEED: 'activity_feed',
  DATA_OBSERVABILITY: 'data_observability',
} as const;

export const TAG_TAB_ALIASES: Record<string, string> = {
  details: TagTabs.OVERVIEW,
  activity: TagTabs.ACTIVITY_FEED,
  dataObservability: TagTabs.DATA_OBSERVABILITY,
};

const OFFICIAL_TAG_ROUTE_NAMES = new Set([
  'tag-official',
  'tag-official-tab',
  'tag-official-subtab',
]);

export function isOfficialTagRouteName(name: unknown): boolean {
  return typeof name === 'string' && OFFICIAL_TAG_ROUTE_NAMES.has(name);
}

export function officialClassificationFqn(fqn: string | undefined): string {
  if (!fqn) {
    return '';
  }
  if (fqn === TIER_CATEGORY || fqn.startsWith(`${TIER_CATEGORY}.`)) {
    return TIER_CATEGORY;
  }
  return fqn;
}

export function selectedClassificationKey(
  fqn: string | undefined,
  classifications: { fullyQualifiedName?: string; name?: string }[],
): string {
  const official = officialClassificationFqn(fqn);
  if (official) {
    return official;
  }
  return classifications[0]?.fullyQualifiedName || classifications[0]?.name || '';
}
