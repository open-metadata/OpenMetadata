/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { defineComponent } from 'vue';
import { mount, flushPromises } from '@vue/test-utils';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getTermQuery } from '@/api/serviceSearch';
import { searchAssets } from '@/api/search';
import type { SearchPage } from '@/types/api';
import { PAGE_SIZE_MEDIUM } from '@/utils/pagination';
import {
  TEAM_FILTER,
  USER_FILTER,
  USER_TEAM_SEARCH_INDEX,
  useUserTeamOptions,
} from './useUserTeamOptions';

vi.mock('@/api/search', () => ({
  searchAssets: vi.fn(),
}));

const mockSearchAssets = vi.mocked(searchAssets);

const userPage = (...names: string[]): SearchPage => ({
  total: names.length,
  hits: names.map((name) => ({
    id: name,
    name,
    displayName: name,
    fullyQualifiedName: name,
    entityType: 'user',
  })),
  facets: [],
});

const NO_HITS: SearchPage = { total: 0, hits: [], facets: [] };

const optionLabels = (options: { label?: string }[]) => options.map((option) => option.label);

const renderHook = (scope?: string) => {
  const Comp = defineComponent({
    setup() {
      return { picker: useUserTeamOptions(scope) };
    },
    template: '<div />',
  });
  const wrapper = mount(Comp);
  return {
    get current() {
      return (wrapper.vm as unknown as { picker: ReturnType<typeof useUserTeamOptions> }).picker;
    },
    unmount: () => wrapper.unmount(),
  };
};

const renderPair = () => {
  const Comp = defineComponent({
    setup() {
      return { owners: useUserTeamOptions(), reviewers: useUserTeamOptions() };
    },
    template: '<div />',
  });
  const wrapper = mount(Comp);
  return {
    get current() {
      return wrapper.vm as unknown as {
        owners: ReturnType<typeof useUserTeamOptions>;
        reviewers: ReturnType<typeof useUserTeamOptions>;
      };
    },
    unmount: () => wrapper.unmount(),
  };
};

