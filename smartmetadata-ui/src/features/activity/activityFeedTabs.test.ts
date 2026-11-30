/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import {
  ActivityFeedTabs,
  closedTaskCount,
  getEntityTaskCountParams,
  openTaskCount,
  resolveActivityFeedSubTab,
} from './activityFeedTabs';

describe('activityFeedTabs official helpers', () => {
  it('defaults a missing or unknown subTab to all and honors official values', () => {
    expect(resolveActivityFeedSubTab(undefined)).toBe(ActivityFeedTabs.ALL);
    expect(resolveActivityFeedSubTab('all')).toBe(ActivityFeedTabs.ALL);
    expect(resolveActivityFeedSubTab('tasks')).toBe(ActivityFeedTabs.TASKS);
    expect(resolveActivityFeedSubTab('mentions')).toBe(ActivityFeedTabs.MENTIONS);
    expect(resolveActivityFeedSubTab(['tasks'])).toBe(ActivityFeedTabs.TASKS);
    expect(resolveActivityFeedSubTab('other')).toBe(ActivityFeedTabs.ALL);
  });

  it('builds official entity getTaskCountParams', () => {
    expect(getEntityTaskCountParams('svc.db.orders')).toEqual({
      aboutEntity: 'svc.db.orders',
      view: 'entity',
    });
    expect(getEntityTaskCountParams('svc.db.orders', 'finance')).toEqual({
      aboutEntity: 'svc.db.orders',
      view: 'entity',
      domain: 'finance',
    });
  });

  it('maps official closed badge to taskCounts.completed', () => {
    expect(closedTaskCount({ open: 3, completed: 5, total: 8 })).toBe(5);
    expect(closedTaskCount({ open: 3 })).toBe(0);
    expect(openTaskCount({ open: 3, completed: 5 })).toBe(3);
    expect(openTaskCount(undefined)).toBe(0);
  });
});
