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
import { Box, ButtonUtility, FileIcon } from '@openmetadata/ui-core-components';
import { Download01, Maximize01 } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import {
  extractFileMemories,
  getContextFileById,
} from '../../../../rest/assetAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getDocumentsListHref } from '../../../../utils/ContextCenterMenuUtils';
import {
  formatBytes,
  handleAssetDownload,
} from '../../../../utils/ContextCenterPureUtils';
import { getShortRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { getFileExtractionAction } from '../../../../utils/discovery/context-center/memoryExtraction.utils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import ContextCenterHeader from '../../../ContextCenter/ContextCenterHeader/ContextCenterHeader.component';
import DocumentStatusBadge from '../../../ContextCenter/DocumentStatusBadge/DocumentStatusBadge.component';
import MemoryExtractionButton from '../MemoryExtractionButton/MemoryExtractionButton';

interface DocumentPageHeaderProps {
  file: ContextFile;
  onFileRefreshed: (file: ContextFile) => void;
  onFullScreen: () => void;
}

const DocumentPageHeader: FC<DocumentPageHeaderProps> = ({
  file,
  onFileRefreshed,
  onFullScreen,
}) => {
  const { t } = useTranslation();
  const listPath = contextCenterClassBase.getDocumentsListPath();
  const name = getEntityName(file);
  const facts = [
    formatBytes(file.fileSize),
    file.memoryCount
      ? t('label.memory-count', { count: file.memoryCount })
      : undefined,
    file.owners?.map(getEntityName).join(', '),
    file.updatedAt
      ? t('message.updated-relative', {
          time: getShortRelativeTime(file.updatedAt),
        })
      : undefined,
  ];

  return (
    <ContextCenterHeader
      actionsSlot={
        <Box align="center" gap={2}>
          <MemoryExtractionButton<ContextFile>
            action={getFileExtractionAction(file)}
            documentId={file.id}
            labelKey="label.process-file"
            owners={file.owners}
            reload={() => getContextFileById(file.id)}
            request={() => extractFileMemories(file.id)}
            onUpdate={onFileRefreshed}
          />
          <ButtonUtility
            data-testid="download-document"
            icon={Download01}
            size="sm"
            tooltip={t('label.download')}
            onPress={() => handleAssetDownload(file)}
          />
          <ButtonUtility
            data-testid="full-screen-document"
            icon={Maximize01}
            size="sm"
            tooltip={t('label.full-screen')}
            onPress={onFullScreen}
          />
        </Box>
      }
      badge={<DocumentStatusBadge file={file} />}
      breadcrumbs={[
        { label: t('label.document-plural'), href: listPath },
        ...(file.folder
          ? [
              {
                label: getEntityName(file.folder),
                href: getDocumentsListHref(listPath, file.folder.id),
              },
            ]
          : []),
        { label: name },
      ]}
      icon={
        <FileIcon
          className="tw:size-10 tw:shrink-0"
          theme="light"
          type={file.fileExtension ?? ''}
          variant="default"
        />
      }
      subtitle={facts.filter(Boolean).join(' · ')}
      title={name}
    />
  );
};

export default DocumentPageHeader;
