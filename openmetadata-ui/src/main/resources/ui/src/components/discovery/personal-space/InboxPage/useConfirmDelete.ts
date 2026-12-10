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
import { useCallback, useState } from 'react';
import { isClientError } from '../../../../utils/APIUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';

/**
 * The confirm step before deleting a comment: `requestDelete` opens the
 * dialog, and `modalProps` drive DeleteModal. A failed delete shows the error
 * and leaves the dialog open, so it can be retried or cancelled, unless the
 * error is a 4xx: a retry would only fail again and stack the same toast.
 */
export const useConfirmDelete = (deleteComment: () => Promise<unknown>) => {
  const [open, setOpen] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);

  const onDelete = useCallback(async () => {
    setIsDeleting(true);
    try {
      await deleteComment();
      setOpen(false);
    } catch (error) {
      showErrorToast(error as AxiosError);
      setOpen(!isClientError(error));
    } finally {
      setIsDeleting(false);
    }
  }, [deleteComment]);

  const requestDelete = useCallback(() => setOpen(true), []);
  const onCancel = useCallback(() => setOpen(false), []);

  return {
    requestDelete,
    modalProps: { open, isDeleting, onCancel, onDelete },
  };
};
