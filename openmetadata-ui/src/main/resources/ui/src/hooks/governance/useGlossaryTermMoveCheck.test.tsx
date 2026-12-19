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
import {
  GlossaryTermMoveCheck,
  MoveProblemKind,
} from '../../generated/api/data/glossaryTermMoveCheck';
import { checkGlossaryTermMove } from '../../rest/glossaryAPI';
import {
  isGlossaryTermMoveBlocked,
  useGlossaryTermMoveCheck,
} from './useGlossaryTermMoveCheck';

jest.mock('../../rest/glossaryAPI', () => ({
  checkGlossaryTermMove: jest.fn(),
}));

const mockCheck = checkGlossaryTermMove as jest.Mock;

const PARENT_A = { id: 'a', type: 'glossaryTerm' };
const PARENT_B = { id: 'b', type: 'glossary' };

const deferred = () => {
  let resolve!: (value: GlossaryTermMoveCheck) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<GlossaryTermMoveCheck>((res, rej) => {
    resolve = res;
    reject = rej;
  });

  return { promise, resolve, reject };
};

const BLOCKED: GlossaryTermMoveCheck = {
  problems: [
    {
      term: 'G.T',
      property: 'owner',
      kind: MoveProblemKind.ValueNotCovered,
    },
  ],
  total: 1,
};

describe('useGlossaryTermMoveCheck', () => {
  beforeEach(() => jest.clearAllMocks());

  it('is idle and calls nothing until a parent is chosen', () => {
    const { result } = renderHook(() =>
      useGlossaryTermMoveCheck('term-id', undefined)
    );

    expect(result.current).toEqual({ status: 'idle' });
    expect(isGlossaryTermMoveBlocked(result.current)).toBe(false);
    expect(mockCheck).not.toHaveBeenCalled();
  });

  it('checks while the request is open, then allows an empty problem list', async () => {
    const request = deferred();
    mockCheck.mockReturnValue(request.promise);
    const { result } = renderHook(() =>
      useGlossaryTermMoveCheck('term-id', PARENT_A)
    );

    expect(result.current.status).toBe('checking');
    expect(isGlossaryTermMoveBlocked(result.current)).toBe(true);
    expect(mockCheck).toHaveBeenCalledWith('term-id', PARENT_A);

    await act(async () => request.resolve({ problems: [], total: 0 }));

    expect(result.current).toEqual({ status: 'allowed' });
    expect(isGlossaryTermMoveBlocked(result.current)).toBe(false);
  });

  it('blocks the move when problems come back', async () => {
    mockCheck.mockResolvedValue(BLOCKED);
    const { result } = renderHook(() =>
      useGlossaryTermMoveCheck('term-id', PARENT_A)
    );

    await waitFor(() => expect(result.current.status).toBe('blocked'));

    expect(result.current).toEqual({ status: 'blocked', check: BLOCKED });
    expect(isGlossaryTermMoveBlocked(result.current)).toBe(true);
  });

  it('ignores the response for a parent that is no longer chosen', async () => {
    const first = deferred();
    const second = deferred();
    mockCheck
      .mockReturnValueOnce(first.promise)
      .mockReturnValueOnce(second.promise);
    const { result, rerender } = renderHook(
      ({ parent }) => useGlossaryTermMoveCheck('term-id', parent),
      { initialProps: { parent: PARENT_A } }
    );
    rerender({ parent: PARENT_B });

    await act(async () => second.resolve({ problems: [], total: 0 }));
    await act(async () => first.resolve(BLOCKED));

    expect(result.current).toEqual({ status: 'allowed' });
  });

  it('goes back to checking as soon as the parent changes', async () => {
    mockCheck.mockResolvedValueOnce({ problems: [], total: 0 });
    const { result, rerender } = renderHook(
      ({ parent }) => useGlossaryTermMoveCheck('term-id', parent),
      { initialProps: { parent: PARENT_A } }
    );
    await waitFor(() => expect(result.current.status).toBe('allowed'));
    mockCheck.mockReturnValueOnce(new Promise(() => undefined));

    rerender({ parent: PARENT_B });

    expect(result.current.status).toBe('checking');
  });

  it.each([400, 403])(
    'keeps the move blocked when the check is refused with %s',
    async (status) => {
      mockCheck.mockRejectedValue({
        response: { status, data: { message: 'refused for a reason' } },
      });
      const { result } = renderHook(() =>
        useGlossaryTermMoveCheck('term-id', PARENT_A)
      );

      await waitFor(() => expect(result.current.status).toBe('failed'));

      expect(result.current).toEqual({
        status: 'failed',
        message: 'refused for a reason',
        blocksMove: true,
      });
      expect(isGlossaryTermMoveBlocked(result.current)).toBe(true);
    }
  );

  it.each([500, undefined])(
    'leaves the move enabled when the check fails with %s',
    async (status) => {
      mockCheck.mockRejectedValue(
        status ? { response: { status, data: { message: 'boom' } } } : {}
      );
      const { result } = renderHook(() =>
        useGlossaryTermMoveCheck('term-id', PARENT_A)
      );

      await waitFor(() => expect(result.current.status).toBe('failed'));

      expect(result.current).toMatchObject({ blocksMove: false });
      expect(isGlossaryTermMoveBlocked(result.current)).toBe(false);
    }
  );
});
