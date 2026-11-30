/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { afterEach, describe, expect, it } from 'vitest';
import {
  BACKEND_SYNCED_KEYS,
  LEGACY_METRIC_LIST_STORAGE_KEY,
  METRIC_TABLE_PREFERENCE_KEY,
  USER_PREFERENCES_STORE_KEY,
  defaultPreferences,
  getSelectedEntityTableColumns,
  getUserPreference,
  getVisibleMetricTableColumns,
  setSelectedEntityTableColumns,
  setUserPreference,
} from './currentUserPreferences';

const ALLOWED = ['description', 'glossary', 'entityStatus', 'health', 'owners', 'tags', 'domains', 'updatedAt'] as const;
const DEFAULTS = ['description', 'glossary', 'entityStatus', 'health', 'owners'] as const;

afterEach(() => {
  localStorage.clear();
});

describe('currentUserPreferences', () => {
  it('returns official defaults when no user or no stored entry is present', () => {
    expect(getUserPreference(undefined).selectedEntityTableColumns).toEqual({});
    expect(getUserPreference('alice').selectedEntityTableColumns).toEqual({});
    expect(getVisibleMetricTableColumns('alice', ALLOWED, DEFAULTS)).toEqual([...DEFAULTS]);
  });

  it('persists selectedEntityTableColumns in the official zustand user-preferences-store document', () => {
    setSelectedEntityTableColumns('alice', METRIC_TABLE_PREFERENCE_KEY, ['owners', 'tags']);
    const raw = JSON.parse(localStorage.getItem(USER_PREFERENCES_STORE_KEY) ?? '');
    expect(raw.version).toBe(0);
    expect(raw.state.preferences.alice.selectedEntityTableColumns.metricList).toEqual([
      'owners',
      'tags',
    ]);
    expect(getSelectedEntityTableColumns('alice', METRIC_TABLE_PREFERENCE_KEY)).toEqual([
      'owners',
      'tags',
    ]);
    expect(getVisibleMetricTableColumns('alice', ALLOWED, DEFAULTS)).toEqual(['owners', 'tags']);
  });

  it('spreads official defaults over a partial stored entry', () => {
    localStorage.setItem(
      USER_PREFERENCES_STORE_KEY,
      JSON.stringify({
        state: {
          preferences: {
            alice: { selectedEntityTableColumns: { metricList: ['owners'] } },
          },
        },
        version: 0,
      }),
    );
    const prefs = getUserPreference('alice');
    expect(prefs.isSidebarCollapsed).toBe(false);
    expect(prefs.appMode).toBeNull();
    expect(prefs.globalPageSize).toBe(defaultPreferences.globalPageSize);
    expect(prefs.selectedEntityTableColumns.metricList).toEqual(['owners']);
  });

  it('does not clobber a sibling table key when writing metricList', () => {
    setSelectedEntityTableColumns('alice', 'otherList', ['name']);
    setSelectedEntityTableColumns('alice', METRIC_TABLE_PREFERENCE_KEY, ['owners']);
    const cols = getUserPreference('alice').selectedEntityTableColumns;
    expect(cols.otherList).toEqual(['name']);
    expect(cols.metricList).toEqual(['owners']);
  });

  it('is a no-op for official setUserPreference when no user name is present', () => {
    setUserPreference(undefined, {
      selectedEntityTableColumns: { metricList: ['owners'] },
    });
    expect(localStorage.getItem(USER_PREFERENCES_STORE_KEY)).toBeNull();
  });

  it('writes the pre-store raw key only when metricList is set without a user name', () => {
    setSelectedEntityTableColumns(undefined, METRIC_TABLE_PREFERENCE_KEY, ['owners']);
    expect(localStorage.getItem(USER_PREFERENCES_STORE_KEY)).toBeNull();
    expect(localStorage.getItem(LEGACY_METRIC_LIST_STORAGE_KEY)).toBe(JSON.stringify(['owners']));
    expect(getVisibleMetricTableColumns(undefined, ALLOWED, DEFAULTS)).toEqual(['owners']);
  });

  it('migrates a pre-store raw metricList key into the official store for a named user', () => {
    localStorage.setItem(LEGACY_METRIC_LIST_STORAGE_KEY, JSON.stringify(['owners']));
    expect(getVisibleMetricTableColumns('alice', ALLOWED, DEFAULTS)).toEqual(['owners']);
    const raw = JSON.parse(localStorage.getItem(USER_PREFERENCES_STORE_KEY) ?? '');
    expect(raw.state.preferences.alice.selectedEntityTableColumns.metricList).toEqual(['owners']);
  });

  it('prefers the official store over a leftover raw metricList key', () => {
    setSelectedEntityTableColumns('alice', METRIC_TABLE_PREFERENCE_KEY, ['tags']);
    localStorage.setItem(LEGACY_METRIC_LIST_STORAGE_KEY, JSON.stringify(['owners']));
    expect(getVisibleMetricTableColumns('alice', ALLOWED, DEFAULTS)).toEqual(['tags']);
  });

  it('falls back to official defaults when stored metricList ids are all unknown', () => {
    setSelectedEntityTableColumns('alice', METRIC_TABLE_PREFERENCE_KEY, ['not-a-column']);
    expect(getVisibleMetricTableColumns('alice', ALLOWED, DEFAULTS)).toEqual([...DEFAULTS]);
  });

  it('does not treat selectedEntityTableColumns as a backend-synced key', () => {
    expect([...BACKEND_SYNCED_KEYS]).toEqual(['appMode']);
  });

  it('does not write sm.userPreferences.v1', () => {
    setSelectedEntityTableColumns('alice', METRIC_TABLE_PREFERENCE_KEY, ['owners']);
    expect(localStorage.getItem('sm.userPreferences.v1')).toBeNull();
  });
});
