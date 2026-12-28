/*
 *  Copyright 2023 Collate.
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
import {
  createContext,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { DeleteType } from '../../components/common/DeleteWidget/DeleteWidget.interface';
import {
  AsyncDeleteJob,
  AsyncDeleteWebsocketResponse,
} from '../../interface/entity/asyncDelete.interface';
import { deleteAsyncEntity } from '../../rest/miscAPI';
import deleteWidgetClassBase from '../../utils/DeleteWidget/DeleteWidgetClassBase';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import {
  AsyncDeleteContextType,
  AsyncDeleteProviderProps,
  DeleteWidgetAsyncFormFields,
} from './AsyncDeleteProvider.interface';

export const AsyncDeleteContext = createContext({} as AsyncDeleteContextType);

const AsyncDeleteProvider = ({ children }: AsyncDeleteProviderProps) => {
  const { t } = useTranslation();
  const [asyncDeleteJob, setAsyncDeleteJob] =
    useState<Partial<AsyncDeleteJob>>();
  const asyncDeleteJobRef = useRef<Partial<AsyncDeleteJob>>();

  const pendingDeleteCallbacks = useRef<Map<string, () => void>>(new Map());

  const handleOnAsyncEntityDeleteConfirm = async ({
    entityName,
    entityId,
    entityType,
    deleteType,
    prepareType,
    isRecursiveDelete,
    afterDeleteAction,
    onDeleteFailure,
  }: DeleteWidgetAsyncFormFields) => {
    try {
      const response = await deleteAsyncEntity(
        prepareType
          ? deleteWidgetClassBase.prepareEntityType(entityType)
          : entityType,
        entityId ?? '',
        Boolean(isRecursiveDelete),
        deleteType === DeleteType.HARD_DELETE
      );

      // In case of recursive delete if false and the deleting entity has data.
      // sometime socket throw the error before the API response
      // Only this job's own early failure counts; a FAILED left by an earlier job must not
      // report this one as failed.
      if (
        asyncDeleteJobRef.current?.jobId === response.jobId &&
        asyncDeleteJobRef.current?.status === 'FAILED'
      ) {
        showErrorToast(
          asyncDeleteJobRef.current.error ??
            t('server.delete-entity-error', {
              entity: entityName,
            })
        );

        onDeleteFailure?.();

        return;
      }

      if (response.jobId && onDeleteFailure) {
        pendingDeleteCallbacks.current.set(response.jobId, onDeleteFailure);
      }

      setAsyncDeleteJob(response);
      asyncDeleteJobRef.current = response;
      showSuccessToast(response.message);
      if (afterDeleteAction) {
        afterDeleteAction(deleteType === DeleteType.SOFT_DELETE);
      }
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.delete-entity-error', {
          entity: entityName,
        })
      );
    }
  };

  const handleDeleteEntityWebsocketResponse = (
    response: AsyncDeleteWebsocketResponse
  ) => {
    // The websocket message is newer than the stored job, so its jobId and status must win.
    const updatedAsyncDeleteJob: Partial<AsyncDeleteJob> = {
      ...asyncDeleteJob,
      ...response,
    };
    setAsyncDeleteJob(updatedAsyncDeleteJob);
    asyncDeleteJobRef.current = updatedAsyncDeleteJob;

    if (response.status === 'FAILED') {
      showErrorToast(
        response.error ??
          t('server.delete-entity-error', {
            entity: response.entityName,
          })
      );

      const failureCallback = pendingDeleteCallbacks.current.get(
        response.jobId
      );
      failureCallback?.();
    }

    if (response.status === 'COMPLETED') {
      showSuccessToast(
        t('server.entity-deleted-successfully', {
          entity: response.entityName,
        })
      );
    }

    pendingDeleteCallbacks.current.delete(response.jobId);
  };

  const activityFeedContextValues = useMemo(() => {
    return {
      asyncDeleteJob,
      handleOnAsyncEntityDeleteConfirm,
      handleDeleteEntityWebsocketResponse,
    };
  }, [handleOnAsyncEntityDeleteConfirm, handleDeleteEntityWebsocketResponse]);

  return (
    <AsyncDeleteContext.Provider value={activityFeedContextValues}>
      {children}
    </AsyncDeleteContext.Provider>
  );
};

export const useAsyncDeleteProvider = () => useContext(AsyncDeleteContext);

/**
 * Runs `onCompleted` once for each delete job that reports COMPLETED while the caller is mounted.
 * An async delete answers 202 before the job runs, so a view that reloads on the 202 still lists
 * the entity; this is the signal that the rows are really gone. A job that had already completed
 * when the caller mounted is skipped: the caller's own first fetch saw its result.
 */
export const useOnAsyncDeleteCompleted = (onCompleted: () => void) => {
  const { asyncDeleteJob } = useAsyncDeleteProvider();
  const completedJobId =
    asyncDeleteJob?.status === 'COMPLETED' ? asyncDeleteJob.jobId : undefined;
  const handledJobIdRef = useRef(completedJobId);

  useEffect(() => {
    if (completedJobId && completedJobId !== handledJobIdRef.current) {
      handledJobIdRef.current = completedJobId;
      onCompleted();
    }
  }, [completedJobId, onCompleted]);
};

export default AsyncDeleteProvider;
