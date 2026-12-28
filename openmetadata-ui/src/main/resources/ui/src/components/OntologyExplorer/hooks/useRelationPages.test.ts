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

import { act, renderHook, waitFor } from '@testing-library/react';
import { getRelationPage } from '../../../rest/glossaryAPI';
import { useRelationPages } from './useRelationPages';

jest.mock('../../../rest/glossaryAPI');

const page = (ids: string[], after?: string, nextEdgeOffset?: number) => ({
  nodes: ids.map((id) => ({ id, name: id, fullyQualifiedName: id })),
  edges: [],
  paging: { total: ids.length, after },
  nextEdgeOffset,
  truncated: Boolean(nextEdgeOffset),
  nodeLimit: 100,
  edgeLimit: 200,
  truncationReason: 'NONE',
});

it('waits for user input and finishes edge pages before moving the glossary cursor', async () => {
  const api = getRelationPage as jest.Mock;
  api
    .mockResolvedValueOnce(page(['a', 'b'], 'more', 50))
    .mockResolvedValueOnce(page(['a', 'c'], 'more'))
    .mockResolvedValueOnce(page(['b', 'd']));
  const { result } = renderHook(() => useRelationPages('g', undefined));
  await waitFor(() => expect(result.current.graph?.nodes).toHaveLength(2));

  expect(api).toHaveBeenCalledTimes(1);

  await act(async () => result.current.more());

  expect(api.mock.calls[1][0]).toMatchObject({ edgeOffset: 50 });

  await act(async () => result.current.more());

  expect(api.mock.calls[2][0]).toMatchObject({ after: 'more' });
  expect(result.current.graph?.nodes.map((n) => n.id)).toEqual([
    'a',
    'b',
    'c',
    'd',
  ]);
  expect(result.current.hasMore).toBe(false);
});

it('keeps prior pages and retries the same cursor after a failed request', async () => {
  const api = getRelationPage as jest.Mock;
  api
    .mockResolvedValueOnce(page(['a'], 'cursor'))
    .mockRejectedValueOnce(new Error('timeout'))
    .mockResolvedValueOnce(page(['b']));
  const { result } = renderHook(() => useRelationPages('g'));
  await waitFor(() => expect(result.current.hasMore).toBe(true));
  await act(async () => result.current.more());

  expect(result.current.failed).toBeDefined();
  expect(result.current.graph?.nodes.map((node) => node.id)).toEqual(['a']);

  await act(async () => result.current.retry());

  expect(api).toHaveBeenLastCalledWith(
    expect.objectContaining({ after: 'cursor' }),
    expect.any(AbortSignal)
  );
  expect(result.current.graph?.nodes.map((node) => node.id)).toEqual([
    'a',
    'b',
  ]);
});

it('caps the canvas while more pages are available', async () => {
  const api = getRelationPage as jest.Mock;
  api.mockClear();
  for (let n = 0; n < 5; n++) {
    api.mockResolvedValueOnce({
      ...page(Array.from({ length: 100 }, (_, i) => String(100 * n + i))),
      paging: { total: 4000, after: String(n + 1) },
    });
  }
  const { result } = renderHook(() => useRelationPages('g'));
  await waitFor(() => expect(result.current.total).toBe(4000));

  expect(api).toHaveBeenCalledTimes(1);

  for (let i = 0; i < 4; i++) {
    await act(async () => result.current.more());
  }

  expect(result.current.graph?.nodes).toHaveLength(500);
  expect(result.current.capped).toBe(true);
});

it('discards a late response when the user switches glossaries', async () => {
  const api = getRelationPage as jest.Mock;
  let release!: (value: ReturnType<typeof page>) => void;
  const pending = new Promise((resolve) => {
    release = resolve;
  });
  api.mockReturnValueOnce(pending).mockResolvedValueOnce(page(['new']));
  const { result, rerender } = renderHook(
    (id: string) => useRelationPages(id),
    { initialProps: 'old' }
  );
  rerender('new');
  await waitFor(() => expect(result.current.graph?.nodes[0].id).toBe('new'));
  await act(async () => {
    release(page(['old']));
    await pending;
  });

  expect(result.current.graph?.nodes.map((node) => node.id)).toEqual(['new']);
});

it('keeps distinct relationship types and shared neighbors when one branch collapses', async () => {
  const api = getRelationPage as jest.Mock;
  const edge = { id: 'e', from: 'a', to: 'b', relationType: 'broader' };
  api
    .mockResolvedValueOnce({ ...page(['a', 'b']), edges: [edge] })
    .mockResolvedValueOnce({
      ...page(['a', 'b', 'c']),
      edges: [
        edge,
        { ...edge, id: 'other', relationType: 'synonym' },
        { ...edge, id: 'ac', to: 'c' },
      ],
    })
    .mockResolvedValueOnce({
      ...page(['b', 'c']),
      edges: [{ ...edge, id: 'bc', from: 'b', to: 'c' }],
    });
  const { result } = renderHook(() => useRelationPages('g'));
  await waitFor(() => expect(result.current.graph?.nodes).toHaveLength(2));
  await act(async () => result.current.expand('a'));
  await act(async () => result.current.expand('b'));

  expect(result.current.graph?.edges).toHaveLength(4);

  act(() => result.current.collapse('a'));

  expect(result.current.graph?.edges.map((e) => e.id)).toEqual(['e', 'bc']);
  expect(result.current.graph?.nodes).toHaveLength(3);
});
