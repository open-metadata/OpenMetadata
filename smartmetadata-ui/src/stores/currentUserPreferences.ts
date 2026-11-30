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
 * Official useCurrentUserStore persist (`user-preferences-store`).
 *
 * Official MetricListPage reads
 * `preferences.selectedEntityTableColumns['metricList']` from this
 * store. Official BACKEND_SYNCED_KEYS is only `appMode`; official
 * GET/PUT /users/{id}/preferences (UserResource +
 * api/teams/preferences/appModePreference.json) rejects any other
 * type. This module persists selectedEntityTableColumns locally in
 * the official zustand-persist document and does not call the
 * preferences API (1:1 with official MetricListPage).
 *
 * The product document `sm.userPreferences.v1` is not official and
 * is not read or written here.
 */

import { PAGE_SIZE_BASE } from '@/utils/pagination';

export const USER_PREFERENCES_STORE_KEY = 'user-preferences-store';

/** Official MetricListPage METRIC_TABLE_PREFERENCE_KEY. */
export const METRIC_TABLE_PREFERENCE_KEY = 'metricList';

/**
 * Pre-store product key: a raw JSON array was written under the official
 * table key itself. Official persist lives under USER_PREFERENCES_STORE_KEY.
 * Reads still accept this raw key once, then migrate it into the official
 * store when a user name is present.
 */
export const LEGACY_METRIC_LIST_STORAGE_KEY = 'metricList';

export interface MarketplaceRecentSearchEntry {
  term: string;
  timestamp: number;
}

export interface UserPreferences {
  isSidebarCollapsed: boolean;
  selectedEntityTableColumns: Record<string, string[]>;
  globalPageSize: number;
  recentlyViewed: unknown[];
  recentlySearched: unknown[];
  recentlyViewedQuickLinks: unknown[];
  marketplaceRecentSearches: MarketplaceRecentSearchEntry[];
  connectionsViewMode?: 'grid' | 'list';
  isNLPActive?: boolean;
  appMode: string | null;
  timeFormat?: '12h' | '24h';
  showLineageTempTables?: boolean;
}

export const defaultPreferences: UserPreferences = {
  isSidebarCollapsed: false,
  selectedEntityTableColumns: {},
  globalPageSize: PAGE_SIZE_BASE,
  recentlyViewed: [],
  recentlySearched: [],
  recentlyViewedQuickLinks: [],
  marketplaceRecentSearches: [],
  appMode: null,
};

/** Official: only appMode is backend-synced. Metrics column prefs are not. */
export const BACKEND_SYNCED_KEYS = new Set<keyof UserPreferences>(['appMode']);

