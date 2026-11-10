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
import { useTranslation } from 'react-i18next';
import CreatePlaceholder from '../../../common/EmptyPlaceholder/CreatePlaceholder';
import { BPMN_FILE_TYPES } from '../BusinessProcessExchange/bpmnExchange.constants';

interface BusinessProcessEmptyProps {
  canEdit: boolean;
  /** a file picked or dropped here, which goes through the import like one dropped on the canvas */
  onSelectFile: (files: FileList) => void;
  onDraw: () => void;
}

const BusinessProcessEmpty = ({
  canEdit,
  onSelectFile,
  onDraw,
}: BusinessProcessEmptyProps) => {
  const { t } = useTranslation();

  return (
    <div
      className="tw:relative tw:min-h-96"
      data-testid="business-process-empty">
      <CreatePlaceholder
        description={
          canEdit
            ? t('message.business-process-no-document')
            : t('message.business-process-nothing-published')
        }
        footer={
          canEdit ? (
            <Box align="center" direction="col" gap={3}>
              <FileUploadDropZone
                accept={BPMN_FILE_TYPES.join(',')}
                allowsMultiple={false}
                clickToUploadLabel={t('label.upload')}
                data-testid="business-process-dropzone"
                input-data-testid="business-process-upload-input"
                orDragAndDropLabel={t('label.or-drag-and-drop')}
                onDropFiles={onSelectFile}
              />
              <Button
                color="secondary"
                data-testid="business-process-draw"
                size="sm"
                onPress={onDraw}>
                {t('label.draw')}
              </Button>
            </Box>
          ) : undefined
        }
        title={t('label.no-entity', { entity: t('label.process') })}
      />
    </div>
  );
};

export default BusinessProcessEmpty;
