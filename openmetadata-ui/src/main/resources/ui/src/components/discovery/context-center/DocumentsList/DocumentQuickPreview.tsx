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
  ButtonUtility,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ChevronLeft,
  ChevronRight,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import DocumentPreview from '../DocumentPage/DocumentPreview';

interface DocumentQuickPreviewProps {
  /** The listed documents, which Next and Previous step through. */
  documents: ContextFile[];
  file: ContextFile;
  onClose: () => void;
  onOpen: (file: ContextFile) => void;
  onShow: (file: ContextFile) => void;
}

const DocumentQuickPreview: FC<DocumentQuickPreviewProps> = ({
  documents,
  file,
  onClose,
  onOpen,
  onShow,
}) => {
  const { t } = useTranslation();
  const index = documents.findIndex(({ id }) => id === file.id);
  const previous = index > 0 ? documents[index - 1] : undefined;
  const next = index >= 0 ? documents[index + 1] : undefined;

  return (
    <Card
      className="tw:flex tw:h-full tw:w-2/5 tw:min-w-90 tw:shrink-0 tw:flex-col tw:overflow-hidden"
      data-testid="document-quick-preview">
      <Box
        align="center"
        className="tw:shrink-0 tw:border-b tw:border-secondary tw:px-4 tw:py-2"
        gap={1}>
        <div className="tw:min-w-0 tw:flex-1">
          <Typography
            ellipsis
            data-testid="quick-preview-name"
            size="text-sm"
            weight="semibold">
            {getEntityName(file)}
          </Typography>
        </div>
        <ButtonUtility
          data-testid="previous-document"
          icon={ChevronLeft}
          isDisabled={!previous}
          size="sm"
          tooltip={t('label.previous')}
          onPress={() => previous && onShow(previous)}
        />
        <ButtonUtility
          data-testid="next-document"
          icon={ChevronRight}
          isDisabled={!next}
          size="sm"
          tooltip={t('label.next')}
          onPress={() => next && onShow(next)}
        />
        <Button
          color="secondary"
          data-testid="open-document"
          size="sm"
          onPress={() => onOpen(file)}>
          {t('label.open')}
        </Button>
        <ButtonUtility
          data-testid="close-quick-preview"
          icon={XClose}
          size="sm"
          tooltip={t('label.close')}
          onPress={onClose}
        />
      </Box>
      <div className="tw:min-h-0 tw:flex-1">
        <DocumentPreview file={file} key={file.id} />
      </div>
    </Card>
  );
};

export default DocumentQuickPreview;
