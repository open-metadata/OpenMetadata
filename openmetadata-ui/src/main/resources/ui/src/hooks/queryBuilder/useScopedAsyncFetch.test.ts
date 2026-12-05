/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
import { act, renderHook } from '@testing-library/react';
import type { QueryBuilderRuleScopeSource } from '../../utils/queryBuilder/types';
import { useScopedAsyncFetch } from './useScopedAsyncFetch';

const scopedFetch = jest.fn();
const withScope = jest.fn(() => scopedFetch);
const fieldAsyncFetch = Object.assign(jest.fn(), { withScope });

const sourceFor = (
  queryFilter?: string,
  deleted = false
): QueryBuilderRuleScopeSource => ({
  searchIndex: ['all'] as never,
  getQueryFilter: jest.fn(() => queryFilter),
  isDeleted: () => deleted,
});

const render = (scopeSource?: QueryBuilderRuleScopeSource) =>
  renderHook(
    (props: { scopeSource?: QueryBuilderRuleScopeSource }) =>
      useScopedAsyncFetch({
        field: 'database.displayName.keyword',
        ruleId: 'r1',
        fieldAsyncFetch,
        scopeSource: props.scopeSource,
      }),
    { initialProps: { scopeSource } }
  );

describe('useScopedAsyncFetch', () => {
  beforeEach(() => {
    jest.useFakeTimers();
    withScope.mockClear();
  });

  afterEach(() => jest.useRealTimers());

  it('narrows the lookup to the constraints it is given', () => {
    const { result } = render(sourceFor('{"query":{}}', true));

    expect(result.current).toBe(scopedFetch);
    expect(withScope).toHaveBeenCalledWith({
      searchIndex: ['all'],
      field: 'database.displayName.keyword',
      queryFilter: '{"query":{}}',
      deleted: true,
    });
  });

  it('keeps the field lookup when nothing narrows the rule', () => {
    const { result } = render(sourceFor(undefined));

    expect(result.current).toBe(fieldAsyncFetch);
  });

  it('rebuilds the lookup once the constraints stop changing, not per change', () => {
    const { rerender } = render(sourceFor('{"a":1}'));

    rerender({ scopeSource: sourceFor('{"a":12}') });
    rerender({ scopeSource: sourceFor('{"a":123}') });

    expect(withScope).toHaveBeenCalledTimes(1);

    act(() => {
      jest.advanceTimersByTime(500);
    });

    expect(withScope).toHaveBeenCalledTimes(2);
    expect(withScope).toHaveBeenLastCalledWith(
      expect.objectContaining({ queryFilter: '{"a":123}' })
    );
  });

  it('does not format the tree for a field that cannot narrow', () => {
    const source = sourceFor('{"query":{}}');
    const plainFetch = jest.fn();

    const { result } = renderHook(() =>
      useScopedAsyncFetch({
        field: 'tags.tagFQN',
        ruleId: 'r1',
        fieldAsyncFetch: plainFetch,
        scopeSource: source,
      })
    );

    expect(result.current).toBe(plainFetch);
    expect(source.getQueryFilter).not.toHaveBeenCalled();
  });
});
