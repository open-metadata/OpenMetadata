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
  FileTrigger,
  FileUploadDropZone,
} from '@openmetadata/ui-core-components';
import {
  Download01,
  Edit01,
  UploadCloud01,
} from '@openmetadata/ui-core-components/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { lazy, useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ProcessModelLinkChange } from '../../../../generated/api/data/processModelLinkChange';
import { ProcessModel } from '../../../../generated/entity/data/processModel';
import {
  getProcessModelDocument,
  getProcessModelLinks,
  patchProcessModelLinks,
  putProcessModelDocument,
} from '../../../../rest/processModelAPI';
import { PROCESS_MODEL_QUERY_ROOT } from '../../../../rest/queries/processModelQuery';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../../AppRouter/withSuspenseFallback';
import CreatePlaceholder from '../../../common/EmptyPlaceholder/CreatePlaceholder';
import Loader from '../../../common/Loader/Loader';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import ProcessDiagramEditor from '../ProcessDiagramEditor/ProcessDiagramEditor';
import ProcessElementPanel from '../ProcessElementPanel/ProcessElementPanel';
import {
  BPMN_ACCEPTED_FILE_TYPES,
  BPMN_MEDIA_TYPE,
  PRECONDITION_STATUSES,
} from './ProcessModelDiagram.constants';

const ProcessCanvas = withSuspenseFallback(
  lazy(() => import('../ProcessCanvas/ProcessCanvas')),
  TAB_CONTENT_FALLBACK
);

interface ProcessModelDiagramProps {
  canEdit: boolean;
  processModel: ProcessModel;
}

const ProcessModelDiagram = ({
  canEdit,
  processModel,
}: ProcessModelDiagramProps) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [selectedId, setSelectedId] = useState<string>();
  const [isEditing, setIsEditing] = useState(false);
  const { id, name, fullyQualifiedName = name } = processModel;
  const sha256 = processModel.document?.sha256;
  const linksKey = useMemo(() => ['processModelLinks', id], [id]);

  const { data: xml, isLoading } = useQuery({
    queryKey: ['processModelDocument', id, sha256],
    queryFn: () => getProcessModelDocument(id),
    enabled: Boolean(sha256),
  });
  const { data: links } = useQuery({
    queryKey: linksKey,
    queryFn: () => getProcessModelLinks(id),
  });

  const parsed = useMemo(() => (xml ? parseBpmnXml(xml) : undefined), [xml]);
  const element = useMemo(
    () =>
      selectedId && parsed?.ok
        ? parsed.model.shapes.get(selectedId) ??
          parsed.model.edges.get(selectedId)
        : undefined,
    [parsed, selectedId]
  );
  const linkedElementIds = useMemo(
    () => [
      ...new Set(
        (links?.links ?? [])
          .filter(({ dangling }) => !dangling)
          .map(({ elementId }) => elementId)
      ),
    ],
    [links]
  );

  const refresh = useCallback(() => {
    setSelectedId(undefined);
    queryClient.invalidateQueries({ queryKey: [PROCESS_MODEL_QUERY_ROOT] });
    queryClient.invalidateQueries({ queryKey: linksKey });
  }, [linksKey, queryClient]);

  const closeEditor = useCallback(
    (shouldRefresh: boolean) => {
      setIsEditing(false);
      if (shouldRefresh) {
        refresh();
      }
    },
    [refresh]
  );

  const upload = useMutation({
    mutationFn: (file: File) => putProcessModelDocument(id, file, sha256),
    onSuccess: refresh,
    onError: (error: AxiosError) => {
      if (PRECONDITION_STATUSES.includes(error.response?.status ?? 0)) {
        showErrorToast(t('message.process-model-document-changed'));
        queryClient.invalidateQueries({ queryKey: [PROCESS_MODEL_QUERY_ROOT] });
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

  const handleChangeLinks = useCallback(
    async (change: ProcessModelLinkChange) => {
      try {
        queryClient.setQueryData(
          linksKey,
          await patchProcessModelLinks(id, change)
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [id, linksKey, queryClient]
  );

  if (isEditing) {
    return (
      <ProcessDiagramEditor
        id={id}
        name={name}
        sha256={sha256}
        xml={xml}
        onClose={closeEditor}
      />
    );
  }

  if (!sha256) {
    return (
      <div
        className="tw:relative tw:min-h-96"
        data-testid="process-model-empty">
        <CreatePlaceholder
          description={t('message.process-model-no-document')}
          footer={
            canEdit ? (
              <Box align="center" direction="col" gap={3}>
                <FileUploadDropZone
                  accept={BPMN_ACCEPTED_FILE_TYPES.join(',')}
                  allowsMultiple={false}
                  clickToUploadLabel={t('label.upload')}
                  data-testid="process-model-dropzone"
                  input-data-testid="process-model-upload-input"
                  orDragAndDropLabel={t('label.or-drag-and-drop')}
                  onDropFiles={handleSelectFile}
                />
                <Button
                  color="secondary"
                  data-testid="process-model-draw"
                  size="sm"
                  onPress={() => setIsEditing(true)}>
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

  if (isLoading || !parsed) {
    return <Loader />;
  }

  return (
    <Box direction="col" gap={3}>
      <Box gap={2} justify="end">
        {canEdit && (
          <Button
            color="secondary"
            data-testid="process-model-edit"
            iconLeading={Edit01}
            size="sm"
            onPress={() => setIsEditing(true)}>
            {t('label.edit')}
          </Button>
        )}
        {canEdit && (
          <FileTrigger
            acceptedFileTypes={BPMN_ACCEPTED_FILE_TYPES}
            data-testid="process-model-upload-input"
            onSelect={handleSelectFile}>
            <Button
              color="secondary"
              data-testid="process-model-upload"
              iconLeading={UploadCloud01}
              isLoading={upload.isPending}
              size="sm">
              {t('label.upload')}
            </Button>
          </FileTrigger>
        )}
        <Button
          color="secondary"
          data-testid="process-model-download"
          iconLeading={Download01}
          size="sm"
          onPress={() =>
            downloadFile(xml ?? '', `${name}.bpmn`, BPMN_MEDIA_TYPE)
          }>
          {t('label.download')}
        </Button>
      </Box>
      <Box className="tw:h-[70vh]" gap={3}>
        <div className="tw:min-w-0 tw:flex-1">
          <ProcessCanvas
            linkedElementIds={linkedElementIds}
            selectedElementId={selectedId}
            xml={xml ?? ''}
            onSelectElement={setSelectedId}
          />
        </div>
        <ProcessElementPanel
          canEdit={canEdit}
          element={element}
          links={links}
          processModelFqn={fullyQualifiedName}
          onChangeLinks={handleChangeLinks}
        />
      </Box>
    </Box>
  );
};

export default ProcessModelDiagram;
