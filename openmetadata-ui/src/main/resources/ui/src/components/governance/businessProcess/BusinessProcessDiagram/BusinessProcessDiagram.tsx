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
import {
  Box,
  Button,
  FileUploadDropZone,
} from '@openmetadata/ui-core-components';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import {
  getBusinessProcessDocument,
  getBusinessProcessLinks,
  patchBusinessProcessLinks,
  putBusinessProcessDocument,
} from '../../../../rest/businessProcessAPI';
import { BUSINESS_PROCESS_QUERY_ROOT } from '../../../../rest/queries/businessProcessQuery';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import CreatePlaceholder from '../../../common/EmptyPlaceholder/CreatePlaceholder';
import Loader from '../../../common/Loader/Loader';
import BusinessProcessExportMenu from '../BusinessProcessExchange/BusinessProcessExportMenu';
import BusinessProcessImportAction from '../BusinessProcessExchange/BusinessProcessImportAction';
import ProcessDesigner from '../ProcessDesigner/ProcessDesigner';
import {
  BPMN_ACCEPTED_FILE_TYPES,
  PRECONDITION_STATUSES,
} from './BusinessProcessDiagram.constants';

interface BusinessProcessDiagramProps {
  canEdit: boolean;
  businessProcess: BusinessProcess;
}

/** Loads a business process's document and links and opens them in the designer. */
const BusinessProcessDiagram = ({
  canEdit,
  businessProcess,
}: BusinessProcessDiagramProps) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [isDrawing, setIsDrawing] = useState(false);
  const [isImportOpen, setIsImportOpen] = useState(false);
  const [droppedFile, setDroppedFile] = useState<File>();
  const { id, name, fullyQualifiedName = name } = businessProcess;
  const sha256 = businessProcess.document?.sha256;
  const linksKey = useMemo(() => ['businessProcessLinks', id], [id]);

  const { data: xml, isLoading } = useQuery({
    queryKey: ['businessProcessDocument', id, sha256],
    queryFn: () => getBusinessProcessDocument(id),
    enabled: Boolean(sha256),
  });
  const { data: links } = useQuery({
    queryKey: linksKey,
    queryFn: () => getBusinessProcessLinks(id),
  });

  const refresh = useCallback(() => {
    queryClient.invalidateQueries({ queryKey: [BUSINESS_PROCESS_QUERY_ROOT] });
    queryClient.invalidateQueries({ queryKey: linksKey });
  }, [linksKey, queryClient]);

  const upload = useMutation({
    mutationFn: (file: File) => putBusinessProcessDocument(id, file, sha256),
    onSuccess: refresh,
    onError: (error: AxiosError) => {
      if (PRECONDITION_STATUSES.includes(error.response?.status ?? 0)) {
        showErrorToast(t('message.business-process-document-changed'));
        queryClient.invalidateQueries({
          queryKey: [BUSINESS_PROCESS_QUERY_ROOT],
        });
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

  if (!sha256 && !isDrawing) {
    return (
      <div
        className="tw:relative tw:min-h-96"
        data-testid="business-process-empty">
        <CreatePlaceholder
          description={t('message.business-process-no-document')}
          footer={
            canEdit ? (
              <Box align="center" direction="col" gap={3}>
                <FileUploadDropZone
                  accept={BPMN_ACCEPTED_FILE_TYPES.join(',')}
                  allowsMultiple={false}
                  clickToUploadLabel={t('label.upload')}
                  data-testid="business-process-dropzone"
                  input-data-testid="business-process-upload-input"
                  orDragAndDropLabel={t('label.or-drag-and-drop')}
                  onDropFiles={handleSelectFile}
                />
                <Button
                  color="secondary"
                  data-testid="business-process-draw"
                  size="sm"
                  onPress={() => setIsDrawing(true)}>
                  {t('label.draw')}
                </Button>
              </Box>
            ) : undefined
          }
          title={t('label.no-entity', { entity: t('label.process') })}
        />
      </div>
    );
  }

  if (sha256 && (isLoading || xml === undefined)) {
    return <Loader />;
  }

  return (
    <ProcessDesigner
      canEdit={canEdit}
      fullyQualifiedName={fullyQualifiedName}
      id={id}
      key={sha256 ?? 'new'}
      links={links}
      name={name}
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
      sha256={sha256}
      title={getEntityName(businessProcess)}
      xml={xml}
      onChangeLinks={handleChangeLinks}
      onDropFile={canEdit ? handleDropFile : undefined}
      onSaved={refresh}
    />
  );
};

export default BusinessProcessDiagram;
