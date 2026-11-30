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
import { getEntityTasksPath, getRequestTagsPath, getUpdateTagsPath } from './taskNavigation';

describe('tag task navigation', () => {
  it('builds official request and update tag paths', () => {
    expect(getRequestTagsPath('table', 'svc.db.schema.orders')).toEqual({
      path: '/request-tags/table/svc.db.schema.orders',
    });
    expect(getUpdateTagsPath('table', 'svc.db.schema.orders', 'columns', 'amount')).toEqual({
      path: '/update-tags/table/svc.db.schema.orders',
      query: { field: 'columns', value: 'amount' },
    });
  });

  it('sends a successful create to the official activity-feed tasks tab', () => {
    expect(getEntityTasksPath('table', 'svc.db.schema.orders')).toBe(
      '/table/svc.db.schema.orders/activity_feed/tasks',
    );
    expect(getEntityTasksPath('glossary', 'Business')).toBe('/glossary/Business/activity_feed/tasks');
    expect(getEntityTasksPath('glossaryTerm', 'Business.Term')).toBe(
      '/glossary/Business.Term/activity_feed/tasks',
    );
  });
});
