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
import { SOCKET_EVENTS } from '../../constants/constants';
import { AsyncRestoreResponse } from '../../interface/entity/asyncRestore.interface';
import {
  showErrorToast,
  showInfoToast,
  showSuccessToast,
} from '../../utils/ToastUtils';
import {
  RESTORE_POLL_INTERVAL_MS,
  RESTORE_POLL_MAX_ATTEMPTS,
  useAsyncRestore,
  UseAsyncRestoreProps,
} from './useAsyncRestore';

type Entity = { id: string; deleted?: boolean; version?: number };

const listeners = new Map<string, (message: string) => void>();
const mockSocket = {
  on: jest.fn((channel: string, handler: (message: string) => void) => {
    listeners.set(channel, handler);
  }),
  off: jest.fn((channel: string) => {
    listeners.delete(channel);
  }),
};

jest.mock('../../context/WebSocketProvider/WebSocketProvider', () => ({
  useWebSocketConnector: jest.fn(() => ({ socket: mockSocket })),
}));

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showInfoToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const JOB_ID = 'restore-job-1';
const DELETED: Entity = { id: 'db-1', deleted: true, version: 1.1 };
const RESTORED: Entity = { id: 'db-1', deleted: false, version: 1.2 };

const sendRestoreEvent = (
  status: 'COMPLETED' | 'FAILED',
  jobId = JOB_ID,
  error: string | null = null
) =>
  act(async () => {
    listeners.get(SOCKET_EVENTS.RESTORE_ENTITY_CHANNEL)?.(
      JSON.stringify({ jobId, status, entityName: 'db', error })
    );
  });

const advancePolls = (count: number) =>
  act(async () => {
    await jest.advanceTimersByTimeAsync(RESTORE_POLL_INTERVAL_MS * count);
  });

const setup = (overrides: Partial<UseAsyncRestoreProps<Entity>> = {}) => {
  const props: UseAsyncRestoreProps<Entity> = {
    entityLabel: 'Database',
    entityId: 'db-1',
    restoreEntity: jest
      .fn()
      .mockResolvedValue({ jobId: JOB_ID, message: 'Restore initiated' }),
    fetchEntity: jest.fn().mockResolvedValue(DELETED),
    onRestored: jest.fn(),
    ...overrides,
  };
  const hook = renderHook(
    (p: UseAsyncRestoreProps<Entity>) => useAsyncRestore(p),
    { initialProps: props }
  );

  return { props, ...hook };
};

const startRestore = async (result: {
  current: { handleRestore: () => Promise<boolean> };
}) => {
  let accepted = false;
  await act(async () => {
    accepted = await result.current.handleRestore();
  });

  return accepted;
};

