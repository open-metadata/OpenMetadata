/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { describe, expect, it } from 'vitest';
import {
  GOVERNANCE_ENTITY_TABS,
  governanceTabsFor,
  residualGovernanceTabs,
  supportedGovernanceTabs,
} from './governanceTabs';

describe('governanceTabs', () => {
  it('covers every tabbed governance entity with at least one supported tab', () => {
    for (const entity of Object.keys(GOVERNANCE_ENTITY_TABS)) {
      if (entity === 'classification') {
        // Official ClassificationDetails is a header + tags table, not tabs.
        expect(governanceTabsFor('classification')).toEqual([]);
        continue;
      }
      const tabs = governanceTabsFor(entity as keyof typeof GOVERNANCE_ENTITY_TABS);
      expect(tabs.length).toBeGreaterThan(0);
      expect(supportedGovernanceTabs(entity as keyof typeof GOVERNANCE_ENTITY_TABS).length).toBeGreaterThan(0);
    }
  });

  it('marks residual tabs with a reason and never leaves a supported tab with one', () => {
    for (const tabs of Object.values(GOVERNANCE_ENTITY_TABS)) {
      for (const tab of tabs) {
        if (tab.supported) {
          expect(tab.residualReason).toBeUndefined();
        } else {
          expect(tab.residualReason).toBeTruthy();
        }
      }
    }
  });

  it('uses official glossary tab keys including review', () => {
    expect(supportedGovernanceTabs('glossary').map((tab) => tab.key)).toEqual([
      'terms',
      'review',
      'relations_graph',
      'activity_feed',
    ]);
    expect(residualGovernanceTabs('glossary')).toEqual([]);
  });

  it('uses official tag tabs and has no invented disable tabs', () => {
    expect(supportedGovernanceTabs('tag').map((tab) => tab.key)).toEqual([
      'overview',
      'assets',
      'activity_feed',
      'data_observability',
    ]);
    expect(residualGovernanceTabs('tag')).toEqual([]);
    expect(governanceTabsFor('classification')).toEqual([]);
    for (const tabs of Object.values(GOVERNANCE_ENTITY_TABS)) {
      expect(tabs.map((tab) => tab.key)).not.toContain('disable');
    }
  });

  it('uses official metric tab keys and treats versions as a page not a tab', () => {
    expect(supportedGovernanceTabs('metric').map((tab) => tab.key)).toEqual([
      'overview',
      'lineage',
      'assets',
      'activity_feed',
      'custom_properties',
    ]);
    expect(residualGovernanceTabs('metric')).toEqual([]);
  });

  it('has no duplicate tab keys per entity', () => {
    for (const tabs of Object.values(GOVERNANCE_ENTITY_TABS)) {
      const keys = tabs.map((tab) => tab.key);
      expect(new Set(keys).size).toBe(keys.length);
    }
  });
});