interface PersistDoc {
  state: { preferences: Record<string, UserPreferences> };
  version: number;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function asStringArray(value: unknown): string[] | undefined {
  if (!Array.isArray(value)) {
    return undefined;
  }
  const items = value.filter((item): item is string => typeof item === 'string');
  return items.length === value.length ? items : undefined;
}

function mapUserPreferences(value: unknown): UserPreferences | undefined {
  if (!isRecord(value)) {
    return undefined;
  }
  const selected = isRecord(value.selectedEntityTableColumns)
    ? Object.fromEntries(
        Object.entries(value.selectedEntityTableColumns).flatMap(([key, columns]) => {
          const mapped = asStringArray(columns);
          return mapped ? [[key, mapped]] : [];
        }),
      )
    : {};
  return {
    ...defaultPreferences,
    ...value,
    selectedEntityTableColumns: selected,
    isSidebarCollapsed: value.isSidebarCollapsed === true,
    globalPageSize:
      typeof value.globalPageSize === 'number' && Number.isFinite(value.globalPageSize)
        ? value.globalPageSize
        : defaultPreferences.globalPageSize,
    recentlyViewed: Array.isArray(value.recentlyViewed) ? value.recentlyViewed : [],
    recentlySearched: Array.isArray(value.recentlySearched) ? value.recentlySearched : [],
    recentlyViewedQuickLinks: Array.isArray(value.recentlyViewedQuickLinks)
      ? value.recentlyViewedQuickLinks
      : [],
    marketplaceRecentSearches: Array.isArray(value.marketplaceRecentSearches)
      ? (value.marketplaceRecentSearches as MarketplaceRecentSearchEntry[])
      : [],
    appMode: typeof value.appMode === 'string' || value.appMode === null ? value.appMode : null,
  };
}

function emptyDoc(): PersistDoc {
  return { state: { preferences: {} }, version: 0 };
}

function readPersist(storage: Storage): PersistDoc {
  try {
    const raw = storage.getItem(USER_PREFERENCES_STORE_KEY);
    if (!raw) {
      return emptyDoc();
    }
    const parsed: unknown = JSON.parse(raw);
    if (!isRecord(parsed) || !isRecord(parsed.state) || !isRecord(parsed.state.preferences)) {
      return emptyDoc();
    }
    const preferences: Record<string, UserPreferences> = {};
    for (const [userName, entry] of Object.entries(parsed.state.preferences)) {
      const mapped = mapUserPreferences(entry);
      if (mapped) {
        preferences[userName] = mapped;
      }
    }
    return {
      state: { preferences },
      version: typeof parsed.version === 'number' ? parsed.version : 0,
    };
  } catch {
    return emptyDoc();
  }
}

function writePersist(storage: Storage, doc: PersistDoc): void {
  storage.setItem(USER_PREFERENCES_STORE_KEY, JSON.stringify(doc));
}

export function getUserPreference(userName: string | undefined, storage: Storage = window.localStorage): UserPreferences {
  if (!userName) {
    return { ...defaultPreferences, selectedEntityTableColumns: {} };
  }
  const entry = readPersist(storage).state.preferences[userName];
  return entry
    ? { ...defaultPreferences, ...entry, selectedEntityTableColumns: { ...entry.selectedEntityTableColumns } }
    : { ...defaultPreferences, selectedEntityTableColumns: {} };
}

/**
 * Official setUserPreference merge: default → existing entry → patch.
 * No-op without a user name (official setPreference).
 */
export function setUserPreference(
  userName: string | undefined,
  patch: Partial<UserPreferences>,
  storage: Storage = window.localStorage,
): void {
  if (!userName) {
    return;
  }
  const doc = readPersist(storage);
  const existing = doc.state.preferences[userName];
  doc.state.preferences[userName] = {
    ...defaultPreferences,
    ...existing,
    ...patch,
    selectedEntityTableColumns: {
      ...(patch.selectedEntityTableColumns !== undefined
        ? patch.selectedEntityTableColumns
        : (existing?.selectedEntityTableColumns ?? {})),
    },
  };
  try {
    writePersist(storage, doc);
  } catch {
    // A denied storage write leaves the in-memory caller state in place.
  }
}

function readLegacyMetricList(storage: Storage): string[] | undefined {
  try {
    const parsed: unknown = JSON.parse(storage.getItem(LEGACY_METRIC_LIST_STORAGE_KEY) ?? '');
    return asStringArray(parsed);
  } catch {
    return undefined;
  }
}

export function getSelectedEntityTableColumns(
  userName: string | undefined,
  tableKey: string,
  storage: Storage = window.localStorage,
): string[] | undefined {
  const official = getUserPreference(userName, storage).selectedEntityTableColumns[tableKey];
  if (official && official.length > 0) {
    return official;
  }
  if (tableKey !== METRIC_TABLE_PREFERENCE_KEY) {
    return official;
  }
  const legacy = readLegacyMetricList(storage);
  if (!legacy || legacy.length === 0) {
    return official;
  }
  if (userName) {
    setUserPreference(
      userName,
      {
        selectedEntityTableColumns: {
          ...getUserPreference(userName, storage).selectedEntityTableColumns,
          [tableKey]: legacy,
        },
      },
      storage,
    );
  }
  return legacy;
}

export function setSelectedEntityTableColumns(
  userName: string | undefined,
  tableKey: string,
  columns: string[],
  storage: Storage = window.localStorage,
): void {
  if (userName) {
    setUserPreference(
      userName,
      {
        selectedEntityTableColumns: {
          ...getUserPreference(userName, storage).selectedEntityTableColumns,
          [tableKey]: columns,
        },
      },
      storage,
    );
    return;
  }
  // Official setPreference is a no-op without a current user. Keep the
  // pre-store raw key as a last-resort write so a logged-out session can
  // still remember Metrics columns.
  if (tableKey === METRIC_TABLE_PREFERENCE_KEY) {
    try {
      storage.setItem(LEGACY_METRIC_LIST_STORAGE_KEY, JSON.stringify(columns));
    } catch {
      // A denied storage write leaves the in-memory caller state in place.
    }
  }
}

export function getVisibleMetricTableColumns<T extends string>(
  userName: string | undefined,
  allowed: readonly T[],
  defaults: readonly T[],
  storage: Storage = window.localStorage,
): T[] {
  const stored = getSelectedEntityTableColumns(userName, METRIC_TABLE_PREFERENCE_KEY, storage);
  if (!stored) {
    return [...defaults];
  }
  const allowedSet = new Set<string>(allowed);
  const kept = stored.filter((item): item is T => allowedSet.has(item));
  return kept.length > 0 ? kept : [...defaults];
}
