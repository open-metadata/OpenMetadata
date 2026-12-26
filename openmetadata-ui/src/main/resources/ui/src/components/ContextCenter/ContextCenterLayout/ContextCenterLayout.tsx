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

import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import React, { PropsWithChildren, useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useContextCenterMenuStore } from '../../../hooks/useContextCenterMenuStore';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { createQuickLinkKnowledgePage } from '../../../utils/ContextCenterPureUtils';
import {
  CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
  CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
} from '../../../utils/ContextCenterQueryKeys';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import {
  QuickLinkFormModal,
  QuickLinkFormModalFormData,
} from '../../KnowledgeCenter/QuickLinkFormModal/QuickLinkFormModal';
import { Intent } from '../../platform/ai-shell/AppModule.types';
import { useRouteActivation } from '../../platform/ai-shell/context/useRouteActivation';
import { LiveRefreshBoundary } from '../../platform/ai-shell/LiveRefreshBoundary/LiveRefreshBoundary';
import { useIntent } from '../../platform/ai-shell/useIntent';
import UploadDocumentModal from '../UploadDocumentModal/UploadDocumentModal.component';

const ADD_QUICK_LINK_PERMISSIONS = {
  EditAll: true,
  EditDisplayName: true,
  EditDescription: true,
  EditTags: true,
} as unknown as OperationPermission;

const ContextCenterLayout: React.FC<PropsWithChildren> = ({ children }) => {
  const navigate = useNavigate();
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const queryClient = useQueryClient();
  const [isUploadModalOpen, setIsUploadModalOpen] = useState(false);
  const [isAddQuickLinkOpen, setIsAddQuickLinkOpen] = useState(false);
  const isAiMode = useIsAiMode();
  // Set by the menu when an upload is started from a folder's +; unset uploads to the top level.
  const uploadFolderFqn = useContextCenterMenuStore(
    (state) => state.uploadFolderFqn
  );
  const setUploadFolderFqn = useContextCenterMenuStore(
    (state) => state.setUploadFolderFqn
  );
  const countUpload = useContextCenterMenuStore((state) => state.countUpload);
  const closeUploadModal = useCallback(() => {
    setIsUploadModalOpen(false);
    setUploadFolderFqn(undefined);
  }, [setUploadFolderFqn]);

  // Every Context Center route mounts its own ContextCenterLayout, and the
  // intent bus keeps a single listener per name. Navigating to a non-cacheable
  // detail route (e.g. a `/context-center/articles/:fqn`) mounts a second
  // layout that clobbers this one's listener and, on its unmount, deletes the
  // shared slot — leaving this kept-alive layout silently unsubscribed. Bump a
  // token whenever this route becomes visible again so the intent listeners are
  // re-claimed on reactivation.
  const [activationEpoch, setActivationEpoch] = useState(0);
  useRouteActivation(
    useCallback(() => setActivationEpoch((epoch) => epoch + 1), [])
  );

  useIntent(
    Intent.UploadFile,
    useCallback(() => setIsUploadModalOpen(true), []),
    activationEpoch
  );

  useIntent(
    Intent.CreateArticle,
    useCallback(
      () => navigate(contextCenterClassBase.getNewArticlePath()),
      [navigate]
    ),
    activationEpoch
  );

  useIntent(
    Intent.AddQuickLink,
    useCallback(() => setIsAddQuickLinkOpen(true), []),
    activationEpoch
  );

  const handleSaveQuickLink = useCallback(
    async (formData: QuickLinkFormModalFormData) => {
      try {
        await createQuickLinkKnowledgePage(formData, currentUser?.id);
        showSuccessToast(
          t('message.entity-saved-successfully', {
            entity: t('label.quick-link'),
          })
        );
        setIsAddQuickLinkOpen(false);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [currentUser?.id, t]
  );

  return (
    // Transparent in AI mode so the shell's content card shows; classic paints
    // the canvas (see ContextCenterClassBase.getPageContainerClassName).
    <div
      className={classNames(
        'tw:flex tw:flex-col tw:h-full tw:overflow-auto',
        !isAiMode && 'tw:bg-canvas'
      )}>
      {/* Reloads the embedded page on a contextMemory/page change for the active CC route
          (registry → markRouteDirty); the layout, its modals and intents stay mounted. */}
      <LiveRefreshBoundary>{children}</LiveRefreshBoundary>
      {isUploadModalOpen && (
        <UploadDocumentModal
          isOpen
          folderFqn={uploadFolderFqn}
          onClose={closeUploadModal}
          onUploaded={() => {
            queryClient.invalidateQueries({
              queryKey: CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
            });
            queryClient.invalidateQueries({
              queryKey: CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
            });
            countUpload();
            closeUploadModal();
          }}
        />
      )}
      <QuickLinkFormModal
        isOpen={isAddQuickLinkOpen}
        permissions={ADD_QUICK_LINK_PERMISSIONS}
        onCancel={() => setIsAddQuickLinkOpen(false)}
        onSave={handleSaveQuickLink}
      />
    </div>
  );
};

export default ContextCenterLayout;
