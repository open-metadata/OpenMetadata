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
import { putBusinessProcessDraft } from '../../../../rest/businessProcessAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import {
  afterClosingSave,
  AUTOSAVE_DELAY_MS,
  useDraftAutosave,
} from './useDraftAutosave';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  putBusinessProcessDraft: jest.fn(),
  putBusinessProcessDraftOnExit: jest.requireActual(
    '../../../../rest/businessProcessAPI'
  ).putBusinessProcessDraftOnExit,
}));
jest.mock('../../../../utils/SwTokenStorageUtils', () => ({
  getOidcToken: jest.fn().mockResolvedValue('tok-1'),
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

  describe('an edit back to the document of a save still in flight', () => {
    const deferredSave = () => {
      let answer: ((value: ReturnType<typeof saved>) => void) | undefined;
      (putBusinessProcessDraft as jest.Mock).mockReturnValueOnce(
        new Promise((resolve) => (answer = resolve))
      );

      return (sha256: string) => answer?.(saved(sha256));
    };
    const editBackWhileSaving = async () => {
      const answer = deferredSave();
      const hook = setup({ xml: '<a/>' });
      hook.rerender({ xml: '<a>1</a>' });
      await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));
      hook.rerender({ xml: '<a/>' });

      return { ...hook, answer };
    };

    it('is saved within the delay once that save answers, and counts as unsaved until then', async () => {
      const { answer, result } = await editBackWhileSaving();
      (putBusinessProcessDraft as jest.Mock).mockResolvedValue(saved('sha-2'));

      await act(async () => answer('sha-1'));

      expect(result.current.isDirty).toBe(true);

      await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));

      expect(
        (putBusinessProcessDraft as jest.Mock).mock.calls.map(
          ([, body, sha]) => [body, sha]
        )
      ).toEqual([
        ['<a>1</a>', 'sha-0'],
        ['<a/>', 'sha-1'],
      ]);
      expect(result.current.isDirty).toBe(false);
    });

    it('asks before the tab closes and sends it from the exit save', async () => {
      const fetchMock = jest.fn().mockResolvedValue({});
      global.fetch = fetchMock;
      await editBackWhileSaving();
      const event = new Event('beforeunload', { cancelable: true });

      window.dispatchEvent(event);
      window.dispatchEvent(new Event('pagehide'));

      expect(event.defaultPrevented).toBe(true);
      expect(fetchMock.mock.calls.map(([, init]) => init.body)).toEqual([
        '<a/>',
      ]);
    });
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

  it('starts a keepalive request inside the pagehide event, with the held token and draft hash', async () => {
    const fetchMock = jest.fn().mockResolvedValue({});
    global.fetch = fetchMock;
    const { rerender } = setup({ xml: '<a/>' });
    await act(async () => undefined);

    rerender({ xml: '<a>1</a>' });
    window.dispatchEvent(new Event('pagehide'));

    expect(fetchMock).toHaveBeenCalledTimes(1);

    const [url, init] = fetchMock.mock.calls[0];

    expect(url).toMatch(/\/businessProcesses\/bp-1\/draft$/);
    expect(init).toMatchObject({
      body: '<a>1</a>',
      keepalive: true,
      method: 'PUT',
      headers: expect.objectContaining({
        Authorization: 'Bearer tok-1',
        'If-Match': expect.stringContaining('sha-0'),
      }),
    });
  });

  it('saves nothing when the editor still holds the saved document', async () => {
    const fetchMock = jest.fn();
    global.fetch = fetchMock;
    const { unmount } = setup({ xml: '<a/>' });
    await act(async () => undefined);

    act(() => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS * 3));
    window.dispatchEvent(new Event('pagehide'));
    unmount();

    expect(putBusinessProcessDraft).not.toHaveBeenCalled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('asks to confirm leaving while edits are unsaved or saving, and not once saved', async () => {
    let finishSave: ((value: ReturnType<typeof saved>) => void) | undefined;
    (putBusinessProcessDraft as jest.Mock).mockReturnValue(
      new Promise((resolve) => (finishSave = resolve))
    );
    const { rerender } = setup({ xml: '<a/>' });
    await act(async () => undefined);
    const leave = () => {
      const event = new Event('beforeunload', { cancelable: true });
      window.dispatchEvent(event);

      return event.defaultPrevented;
    };

    expect(leave()).toBe(false);

    rerender({ xml: '<a>1</a>' });

    expect(leave()).toBe(true);

    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));

    expect(putBusinessProcessDraft).toHaveBeenCalled();
    expect(leave()).toBe(true);

    await act(async () => finishSave?.(saved('sha-1')));

    expect(leave()).toBe(false);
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

  it('saves nothing more once a save met a newer draft: no autosave, closing save or exit save', async () => {
    const fetchMock = jest.fn().mockResolvedValue({});
    global.fetch = fetchMock;
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    const { rerender, unmount } = setup({ xml: '<a/>' });
    rerender({ xml: '<a>1</a>' });
    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));

    rerender({ xml: '<a>2</a>' });
    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS * 3));
    window.dispatchEvent(new Event('pagehide'));
    unmount();
    await act(async () => undefined);

    expect(
      (putBusinessProcessDraft as jest.Mock).mock.calls.map(([, body]) => body)
    ).toEqual(['<a>1</a>']);
    expect(fetchMock).not.toHaveBeenCalled();
    expect(onConflict).toHaveBeenCalledTimes(1);
    expect(showErrorToast).toHaveBeenCalledTimes(1);
    expect(showErrorToast).toHaveBeenCalledWith(
      'message.business-process-not-saved-on-leave'
    );
  });

  it('shows nothing on leaving once the user chose to open the server draft', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    const { rerender, result, unmount } = setup({ xml: '<a/>' });
    rerender({ xml: '<a>1</a>' });
    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));

    act(() => result.current.abandon());
    rerender({ xml: '<a>2</a>' });
    unmount();
    await act(async () => undefined);

    expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
    expect(showErrorToast).not.toHaveBeenCalled();
  });

  it('asks again for the choice on an explicit save after a conflict, and sends nothing', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    const { rerender, result } = setup({ xml: '<a/>' });
    rerender({ xml: '<a>1</a>' });
    await act(async () => jest.advanceTimersByTime(AUTOSAVE_DELAY_MS));
    onConflict.mockClear();

    let isSaved: boolean | undefined;
    await act(async () => {
      isSaved = await result.current.saveNow();
    });

    expect(isSaved).toBe(false);
    expect(onConflict).toHaveBeenCalledTimes(1);
    expect(putBusinessProcessDraft).toHaveBeenCalledTimes(1);
  });

  it('tells the user in a toast when the save made on leaving meets a newer draft', async () => {
    (putBusinessProcessDraft as jest.Mock).mockRejectedValue({
      response: { status: 412 },
    });
    const { rerender, unmount } = setup({ xml: '<a/>' });

    rerender({ xml: '<a>1</a>' });
    unmount();
    await act(async () => undefined);

    expect(putBusinessProcessDraft).toHaveBeenCalledWith(
      'bp-1',
      '<a>1</a>',
      'sha-0'
    );
    expect(onConflict).not.toHaveBeenCalled();
    expect(showErrorToast).toHaveBeenCalledWith(
      'message.business-process-not-saved-on-leave'
    );
  });

  it('lets a closing save that never answers delay only the next list read, by at most 3 s', async () => {
    (putBusinessProcessDraft as jest.Mock).mockReturnValue(
      new Promise(() => undefined)
    );
    const { rerender, unmount } = setup({ xml: '<a/>' });
    rerender({ xml: '<a>1</a>' });
    unmount();
    const settled: string[] = [];
    const read = (name: string) =>
      void afterClosingSave().then(() => settled.push(name));

    read('next');
    await act(async () => jest.advanceTimersByTime(2999));

    expect(settled).toEqual([]);

    await act(async () => jest.advanceTimersByTime(1));
    read('later');
    await act(async () => undefined);

    expect(settled).toEqual(['next', 'later']);
  });

  it('saves now on request without waiting for the delay', async () => {
    const { rerender, result } = setup({ xml: '<a/>' });
    rerender({ xml: '<a>now</a>' });

    await act(async () => {
      await result.current.saveNow();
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