describe('useAsyncRestore', () => {
  beforeEach(() => {
    jest.useFakeTimers();
    jest.clearAllMocks();
    listeners.clear();
  });

  afterEach(() => {
    jest.useRealTimers();
  });

  it('marks the page restoring once the restore is accepted', async () => {
    const { props, result } = setup();

    expect(await startRestore(result)).toBe(true);
    expect(props.restoreEntity).toHaveBeenCalledTimes(1);
    expect(result.current.isRestoring).toBe(true);
    expect(showInfoToast).toHaveBeenCalledWith(
      'message.restore-entity-in-progress'
    );
    expect(props.onRestored).not.toHaveBeenCalled();
  });

  it('completes at once when the endpoint restores in the request and returns the entity', async () => {
    const { props, result } = setup({
      restoreEntity: jest.fn().mockResolvedValue(RESTORED),
    });

    expect(await startRestore(result)).toBe(true);
    expect(props.onRestored).toHaveBeenCalledTimes(1);
    expect(props.onRestored).toHaveBeenCalledWith(RESTORED);
    expect(result.current.isRestoring).toBe(false);
    expect(showInfoToast).not.toHaveBeenCalled();

    await advancePolls(2);

    expect(props.fetchEntity).not.toHaveBeenCalled();
  });

  it('runs the success path with the re-read entity on a COMPLETED event', async () => {
    const { props, result } = setup();
    await startRestore(result);
    (props.fetchEntity as jest.Mock).mockResolvedValue(RESTORED);

    await sendRestoreEvent('COMPLETED');

    expect(props.onRestored).toHaveBeenCalledTimes(1);
    expect(props.onRestored).toHaveBeenCalledWith(RESTORED);
    expect(showSuccessToast).toHaveBeenCalledWith(
      'message.restore-entities-success'
    );
    expect(result.current.isRestoring).toBe(false);
  });

  it('ignores an event for another job', async () => {
    const { props, result } = setup();
    await startRestore(result);

    await sendRestoreEvent('COMPLETED', 'another-job');

    expect(props.onRestored).not.toHaveBeenCalled();
    expect(result.current.isRestoring).toBe(true);
  });

  it('shows the error and leaves the entity deleted on a FAILED event', async () => {
    const { props, result } = setup();
    await startRestore(result);

    await sendRestoreEvent('FAILED', JOB_ID, 'Restore failed on the server');

    expect(showErrorToast).toHaveBeenCalledWith('Restore failed on the server');
    expect(props.onRestored).not.toHaveBeenCalled();
    expect(result.current.isRestoring).toBe(false);

    await advancePolls(2);

    expect(props.fetchEntity).not.toHaveBeenCalled();
  });

  it('completes from the poll when no socket event arrives', async () => {
    const { props, result } = setup();
    await startRestore(result);

    await advancePolls(1);

    expect(props.fetchEntity).toHaveBeenCalledTimes(1);
    expect(props.onRestored).not.toHaveBeenCalled();

    (props.fetchEntity as jest.Mock).mockResolvedValue(RESTORED);
    await advancePolls(1);

    expect(props.onRestored).toHaveBeenCalledTimes(1);
    expect(props.onRestored).toHaveBeenCalledWith(RESTORED);
    expect(result.current.isRestoring).toBe(false);

    await advancePolls(3);

    expect(props.fetchEntity).toHaveBeenCalledTimes(2);
  });

  it('runs the success path once when the socket event follows a completed poll', async () => {
    const { props, result } = setup();
    await startRestore(result);
    (props.fetchEntity as jest.Mock).mockResolvedValue(RESTORED);

    await advancePolls(1);
    await sendRestoreEvent('COMPLETED');

    expect(props.onRestored).toHaveBeenCalledTimes(1);
    expect(showSuccessToast).toHaveBeenCalledTimes(1);
  });

  it('ignores a poll read that resolves after the socket event ended the job', async () => {
    let resolvePoll: (entity: Entity) => void = jest.fn();
    const fetchEntity = jest
      .fn()
      .mockImplementationOnce(
        () =>
          new Promise<Entity>((resolve) => {
            resolvePoll = resolve;
          })
      )
      .mockResolvedValue(RESTORED);
    const { props, result } = setup({ fetchEntity });
    await startRestore(result);

    await advancePolls(1);
    await sendRestoreEvent('COMPLETED');
    await act(async () => {
      resolvePoll(RESTORED);
    });

    expect(props.onRestored).toHaveBeenCalledTimes(1);
  });

  it('handles an event that arrives before the restore call resolves', async () => {
    let resolveRestore: (value: { jobId: string; message: string }) => void =
      jest.fn();
    const restoreEntity = jest.fn(
      () =>
        new Promise<{ jobId: string; message: string }>((resolve) => {
          resolveRestore = resolve;
        })
    );
    const { props, result } = setup({
      restoreEntity,
      fetchEntity: jest.fn().mockResolvedValue(RESTORED),
    });

    let accepted: Promise<boolean> = Promise.resolve(false);
    act(() => {
      accepted = result.current.handleRestore();
    });
    await sendRestoreEvent('COMPLETED');
    await act(async () => {
      resolveRestore({ jobId: JOB_ID, message: 'Restore initiated' });
      await accepted;
    });

    expect(props.onRestored).toHaveBeenCalledWith(RESTORED);
    expect(result.current.isRestoring).toBe(false);
    expect(showInfoToast).not.toHaveBeenCalled();
  });

  it('stops polling at the ceiling, asks for a refresh and keeps restore blocked', async () => {
    const { props, result } = setup();
    await startRestore(result);

    await advancePolls(RESTORE_POLL_MAX_ATTEMPTS);

    expect(props.fetchEntity).toHaveBeenCalledTimes(RESTORE_POLL_MAX_ATTEMPTS);
    expect(showInfoToast).toHaveBeenLastCalledWith(
      'message.please-refresh-the-page'
    );
    expect(result.current.isRestoring).toBe(true);

    await advancePolls(3);

    expect(props.fetchEntity).toHaveBeenCalledTimes(RESTORE_POLL_MAX_ATTEMPTS);

    // A late socket event still ends the job.
    (props.fetchEntity as jest.Mock).mockResolvedValue(RESTORED);
    await sendRestoreEvent('COMPLETED');

    expect(props.onRestored).toHaveBeenCalledWith(RESTORED);
    expect(result.current.isRestoring).toBe(false);
  });

  it('treats a 400 as success when the entity is no longer deleted', async () => {
    const { props, result } = setup({
      restoreEntity: jest.fn().mockRejectedValue({
        isAxiosError: true,
        response: { status: 400, data: { message: 'not in deleted state' } },
      }),
      fetchEntity: jest.fn().mockResolvedValue(RESTORED),
    });

    expect(await startRestore(result)).toBe(true);
    expect(props.onRestored).toHaveBeenCalledWith(RESTORED);
    expect(showSuccessToast).toHaveBeenCalledWith(
      'message.restore-entities-success'
    );
    expect(showErrorToast).not.toHaveBeenCalled();
    expect(result.current.isRestoring).toBe(false);
  });

  it('shows the error for a 400 when the entity is still deleted', async () => {
    const error = {
      isAxiosError: true,
      response: { status: 400, data: { message: 'invalid' } },
    };
    const { props, result } = setup({
      restoreEntity: jest.fn().mockRejectedValue(error),
    });

    expect(await startRestore(result)).toBe(false);
    expect(props.fetchEntity).toHaveBeenCalledTimes(1);
    expect(props.onRestored).not.toHaveBeenCalled();
    expect(showErrorToast).toHaveBeenCalledWith(
      error,
      'message.restore-entities-error'
    );
  });

  it('shows the error without re-reading the entity for other failures', async () => {
    const error = { isAxiosError: true, response: { status: 403, data: {} } };
    const { props, result } = setup({
      restoreEntity: jest.fn().mockRejectedValue(error),
    });

    expect(await startRestore(result)).toBe(false);
    expect(props.fetchEntity).not.toHaveBeenCalled();
    expect(showErrorToast).toHaveBeenCalledWith(
      error,
      'message.restore-entities-error'
    );
    expect(result.current.isRestoring).toBe(false);
  });

  it('stops polling and removes its socket listener on unmount', async () => {
    const { props, result, unmount } = setup();
    await startRestore(result);

    unmount();
    await advancePolls(3);

    expect(props.fetchEntity).not.toHaveBeenCalled();
    expect(mockSocket.off).toHaveBeenCalledWith(
      SOCKET_EVENTS.RESTORE_ENTITY_CHANNEL,
      expect.any(Function)
    );
    expect(listeners.has(SOCKET_EVENTS.RESTORE_ENTITY_CHANNEL)).toBe(false);
  });

  it('ends the tracked restore when the page switches to another entity', async () => {
    const { props, result, rerender } = setup();
    await startRestore(result);

    rerender({ ...props, entityId: 'db-2' });
    await advancePolls(2);

    expect(result.current.isRestoring).toBe(false);
    expect(props.fetchEntity).not.toHaveBeenCalled();

    await sendRestoreEvent('COMPLETED');

    expect(props.onRestored).not.toHaveBeenCalled();
  });

  it('ignores a restore response that arrives after the page switched to another entity', async () => {
    let accept: ((value: AsyncRestoreResponse) => void) | undefined;
    const { props, result, rerender } = setup({
      restoreEntity: jest.fn(
        () => new Promise<AsyncRestoreResponse>((resolve) => (accept = resolve))
      ),
    });
    let accepted: Promise<boolean> = Promise.resolve(false);
    act(() => {
      accepted = result.current.handleRestore();
    });

    rerender({ ...props, entityId: 'db-2' });
    await act(async () => {
      accept?.({ jobId: JOB_ID, message: 'Restore initiated' });
      await accepted;
    });
    await advancePolls(2);
    await sendRestoreEvent('COMPLETED');

    expect(result.current.isRestoring).toBe(false);
    expect(showInfoToast).not.toHaveBeenCalled();
    expect(props.fetchEntity).not.toHaveBeenCalled();
    expect(props.onRestored).not.toHaveBeenCalled();
  });
});
