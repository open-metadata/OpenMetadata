/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { searchTeams } from '@/api/teams';
import { searchUsers } from '@/api/users';
import { getEntityName } from '@/utils/dataContract';
import type { TaskAssigneeOption } from '@/utils/taskField';

/**
 * Official fetchOptions (TaskAssigneeUtils.ts / getUserAndTeamSearch):
 * search the user index, or user+team, and map hits to assignee options.
 * Product searchUsers / searchTeams are the official /v1/search/query
 * index=user and index=team calls used together here.
 */
export async function fetchAssigneeOptions(
  query: string,
  options: { onlyUsers?: boolean; currentUserId?: string } = {},
): Promise<TaskAssigneeOption[]> {
  const users = await searchUsers(query, 0, 25);
  const userOptions: TaskAssigneeOption[] = users.data.map((user) => ({
    label: getEntityName(user),
    value: user.id,
    type: 'user',
    name: user.name,
    displayName: user.displayName,
  }));
  let teamOptions: TaskAssigneeOption[] = [];
  if (!options.onlyUsers) {
    const teams = await searchTeams(query, 0, 25);
    teamOptions = teams.data.map((team) => ({
      label: getEntityName(team),
      value: team.id,
      type: 'team',
      name: team.name,
      displayName: team.displayName,
    }));
  }
  return [...userOptions, ...teamOptions].filter(
    (item) => item.value && item.value !== options.currentUserId,
  );
}
