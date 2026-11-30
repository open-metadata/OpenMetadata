/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { describe, expect, it } from 'vitest';
import {
  GLOSSARY_TAB_ALIASES,
  GlossaryTabs,
  officialTabFromParam,
  selectedGlossaryKey,
  splitFirstFqnSegment,
} from './glossaryTabs';

describe('glossaryTabs', () => {
  it('maps leftover product tab keys to official segments', () => {
    expect(officialTabFromParam(undefined, GLOSSARY_TAB_ALIASES, GlossaryTabs.TERMS)).toBe('terms');
    expect(officialTabFromParam('relations', GLOSSARY_TAB_ALIASES, GlossaryTabs.TERMS)).toBe(
      'relations_graph',
    );
    expect(officialTabFromParam('activity', GLOSSARY_TAB_ALIASES, GlossaryTabs.TERMS)).toBe(
      'activity_feed',
    );
    expect(officialTabFromParam('review', GLOSSARY_TAB_ALIASES, GlossaryTabs.TERMS)).toBe('review');
  });

  it('uses the first quote-aware FQN segment as the selected glossary', () => {
    expect(splitFirstFqnSegment('Business.Customer')).toBe('Business');
    expect(splitFirstFqnSegment('"Finance.Terms".Revenue')).toBe('"Finance.Terms"');
    expect(
      selectedGlossaryKey('Business.Customer', [
        { fullyQualifiedName: 'Finance' },
        { fullyQualifiedName: 'Business' },
      ]),
    ).toBe('Business');
  });
});
