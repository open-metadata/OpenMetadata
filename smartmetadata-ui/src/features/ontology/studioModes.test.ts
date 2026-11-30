/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import {
  computeModeTabs,
  linkedDraftId,
  readPendingStudioMode,
  studioModeFor,
} from './studioModes';

describe('studioModes', () => {
  it('builds official view / edit / query tabs and hides edit without permission', () => {
    expect(computeModeTabs(false, false).map((tab) => tab.id)).toEqual(['view', 'query']);
    expect(computeModeTabs(true, false).map((tab) => tab.id)).toEqual(['view', 'edit', 'query']);
  });

  it('adds the official AI tab only when the capability is enabled', () => {
    expect(computeModeTabs(true, true).map((tab) => tab.id)).toEqual(['view', 'edit', 'query', 'ai']);
  });

  it('opens review from a draft query and otherwise defaults to view', () => {
    expect(studioModeFor('draft-1')).toBe('review');
    expect(studioModeFor(undefined)).toBe('view');
    expect(linkedDraftId({ draft: 'd1' })).toBe('d1');
    expect(linkedDraftId({})).toBeUndefined();
  });

  it('reads a leftover edit request from history state and ignores unknown modes', () => {
    expect(readPendingStudioMode({ ontologyStudioMode: 'edit' })).toBe('edit');
    expect(readPendingStudioMode({ ontologyStudioMode: 'nope' })).toBeUndefined();
    expect(readPendingStudioMode(null)).toBeUndefined();
  });
});
