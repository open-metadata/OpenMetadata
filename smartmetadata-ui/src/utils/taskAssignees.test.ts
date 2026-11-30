/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { beforeEach, describe, expect, it, vi } from 'vitest';

const searchUsers = vi.fn();
const searchTeams = vi.fn();

vi.mock('@/api/users', () => ({
  searchUsers: (...args: unknown[]) => searchUsers(...args),
}));
vi.mock('@/api/teams', () => ({
  searchTeams: (...args: unknown[]) => searchTeams(...args),
}));

import { fetchAssigneeOptions } from './taskAssignees';

describe('fetchAssigneeOptions', () => {
  beforeEach(() => {
    searchUsers.mockReset();
    searchTeams.mockReset();
    searchUsers.mockResolvedValue({
      data: [{ id: 'u1', name: 'ada', displayName: 'Ada' }],
    });
    searchTeams.mockResolvedValue({
      data: [{ id: 't1', name: 'data-stewards', displayName: 'Data Stewards' }],
    });
  });

  it('searches official user and team indexes together', async () => {
    const options = await fetchAssigneeOptions('ada');
    expect(searchUsers).toHaveBeenCalledWith('ada', 0, 25);
    expect(searchTeams).toHaveBeenCalledWith('ada', 0, 25);
    expect(options).toEqual([
      { label: 'Ada', value: 'u1', type: 'user', name: 'ada', displayName: 'Ada' },
      { label: 'Data Stewards', value: 't1', type: 'team', name: 'data-stewards', displayName: 'Data Stewards' },
    ]);
  });

  it('skips teams when onlyUsers is set and drops the current user', async () => {
    const options = await fetchAssigneeOptions('ada', { onlyUsers: true, currentUserId: 'u1' });
    expect(searchTeams).not.toHaveBeenCalled();
    expect(options).toEqual([]);
  });
});