describe('useUserTeamOptions', () => {
  beforeEach(() => {
    mockSearchAssets.mockReset();
  });

  it('does not search until the picker is focused', async () => {
    mockSearchAssets.mockResolvedValue(NO_HITS);
    const hook = renderHook();

    expect(mockSearchAssets).not.toHaveBeenCalled();

    hook.current.onFocus();

    await vi.waitFor(() => expect(mockSearchAssets).toHaveBeenCalled());
    hook.unmount();
  });

  it('searches official USER isBot=false and TEAM teamType=Group indexes', async () => {
    mockSearchAssets.mockResolvedValue(NO_HITS);
    const hook = renderHook();
    hook.current.onFocus();
    await vi.waitFor(() => expect(mockSearchAssets).toHaveBeenCalledTimes(2));

    const calls = mockSearchAssets.mock.calls;
    const byIndex = Object.fromEntries(calls.map((call) => [call[3]?.index, call]));
    expect(byIndex[USER_TEAM_SEARCH_INDEX.user]?.[0]).toBe('');
    expect(byIndex[USER_TEAM_SEARCH_INDEX.user]?.[1]).toBe(0);
    expect(byIndex[USER_TEAM_SEARCH_INDEX.user]?.[2]).toBe(PAGE_SIZE_MEDIUM);
    expect(byIndex[USER_TEAM_SEARCH_INDEX.user]?.[3]).toMatchObject({
      index: 'user',
      query_filter: USER_FILTER,
      sortField: 'displayName.keyword',
      sortOrder: 'asc',
    });
    expect(byIndex[USER_TEAM_SEARCH_INDEX.team]?.[3]).toMatchObject({
      index: 'team',
      query_filter: TEAM_FILTER,
      sortField: 'displayName.keyword',
      sortOrder: 'asc',
    });
    expect(USER_FILTER).toBe(JSON.stringify(getTermQuery({ isBot: 'false' })));
    expect(TEAM_FILTER).toBe(
      JSON.stringify(getTermQuery({}, 'must', undefined, { matchTerms: { teamType: 'Group' } })),
    );
    hook.unmount();
  });

  it('never lets a slow, older search overwrite the results for newer input', async () => {
    let releaseUnfiltered: (() => void) | undefined;

    mockSearchAssets.mockImplementation((query, _from, _size, options) => {
      if (options?.index === USER_TEAM_SEARCH_INDEX.team) {
        return Promise.resolve(NO_HITS);
      }
      if (query === 'aaron') {
        return Promise.resolve(userPage('Aaron'));
      }

      return new Promise((resolve) => {
        releaseUnfiltered = () => resolve(userPage('Adam', 'Aaron', 'Zoe'));
      });
    });

    const hook = renderHook();
    hook.current.onFocus();
    hook.current.onSearchChange('aaron');

    await vi.waitFor(() => expect(optionLabels(hook.current.options)).toEqual(['Aaron']));

    await releaseUnfiltered?.();
    await flushPromises();

    expect(optionLabels(hook.current.options)).toEqual(['Aaron']);
    hook.unmount();
  });

  it('keeps the owners and reviewers pickers independent', async () => {
    mockSearchAssets.mockImplementation((query, _from, _size, options) => {
      if (options?.index === USER_TEAM_SEARCH_INDEX.team) {
        return Promise.resolve(NO_HITS);
      }
      return Promise.resolve(userPage(query === 'aaron' ? 'Aaron' : 'Everyone'));
    });

    const hook = renderPair();
    hook.current.owners.onFocus();
    hook.current.reviewers.onFocus();
    hook.current.owners.onSearchChange('aaron');

    await vi.waitFor(() => expect(optionLabels(hook.current.owners.options)).toEqual(['Aaron']));

    expect(optionLabels(hook.current.reviewers.options)).toEqual(['Everyone']);
    hook.unmount();
  });

  it('reports pending input and retained options while the debounced next search is unresolved', async () => {
  let finishSearch: ((value: SearchPage) => void) | undefined;
  mockSearchAssets.mockImplementation((query, _from, _size, options) => {
    if (options?.index === USER_TEAM_SEARCH_INDEX.team) {
      return Promise.resolve(NO_HITS);
    }
    if (query === 'new') {
      return new Promise((resolve) => {
        finishSearch = resolve;
      });
    }
    return Promise.resolve(userPage('Original reviewer'));
  });
  const hook = renderHook();
  hook.current.onFocus();
  await vi.waitFor(() => expect(optionLabels(hook.current.options)).toEqual(['Original reviewer']));
  hook.current.onSearchChange('new');

  expect(hook.current.isFetching).toBe(true);

  await vi.waitFor(() => expect(hook.current.isPlaceholderData).toBe(true));

  expect(optionLabels(hook.current.options)).toEqual(['Original reviewer']);

  finishSearch?.(userPage('New reviewer'));
  await vi.waitFor(() => expect(hook.current.isFetching).toBe(false));

  expect(hook.current.isPlaceholderData).toBe(false);
  expect(optionLabels(hook.current.options)).toEqual(['New reviewer']);
  hook.unmount();
  });

  it('exposes search failure and retries the same query without fabricating empty success', async () => {
  const denied = new Error('Search denied');
  mockSearchAssets.mockRejectedValue(denied);
  const hook = renderHook();
  hook.current.onFocus();
  await vi.waitFor(() => expect(hook.current.error).toBe(denied));

  expect(hook.current.isFetching).toBe(false);

  mockSearchAssets.mockImplementation((_query, _from, _size, options) =>
    Promise.resolve(options?.index === USER_TEAM_SEARCH_INDEX.team ? NO_HITS : userPage('Recovered reviewer')),
  );
  await hook.current.refetch();
  await vi.waitFor(() => expect(hook.current.error).toBeNull());

  expect(optionLabels(hook.current.options)).toEqual(['Recovered reviewer']);
  hook.unmount();
  });

  it('maps official user profile.images.image and team options without a profile avatar', async () => {
    mockSearchAssets.mockImplementation((_query, _from, _size, options) => {
      if (options?.index === USER_TEAM_SEARCH_INDEX.team) {
        return Promise.resolve({
          total: 1,
          hits: [
            {
              id: 'platform',
              name: 'platform',
              displayName: 'Platform',
              fullyQualifiedName: 'platform',
              entityType: 'team',
            },
          ],
          facets: [],
        });
      }
      return Promise.resolve({
        total: 1,
        hits: [
          {
            id: 'alice',
            name: 'alice',
            displayName: 'Alice',
            fullyQualifiedName: 'alice',
            entityType: 'user',
            profile: { images: { image: 'https://cdn.example/alice.png' } },
          },
        ],
        facets: [],
      });
    });

    const hook = renderHook();
    hook.current.onFocus();
    await vi.waitFor(() => expect(hook.current.options).toHaveLength(2));

    const alice = hook.current.options.find((option) => option.id === 'alice');
    const team = hook.current.options.find((option) => option.id === 'platform');
    expect(alice?.avatarSrc).toBe('https://cdn.example/alice.png');
    expect(alice?.initials).toBe('A');
    expect(alice?.avatarColor).toBeTruthy();
    expect(alice?.avatarBackgroundColor).toBeTruthy();
    expect(team?.avatarSrc).toBeUndefined();
    expect(team?.initials).toBeUndefined();
    expect(team?.value.type).toBe('team');
    hook.unmount();
  });

});
