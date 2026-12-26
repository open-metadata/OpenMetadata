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
import {
  deleteContextMemory,
  restoreContextMemory,
} from '../../../rest/contextMemoryAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useForgetMemory } from './useForgetMemory';

jest.mock('../../../rest/contextMemoryAPI', () => ({
  deleteContextMemory: jest.fn(),
  restoreContextMemory: jest.fn(),
}));

describe('useForgetMemory', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (deleteContextMemory as jest.Mock).mockResolvedValue(undefined);
    (restoreContextMemory as jest.Mock).mockResolvedValue({});
  });

  it('marks a memory forgotten and unmarks it on undo', async () => {
    const { result } = renderHook(() => useForgetMemory());
    await act(async () => result.current.forget('m1'));

    expect([...result.current.forgottenIds]).toEqual(['m1']);

    await act(async () => result.current.undoForget('m1'));

    expect([...result.current.forgottenIds]).toEqual([]);
  });

  it('keeps the memory and reports it when forgetting fails', async () => {
    const failure = new Error('403');
    (deleteContextMemory as jest.Mock).mockRejectedValue(failure);
    const { result } = renderHook(() => useForgetMemory());
    await act(async () => result.current.forget('m1'));

    expect([...result.current.forgottenIds]).toEqual([]);
    expect(showErrorToast).toHaveBeenCalledWith(failure);
  });
});
