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

import { AxiosError } from 'axios';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { SOCKET_EVENTS } from '../../constants/constants';
import { useWebSocketConnector } from '../../context/WebSocketProvider/WebSocketProvider';
import { ClientErrors } from '../../enums/Axios.enum';
import {
  AsyncRestoreResponse,
  AsyncRestoreWebsocketResponse,
} from '../../interface/entity/asyncRestore.interface';
import {
  showErrorToast,
  showInfoToast,
  showSuccessToast,
} from '../../utils/ToastUtils';
import { usePollingEffect } from '../usePollingEffect';

// ADR:2026-12-08-a-soft-deleted-hierarchy-is-restored-async-and-the-page-polls-when-its-socket-event-is-lost
export const RESTORE_POLL_INTERVAL_MS = 5000;
export const RESTORE_POLL_MAX_ATTEMPTS = 120;
const MAX_BUFFERED_EVENTS = 100;

interface RestorableEntity {
  deleted?: boolean;
}

const isRestoreJob = (response: unknown): response is AsyncRestoreResponse =>
  Boolean((response as AsyncRestoreResponse | undefined)?.jobId);

export interface UseAsyncRestoreProps<T extends RestorableEntity> {
  /** Translated entity type shown in the toasts, e.g. "Database". */
  entityLabel: string;
  /** A change ends the tracked restore, e.g. when the page switches to another entity. */
  entityId?: string;
  /**
   * Starts the restore with `async=true`. An endpoint without async support restores in the
   * request and returns the restored entity instead of a job.
   */
  restoreEntity: () => Promise<AsyncRestoreResponse | T>;
  /** Reads the entity with `include=all`, so it resolves while the entity is still deleted. */
  fetchEntity: () => Promise<T>;
  /** The page's success path, called once with the restored entity. */
  onRestored: (entity: T) => void;
}

export interface UseAsyncRestoreResult {
  isRestoring: boolean;
  /** Resolves true once the restore is accepted (or found already done), false on an error. */
  handleRestore: () => Promise<boolean>;
}

