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
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import {
  patchBusinessProcess,
  patchBusinessProcessLinks,
  putBusinessProcessDraft,
} from '../../../../rest/businessProcessAPI';
import {
  businessProcessQueryKey,
  BUSINESS_PROCESS_QUERY_ROOT,
} from '../../../../rest/queries/businessProcessQuery';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import Loader from '../../../common/Loader/Loader';
import BusinessProcessExportMenu from '../BusinessProcessExchange/BusinessProcessExportMenu';
import BusinessProcessImportAction from '../BusinessProcessExchange/BusinessProcessImportAction';
import ProcessDesigner from '../ProcessDesigner/ProcessDesigner';
import { useCanPublish } from '../ProcessDesigner/useCanPublish';
import { MetaUpdate } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.types';
import { PRECONDITION_STATUSES } from './BusinessProcessDiagram.constants';
import BusinessProcessEmpty from './BusinessProcessEmpty';
import { useBusinessProcessSource } from './useBusinessProcessSource';

interface BusinessProcessDiagramProps {
  flags: Pick<
    DerivedPermissionFlags,
    'canEditAll' | 'canEditDomains' | 'canEditOwners'
  >;
  businessProcess: BusinessProcess;
}

const BusinessProcessDiagram = ({
  flags,
  businessProcess,
}: BusinessProcessDiagramProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const canPublish = useCanPublish(businessProcess);
  const [isDrawing, setIsDrawing] = useState(false);
  const [isImportOpen, setIsImportOpen] = useState(false);
  const [droppedFile, setDroppedFile] = useState<File>();
  const [generation, setGeneration] = useState(0);
  const { id, name, fullyQualifiedName = name } = businessProcess;
  const { canEditAll: canEdit } = flags;
  const { draft, hasContent, isLoading, links, linksKey, xml } =
    useBusinessProcessSource(businessProcess, canEdit, generation);

  const reload = useCallback(() => {
    setIsDrawing(false);
    setGeneration((current) => current + 1);
    queryClient.invalidateQueries({ queryKey: [BUSINESS_PROCESS_QUERY_ROOT] });
  }, [queryClient]);

  const upload = useMutation({
    mutationFn: (file: File) =>
      putBusinessProcessDraft(id, file, draft?.draft.sha256),
    onSuccess: reload,
    onError: (error: AxiosError) => {
      if (PRECONDITION_STATUSES.includes(error.response?.status ?? 0)) {
        showErrorToast(t('message.business-process-document-changed'));
        reload();
      } else {
        showErrorToast(error);
      }
    },
  });

  const handleSelectFile = useCallback(
    (files: FileList | null) => {
      const file = files?.item(0);
      if (file) {
        upload.mutate(file);
      }
    },
    [upload]
  );

  const handleDropFile = useCallback((file: File) => {
    setDroppedFile(file);
    setIsImportOpen(true);
  }, []);

  const handleDropFile = useCallback((file: File) => {
    setDroppedFile(file);
    setIsImportOpen(true);
  }, []);

  const handleChangeLinks = useCallback(
    async (change: BusinessProcessLinkChange) => {
      try {
        queryClient.setQueryData(
          linksKey,
          await patchBusinessProcessLinks(id, change)
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [id, linksKey, queryClient]
  );

  const handleUpdateMeta = useCallback(
    async (update: MetaUpdate) => {
      try {
        const saved = await patchBusinessProcess(
          id,
          compare(businessProcess, { ...businessProcess, ...update })
        );
        const merged = { ...businessProcess, ...saved };
        queryClient.setQueryData(
          businessProcessQueryKey(merged.fullyQualifiedName ?? merged.name),
          merged
        );
        if (merged.fullyQualifiedName !== fullyQualifiedName) {
          navigate(
            getEntityDetailsPath(
              EntityType.BUSINESS_PROCESS,
              merged.fullyQualifiedName ?? merged.name
            ),
            { replace: true }
          );
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [businessProcess, fullyQualifiedName, id, navigate, queryClient]
  );

  const handlePublished = useCallback(() => {
    queryClient.invalidateQueries({ queryKey: [BUSINESS_PROCESS_QUERY_ROOT] });
    queryClient.invalidateQueries({ queryKey: linksKey });
  }, [linksKey, queryClient]);

  if (isLoading) {
    return <Loader />;
  }

  if (!hasContent && !isDrawing) {
    return (
      <BusinessProcessEmpty
        canEdit={canEdit}
        onDraw={() => setIsDrawing(true)}
        onSelectFile={handleSelectFile}
      />
    );
  }

  return (
    <ProcessDesigner
      businessProcess={businessProcess}
      canEdit={canEdit}
      canPublish={canPublish}
      flags={flags}
      initialDraft={draft}
      key={`${id}:${generation}`}
      links={links}
      renderActions={({ xml: current, replaceXml }) => (
        <>
          {canEdit && (
            <BusinessProcessImportAction
              businessProcessId={id}
              displayName={getEntityName(businessProcess)}
              droppedFile={droppedFile}
              isOpen={isImportOpen}
              processId={name}
              replaceXml={replaceXml}
              onLinked={() =>
                queryClient.invalidateQueries({ queryKey: linksKey })
              }
              onOpenChange={(open) => {
                setIsImportOpen(open);
                if (!open) {
                  setDroppedFile(undefined);
                }
              }}
            />
          )}
          <BusinessProcessExportMenu
            getSource={() => ({
              xml: current,
              businessProcess,
              links: (links?.links ?? []).filter(
                ({ dangling, deleted }) => !dangling && !deleted
              ),
            })}
            isDisabled={!current}
          />
        </>
      )}
      xml={xml}
      onChangeLinks={handleChangeLinks}
      onDropFile={canEdit ? handleDropFile : undefined}
      onPublished={handlePublished}
      onReload={reload}
      onUpdateMeta={handleUpdateMeta}
    />
  );
};

export default BusinessProcessDiagram;
