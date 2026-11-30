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
 * Official glossary/term tab keys (openmetadata-ui enums/entity.enum.ts
 * EntityTabs, GlossaryDetails.component.tsx, GlossaryTermClassBase.ts).
 * Product leftover keys are accepted as aliases and rewritten to the
 * official URL segment.
 */
export const PAGE_SIZE_LARGE = 50;

export const GlossaryTabs = {
  TERMS: 'terms',
  REVIEW: 'review',
  RELATIONS_GRAPH: 'relations_graph',
  ACTIVITY_FEED: 'activity_feed',
} as const;

export const GlossaryTermTabs = {
  OVERVIEW: 'overview',
  GLOSSARY_TERMS: 'glossary_terms',
  ASSETS: 'assets',
  ACTIVITY_FEED: 'activity_feed',
  RELATIONS_GRAPH: 'relations_graph',
  CUSTOM_PROPERTIES: 'custom_properties',
  DATA_OBSERVABILITY: 'data_observability',
} as const;

export const GLOSSARY_TAB_ALIASES: Record<string, string> = {
  relations: GlossaryTabs.RELATIONS_GRAPH,
  activity: GlossaryTabs.ACTIVITY_FEED,
};

export const GLOSSARY_TERM_TAB_ALIASES: Record<string, string> = {
  details: GlossaryTermTabs.OVERVIEW,
  activity: GlossaryTermTabs.ACTIVITY_FEED,
  relations: GlossaryTermTabs.RELATIONS_GRAPH,
  dataObservability: GlossaryTermTabs.DATA_OBSERVABILITY,
};

const OFFICIAL_GLOSSARY_ROUTE_NAMES = new Set([
  'glossary-official',
  'glossary-official-action',
  'glossary-official-tab',
  'glossary-official-subtab',
]);

export function isOfficialGlossaryRouteName(name: unknown): boolean {
  return typeof name === 'string' && OFFICIAL_GLOSSARY_ROUTE_NAMES.has(name);
}

export function officialTabFromParam(
  tab: unknown,
  aliases: Record<string, string>,
  defaultTab: string,
): string {
  if (typeof tab !== 'string' || tab.length === 0) {
    return defaultTab;
  }
  return aliases[tab] ?? tab;
}

export function selectedGlossaryKey(fqn: string | undefined, glossaries: { fullyQualifiedName?: string }[]): string {
  if (fqn) {
    const first = splitFirstFqnSegment(fqn);
    if (first) {
      return first;
    }
  }
  return glossaries[0]?.fullyQualifiedName ?? '';
}

/** Quote-aware first FQN segment, matching official Fqn.split(...)[0]. */
export function splitFirstFqnSegment(fqn: string): string {
  let current = '';
  let quoted = false;
  for (const char of fqn) {
    if (char === '"') {
      quoted = !quoted;
      current += char;
    } else if (char === '.' && !quoted) {
      return current;
    } else {
      current += char;
    }
  }
  return current;
}