export const useAsyncRestore = <T extends RestorableEntity>(
  props: UseAsyncRestoreProps<T>
): UseAsyncRestoreResult => {
  const { t } = useTranslation();
  const { socket } = useWebSocketConnector();
  const [isRestoring, setIsRestoring] = useState(false);
  const [isPolling, setIsPolling] = useState(false);
  const latestProps = useRef(props);
  const jobId = useRef<string>();
  const pollAttempts = useRef(0);
  // Bumped whenever a job ends, so a read that resolves after its job ended is ignored.
  const generation = useRef(0);
  const awaitingResponse = useRef(false);
  // The job can finish before its 202 is handled; its event is held until the jobId is known.
  const bufferedEvents = useRef(
    new Map<string, AsyncRestoreWebsocketResponse>()
  );

  useEffect(() => {
    latestProps.current = props;
  });

  const endJob = useCallback(() => {
    jobId.current = undefined;
    pollAttempts.current = 0;
    generation.current += 1;
    setIsPolling(false);

    return generation.current;
  }, []);

  const completeRestore = useCallback(
    (entity: T) => {
      setIsRestoring(false);
      latestProps.current.onRestored(entity);
      showSuccessToast(
        t('message.restore-entities-success', {
          entity: latestProps.current.entityLabel,
        })
      );
    },
    [t]
  );

  const handleJobEvent = useCallback(
    async (event: AsyncRestoreWebsocketResponse) => {
      const run = endJob();

      if (event.status === 'FAILED') {
        setIsRestoring(false);
        showErrorToast(
          event.error ||
            t('message.restore-entities-error', {
              entity: latestProps.current.entityLabel,
            })
        );

        return;
      }

      // The event carries no version, so read the restored entity for the page.
      const entity = await latestProps.current
        .fetchEntity()
        .catch(() => undefined);
      if (run !== generation.current) {
        return;
      }
      if (entity) {
        completeRestore(entity);
      } else {
        setIsRestoring(false);
        showInfoToast(t('message.please-refresh-the-page'));
      }
    },
    [completeRestore, endJob, t]
  );

  const pollRestoreOutcome = async () => {
    const run = generation.current;
    if (!jobId.current) {
      return;
    }
    pollAttempts.current += 1;
    const entity = await latestProps.current
      .fetchEntity()
      .catch(() => undefined);
    // The socket event, an unmount or an entity switch may have ended this job during the read.
    if (run !== generation.current) {
      return;
    }
    if (entity && !entity.deleted) {
      endJob();
      completeRestore(entity);
    } else if (pollAttempts.current >= RESTORE_POLL_MAX_ATTEMPTS) {
      // Keep the job: the restore may still be running, and its socket event can still end it.
      setIsPolling(false);
      showInfoToast(t('message.please-refresh-the-page'));
    }
  };

  usePollingEffect(pollRestoreOutcome, {
    enabled: isPolling,
    intervalMs: RESTORE_POLL_INTERVAL_MS,
  });

  const handleRestoreError = useCallback(
    async (error: AxiosError) => {
      // The server rejects a restore of an entity that is no longer deleted (a stale page, or a
      // second click after the first restore finished); read it to tell that apart from a failure.
      if (error.response?.status === ClientErrors.BAD_REQUEST) {
        const entity = await latestProps.current
          .fetchEntity()
          .catch(() => undefined);
        if (entity && !entity.deleted) {
          endJob();
          completeRestore(entity);

          return true;
        }
      }
      showErrorToast(
        error,
        t('message.restore-entities-error', {
          entity: latestProps.current.entityLabel,
        })
      );

      return false;
    },
    [completeRestore, endJob, t]
  );

  const startJob = useCallback(
    (response: AsyncRestoreResponse) => {
      const early = bufferedEvents.current.get(response.jobId);
      endJob();
      jobId.current = response.jobId;
      setIsRestoring(true);

      if (early) {
        handleJobEvent(early);
      } else {
        setIsPolling(true);
        showInfoToast(
          t('message.restore-entity-in-progress', {
            entity: latestProps.current.entityLabel,
          })
        );
      }
    },
    [endJob, handleJobEvent, t]
  );

  const handleRestore = useCallback(async () => {
    const { entityId } = latestProps.current;
    awaitingResponse.current = true;
    let response: AsyncRestoreResponse | T | undefined;
    let restoreError: AxiosError | undefined;
    try {
      response = await latestProps.current.restoreEntity();
    } catch (error) {
      restoreError = error as AxiosError;
    }
    awaitingResponse.current = false;

    // The page moved to another entity while the request ran; this response is not about it.
    if (entityId !== latestProps.current.entityId) {
      bufferedEvents.current.clear();

      return Boolean(response);
    }
    if (isRestoreJob(response)) {
      startJob(response);
    } else if (response) {
      endJob();
      completeRestore(response);
    }
    bufferedEvents.current.clear();

    return response ? true : handleRestoreError(restoreError as AxiosError);
  }, [completeRestore, endJob, handleRestoreError, startJob]);

  useEffect(() => {
    const handleRestoreMessage = (message: string) => {
      if (!message) {
        return;
      }
      const event = JSON.parse(message) as AsyncRestoreWebsocketResponse;
      if (jobId.current && event.jobId === jobId.current) {
        handleJobEvent(event);
      } else if (
        awaitingResponse.current &&
        event.jobId &&
        bufferedEvents.current.size < MAX_BUFFERED_EVENTS
      ) {
        bufferedEvents.current.set(event.jobId, event);
      }
    };

    socket?.on(SOCKET_EVENTS.RESTORE_ENTITY_CHANNEL, handleRestoreMessage);

    return () => {
      socket?.off(SOCKET_EVENTS.RESTORE_ENTITY_CHANNEL, handleRestoreMessage);
    };
  }, [socket, handleJobEvent]);

  useEffect(
    () => () => {
      endJob();
      setIsRestoring(false);
    },
    [props.entityId, endJob]
  );

  return { isRestoring, handleRestore };
};
