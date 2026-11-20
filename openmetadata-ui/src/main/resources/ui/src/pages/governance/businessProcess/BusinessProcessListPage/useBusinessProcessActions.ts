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
import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ImportedProcess } from '../../../../components/governance/businessProcess/BusinessProcessExchange/bpmnImport.utils';
import {
  createBusinessProcessDraft,
  duplicateBusinessProcess,
  hasImportIssues,
  importAsNewDraft,
  newBusinessProcessXml,
} from '../../../../components/governance/businessProcess/BusinessProcessExchange/businessProcessCreate.utils';
import { DESIGNER_TAB } from '../../../../components/governance/businessProcess/ProcessView/ProcessView.constants';
import { EntityType } from '../../../../enums/entity.enum';
import { ProcessCategory } from '../../../../generated/api/data/createBusinessProcess';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { BusinessProcessSearchSource } from '../../../../interface/search.interface';
import { deleteBusinessProcess } from '../../../../rest/businessProcessAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import {
  showErrorToast,
  showSuccessToast,
  showWarningToast,
} from '../../../../utils/ToastUtils';
import { exportRowAsBpmn } from './BusinessProcessListPage.actions';
import { RowAction } from './BusinessProcessRowMenu';

/** The process page, or with the designer tab its designer, where a new process starts. */
const pathOf = (
  target: { name: string; fullyQualifiedName?: string },
  tab?: typeof DESIGNER_TAB
) =>
  getEntityDetailsPath(
    EntityType.BUSINESS_PROCESS,
    target.fullyQualifiedName ?? target.name,
    tab
  );

/** What the list does to a process: open, create, import, duplicate, export and delete. */
export const useBusinessProcessActions = (onChanged: () => Promise<void>) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { currentUser } = useApplicationStore();
  const [isCreating, setIsCreating] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);
  const [toDelete, setToDelete] = useState<BusinessProcessSearchSource>();
  // A ref, not state: the dialog calls finishImport in the same turn importFile
  // resolves, before a re-render could hand it the new path.
  const importedPath = useRef<string>();
  const importer = { id: currentUser?.id ?? '', type: 'user' };

  const fail = (error: unknown) => showErrorToast(error as AxiosError);

  const open = (row: BusinessProcessSearchSource) => navigate(pathOf(row));

  const create = async () => {
    setIsCreating(true);
    try {
      const created = await createBusinessProcessDraft({
        displayName: t('label.untitled-business-process'),
        owners: [importer],
        category: ProcessCategory.Core,
        xml: newBusinessProcessXml(t('label.start')),
      });
      navigate(pathOf(created, DESIGNER_TAB));
    } catch (error) {
      fail(error);
      setIsCreating(false);
    }
  };

  const importFile = async (imported: ImportedProcess) => {
    const { businessProcess, ...report } = await importAsNewDraft(
      imported,
      importer,
      t('label.untitled-business-process')
    );
    importedPath.current = pathOf(businessProcess, DESIGNER_TAB);

    return hasImportIssues(report) ? report : undefined;
  };

  const finishImport = () => {
    if (importedPath.current) {
      navigate(importedPath.current);
    }
  };

  const duplicate = async (row: BusinessProcessSearchSource) => {
    try {
      const { failed } = await duplicateBusinessProcess(row, {
        owner: importer,
        startEventName: t('label.start'),
      });
      showSuccessToast(
        t('message.business-process-duplicated', { name: getEntityName(row) })
      );
      if (failed.length > 0) {
        const links = failed
          .map(
            ({ elementId, entity }) =>
              `${elementId} · ${entity.fullyQualifiedName ?? entity.id}`
          )
          .join(', ');
        showWarningToast(
          t('message.business-process-links-not-copied', { links })
        );
      }
      await onChanged();
    } catch (error) {
      fail(error);
    }
  };

  const confirmDelete = async () => {
    if (!toDelete) {
      return;
    }
    setIsDeleting(true);
    try {
      await deleteBusinessProcess(toDelete.id);
      showSuccessToast(
        t('message.business-process-deleted', { name: getEntityName(toDelete) })
      );
      setToDelete(undefined);
      await onChanged();
    } catch (error) {
      fail(error);
    } finally {
      setIsDeleting(false);
    }
  };

  const handlers: Record<
    RowAction,
    (row: BusinessProcessSearchSource) => unknown
  > = {
    open,
    duplicate,
    export: (row) => exportRowAsBpmn(row, t).catch(fail),
    delete: setToDelete,
  };

  return {
    isCreating,
    isDeleting,
    toDelete,
    cancelDelete: () => setToDelete(undefined),
    create,
    importFile,
    finishImport,
    confirmDelete,
    open,
    onRowAction: (row: BusinessProcessSearchSource, action: RowAction) =>
      handlers[action](row),
  };
};
