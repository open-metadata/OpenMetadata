/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
import { describe, expect, it } from 'vitest';
import { officialTabFromParam } from '@/composables/glossaryTabs';
import {
  officialClassificationFqn,
  selectedClassificationKey,
  TAG_TAB_ALIASES,
  TagTabs,
} from './classificationTabs';

describe('classificationTabs', () => {
  it('maps official Tier FQNs to the Tier classification', () => {
    expect(officialClassificationFqn('Tier')).toBe('Tier');
    expect(officialClassificationFqn('Tier.Tier1')).toBe('Tier');
    expect(officialClassificationFqn('PII')).toBe('PII');
    expect(officialClassificationFqn('PII.Sensitive')).toBe('PII.Sensitive');
  });

  it('highlights the current classification, including a bare /tags URL', () => {
    const items = [
      { name: 'PII', fullyQualifiedName: 'PII' },
      { name: 'Tier', fullyQualifiedName: 'Tier' },
    ];
    expect(selectedClassificationKey('Tier.Tier1', items)).toBe('Tier');
    expect(selectedClassificationKey('PII', items)).toBe('PII');
    expect(selectedClassificationKey('', items)).toBe('PII');
  });

  it('rewrites leftover tag tab aliases to official keys', () => {
    expect(officialTabFromParam(undefined, TAG_TAB_ALIASES, TagTabs.OVERVIEW)).toBe('overview');
    expect(officialTabFromParam('details', TAG_TAB_ALIASES, TagTabs.OVERVIEW)).toBe('overview');
    expect(officialTabFromParam('activity', TAG_TAB_ALIASES, TagTabs.OVERVIEW)).toBe('activity_feed');
    expect(officialTabFromParam('assets', TAG_TAB_ALIASES, TagTabs.OVERVIEW)).toBe('assets');
  });
});
