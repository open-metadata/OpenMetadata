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
  ButtonUtility,
  Card,
  FileIcon,
  Typography,
} from '@openmetadata/ui-core-components';
import { XClose } from '@openmetadata/ui-core-components/icons';
import { FC, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { CONTEXT_FILE_ENTITY_TYPE } from '../../../constants/ContextCenter.constants';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import {
  extractFileMemories,
  getContextFileById,
} from '../../../rest/assetAPI';
import { formatBytes } from '../../../utils/ContextCenterPureUtils';
import { getShortRelativeTime } from '../../../utils/date-time/DateTimeUtils';
import { getFileExtractionAction } from '../../../utils/discovery/context-center/memoryExtraction.utils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import CopyButton from '../../common/CopyButton/CopyButton';
import MemoryExtractionButton from '../../discovery/context-center/MemoryExtractionButton/MemoryExtractionButton';
import DocumentStatusBadge from '../DocumentStatusBadge/DocumentStatusBadge.component';
import ExtractedMemoriesCard from '../ExtractedMemoriesCard/ExtractedMemoriesCard.component';
import DocumentGovernanceCard from './DocumentGovernanceCard';
import {
  DocumentPreviewPanelProps,
  MetaRowProps,
} from './DocumentsView.interface';

const MetaRow: FC<MetaRowProps> = ({ label, value }) => (
  <Box align="center" className="tw:py-1.5" justify="between">
    <Typography className="tw:text-quaternary" size="text-sm">
      {label}
    </Typography>
    <Typography className="tw:text-primary" size="text-sm" weight="medium">
      {value}
    </Typography>
  </Box>
);

const DocumentPreviewPanel: FC<DocumentPreviewPanelProps> = ({
  file,
  url,
  onClose,
  onFileRefreshed,
  onFileUpdated,
  isDetailLoaded = true,
}) => {
  const { t } = useTranslation();

  const { folderName, fileName, formattedFileSize } = useMemo(() => {
    return {
      folderName: getEntityName(file.folder),
      fileName: getEntityName(file),
      formattedFileSize: formatBytes(file.fileSize),
    };
  }, [file]);

  return (
    <Box
      className={
        'tw:w-100 tw:shrink-0 tw:h-full ' +
        'tw:border tw:border-l-0 tw:border-secondary tw:bg-surface ' +
        'tw:animate-in tw:slide-in-from-right tw:duration-300 tw:rounded-tr-xl tw:rounded-br-xl'
      }
      data-testid="document-preview-panel"
      direction="col">
      <Box
        align="center"
        className="tw:px-4 tw:h-12 tw:p-2 tw:border-b tw:border-secondary tw:shrink-0"
        gap={3}
        justify="between">
        <Box align="center" className="tw:max-w-[78%]" gap={2}>
          <FileIcon
            className="tw:size-6 tw:shrink-0"
            theme="light"
            type={file.fileExtension ?? ''}
            variant="default"
          />
          <div className="tw:min-w-0">
            <Typography
              ellipsis
              className="tw:flex-1"
              data-testid="preview-file-name"
              size="text-sm"
              weight="semibold">
              {fileName}
            </Typography>
          </div>
        </Box>
        <Box align="center" gap={2}>
          <CopyButton size="lg" value={url} />
          <ButtonUtility
            data-testid="close-preview-btn"
            icon={XClose}
            size="lg"
            tooltip={t('label.close')}
            onClick={onClose}
          />
        </Box>
      </Box>

      <Box
        className="tw:flex-1 tw:min-h-0 tw:overflow-y-auto tw:p-4 tw:bg-secondary"
        direction="col"
        gap={4}>
        <Card className="tw:p-4 tw:shrink-0">
          <div className="tw:mb-3">
            <Typography
              className="tw:text-quaternary tw:uppercase"
              size="text-xs"
              weight="semibold">
              {t('label.detail-plural')}
            </Typography>
          </div>
          <Box align="center" className="tw:py-1.5" justify="between">
            <Typography className="tw:text-quaternary" size="text-sm">
              {t('label.status')}
            </Typography>
            <Box align="center" gap={2}>
              <DocumentStatusBadge file={file} />
              <MemoryExtractionButton<ContextFile>
                action={getFileExtractionAction(file)}
                documentId={file.id}
                owners={file.owners}
                reload={() => getContextFileById(file.id)}
                request={() => extractFileMemories(file.id)}
                onUpdate={(refreshed) => onFileRefreshed?.(refreshed)}
              />
            </Box>
          </Box>
          {folderName && (
            <MetaRow label={t('label.folder')} value={folderName} />
          )}
          <MetaRow label={t('label.size')} value={formattedFileSize} />
          {file.updatedBy && (
            <MetaRow label={t('label.updated-by')} value={file.updatedBy} />
          )}
          {Boolean(file.updatedAt) && (
            <MetaRow
              label={t('label.updated-at')}
              value={getShortRelativeTime(file.updatedAt)}
            />
          )}
          {file.processingError && (
            <Box className="tw:py-1.5" direction="col" gap={1}>
              <Typography className="tw:text-quaternary" size="text-sm">
                {t('label.error')}
              </Typography>
              <Typography
                className="tw:text-error-primary tw:break-words"
                data-testid="processing-error"
                size="text-sm">
                {file.processingError}
              </Typography>
            </Box>
          )}
        </Card>

        <DocumentGovernanceCard
          file={file}
          isDetailLoaded={isDetailLoaded}
          onFileRefreshed={onFileRefreshed}
          onFileUpdated={onFileUpdated}
        />

        <ExtractedMemoriesCard
          sourceId={file.id}
          sourceOwners={file.owners}
          sourceType={CONTEXT_FILE_ENTITY_TYPE}
          titleClassName="tw:uppercase"
        />
      </Box>
    </Box>
  );
};

export default DocumentPreviewPanel;
