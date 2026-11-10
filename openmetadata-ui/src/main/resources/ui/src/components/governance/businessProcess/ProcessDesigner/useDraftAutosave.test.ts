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
import { PublicationStatus } from '../../../../generated/api/data/businessProcessDraft';
import {
  putBusinessProcessDraft,
  putBusinessProcessDraftOnExit,
} from '../../../../rest/businessProcessAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { AUTOSAVE_DELAY_MS, useDraftAutosave } from './useDraftAutosave';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  putBusinessProcessDraft: jest.fn(),
  putBusinessProcessDraftOnExit: jest.fn(),
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const saved = (sha256: string) => ({
  draft: { sha256, savedAt: 1700000000000, savedBy: 'ann', sizeBytes: 1 },
  issues: [],
  publicationStatus: PublicationStatus.Draft,
});
const initial = saved('sha-0');
const onConflict = jest.fn();

const setup = (props: { xml: string; enabled?: boolean }) =>
  renderHook(
    (p: { xml: string; enabled?: boolean }) =>
      useDraftAutosave({
        id: 'bp-1',
        initialXml: '<a/>',
        initial,
        enabled: true,
        onConflict,
        ...p,
      }),
    { initialProps: props }
  );

describe('useDraftAutosave', () => {
  beforeEach(() => {
    jest.useFakeTimers();
    jest.clearAllMocks();
    (putBusinessProcessDraft as jest.Mock).mockResolvedValue(saved('sha-1'));
  });

  afterEach(() => jest.useRealTimers());

  it('saves one second after the last edit, once, with the draft hash as If-Match', async () => {
    const { rerender, result } = setup({ xml: '<a/>' });

    rerender({ xml: '<a>1</a>' });
    act(() => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS - 1));
    rerender({ xml: '<a>12</a>' });
    act(() => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS - 1));

    expect(putBusinessProcessDraft).not.toHaveBeenCalled();

    await act(async () => jest.advanceTimersByTime(1));

    expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
    expect(putBusinessProcessDraft).toHaveBeenCalledWith(
      'bp-1',
      '<a>12</a>',
      'sha-0'
    );
    expect(result.current.draft?.draft.sha256).toBe('sha-1');
    expect(result.current.isDirty).toBe(false);
  });

  it('sends the hash of the previous save with the next one', async () => {
    const { rerender } = setup({ xml: '<a/>' });

    rerender({ xml: '<a>1</a>' });
    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));
    (putBusinessProcessDraft as jest.Mock).mockResolvedValue(saved('sha-2'));
    rerender({ xml: '<a>2</a>' });
    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));

    expect(putBusinessProcessDraft).toHaveBeenLastCalledWith(
      'bp-1',
      '<a>2</a>',
      'sha-1'
    );
  });

  it('saves a pending edit when the page is left', async () => {
    const { rerender, unmount } = setup({ xml: '<a/>' });

    rerender({ xml: '<a>1</a>' });
    unmount();
    await act(async () => undefined);

    expect(putBusinessProcessDraft).toHaveBeenCalledWith(
      'bp-1',
      '<a>1</a>',
      'sha-0'
    );
  });

  it('saves with a keepalive request when the tab closes', () => {
    const { rerender } = setup({ xml: '<a/>' });

    rerender({ xml: '<a>1</a>' });
    window.dispatchEvent(new Event('pagehide'));

    expect(putBusinessProcessDraftOnExit).toHaveBeenCalledWith(
      'bp-1',
      '<a>1</a>',
      'sha-0'
    );
  });

  it('saves nothing when the editor still holds the saved document', () => {
    const { unmount } = setup({ xml: '<a/>' });

    act(() => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS * 3));
    window.dispatchEvent(new Event('pagehide'));
    unmount();

    expect(putBusinessProcessDraft).not.toHaveBeenCalled();
    expect(putBusinessProcessDraftOnExit).not.toHaveBeenCalled();
  });

  it('reports a stale hash as a conflict instead of a toast', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    const { rerender } = setup({ xml: '<a/>' });

    rerender({ xml: '<a>1</a>' });
    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));

    expect(onConflict).toHaveBeenCalledTimes(1);
    expect(showErrorToast).not.toHaveBeenCalled();
  });

  it('saves now on request without waiting for the delay', async () => {
    const { result } = setup({ xml: '<a/>' });

    await act(async () => {
      await result.current.saveNow('<a>now</a>');
    });

    expect(putBusinessProcessDraft).toHaveBeenCalledWith(
      'bp-1',
      '<a>now</a>',
      'sha-0'
    );
  });

  it('does nothing for a viewer', () => {
    const { rerender, unmount } = setup({ xml: '<a/>', enabled: false });

    rerender({ xml: '<a>1</a>', enabled: false });
    act(() => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));
    unmount();

    expect(putBusinessProcessDraft).not.toHaveBeenCalled();
  });
});
