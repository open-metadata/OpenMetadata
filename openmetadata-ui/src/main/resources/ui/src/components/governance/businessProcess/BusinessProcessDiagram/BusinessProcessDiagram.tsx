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
import { compare } from 'fast-json-patch';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import {
  BusinessProcessLinks,
  ElementLink,
} from '../../../../generated/api/data/businessProcessLinks';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { patchBusinessProcess } from '../../../../rest/businessProcessAPI';
import {
  businessProcessQueryKey,
  BUSINESS_PROCESS_QUERY_ROOT,
} from '../../../../rest/queries/businessProcessQuery';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import Loader from '../../../common/Loader/Loader';
import { exportSourceOf } from '../BusinessProcessExchange/bpmnExport.utils';
import BusinessProcessExportMenu from '../BusinessProcessExchange/BusinessProcessExportMenu';
import BusinessProcessImportAction from '../BusinessProcessExchange/BusinessProcessImportAction';
import ProcessDesigner from '../ProcessDesigner/ProcessDesigner';
import { useCanPublish } from '../ProcessDesigner/useCanPublish';
import { MetaUpdate } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.types';
import { DESIGNER_TAB } from '../ProcessView/ProcessView.constants';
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
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const canPublish = useCanPublish(businessProcess);
  // a process with nothing saved shows the designer only once the user chose to draw or import;
  // an import that has not reached the draft yet can still be cancelled back to the empty state
  const [opened, setOpened] = useState<'draw' | 'import'>();
  const [isImportOpen, setIsImportOpen] = useState(false);
  const [droppedFile, setDroppedFile] = useState<File>();
  const [generation, setGeneration] = useState(0);
  const { id, name, fullyQualifiedName = name } = businessProcess;
  const { canEditAll: canEdit } = flags;
  const { draft, hasContent, isLoading, links, linksKey, reloadLinks, xml } =
    useBusinessProcessSource(businessProcess, canEdit, generation);
  // a rename lands after its draft save, when the user may have left for the list or another process
  const onScreen = useRef<string>();
  useEffect(() => {
    onScreen.current = id;

    return () => {
      onScreen.current = undefined;
    };
  }, [id]);

  const reload = useCallback(() => {
    setOpened(undefined);
    setGeneration((current) => current + 1);
    queryClient.invalidateQueries({ queryKey: [BUSINESS_PROCESS_QUERY_ROOT] });
  }, [queryClient]);

  const handleDropFile = useCallback((file: File) => {
    setDroppedFile(file);
    setIsImportOpen(true);
  }, []);

  const closeImport = useCallback(() => {
    setIsImportOpen(false);
    setDroppedFile(undefined);
    setOpened((current) => (current === 'import' ? undefined : current));
  }, []);

  const handleSelectFile = useCallback(
    (files: FileList) => {
      const file = files.item(0);
      if (file) {
        handleDropFile(file);
        setOpened('import');
      }
    },
    [handleDropFile]
  );

  const handleLinksStored = useCallback(
    (stored: BusinessProcessLinks) =>
      queryClient.setQueryData(linksKey, stored),
    [linksKey, queryClient]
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
        if (
          merged.fullyQualifiedName !== fullyQualifiedName &&
          onScreen.current === id
        ) {
          navigate(
            getEntityDetailsPath(
              EntityType.BUSINESS_PROCESS,
              merged.fullyQualifiedName ?? merged.name,
              DESIGNER_TAB
            ),
            { replace: true }
          );
        }

        return true;
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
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

  if (!hasContent && !opened) {
    return (
      <BusinessProcessEmpty
        canEdit={canEdit}
        onDraw={() => setOpened('draw')}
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
      isAutosaveHeld={opened === 'import'}
      key={`${id}:${generation}`}
      links={links}
      renderActions={({ xml: current, replaceXml }) => (
        <>
          {canEdit && (
            <BusinessProcessImportAction
              displayName={getEntityName(businessProcess)}
              droppedFile={droppedFile}
              isOpen={isImportOpen}
              processId={name}
              replaceXml={async (next: string, imported: ElementLink[]) => {
                const outcome = await replaceXml(next, imported);
                if (outcome.isSaved) {
                  setOpened((current) => current && 'draw');
                } else if (outcome.isConflicted) {
                  // an ordinary designer with the file unsaved, under the dialog that offers the other editor's draft
                  setOpened((current) => current && 'draw');
                  closeImport();
                } else if (opened === 'import') {
                  // the process still has no draft, so it shows its empty state again
                  closeImport();
                }

                return outcome;
              }}
              onOpenChange={(open) =>
                open ? setIsImportOpen(true) : closeImport()
              }
            />
          )}
          <BusinessProcessExportMenu
            getSource={() => exportSourceOf(current, businessProcess, links)}
            isDisabled={!current}
          />
        </>
      )}
      xml={xml}
      onDropFile={canEdit ? handleDropFile : undefined}
      onLinksStored={handleLinksStored}
      onPublished={handlePublished}
      onReload={reload}
      onReloadLinks={reloadLinks}
      onUpdateMeta={handleUpdateMeta}
    />
  );
};

export default BusinessProcessDiagram;
