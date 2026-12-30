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
  Typography,
} from '@openmetadata/ui-core-components';
import { ZoomIn, ZoomOut } from '@openmetadata/ui-core-components/icons';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import { useFilePreviewContent } from '../../../../hooks/useFilePreviewContent';
import { handleAssetDownload } from '../../../../utils/ContextCenterPureUtils';
import FilePreviewer from '../../../common/FilePreviewer/FilePreviewer';
import { PreviewRendererId } from '../../../common/FilePreviewer/FilePreviewer.types';
import { resolveRenderer } from '../../../common/FilePreviewer/FilePreviewer.utils';
import Loader from '../../../common/Loader/Loader';
import { stepZoom, ZOOM_MAX, ZOOM_MIN } from './documentPage.utils';

const PICTURES = new Set([PreviewRendererId.Image, PreviewRendererId.Pdf]);

const DocumentPreview: FC<{ file: ContextFile }> = ({ file }) => {
  const { t } = useTranslation();
  const [zoom, setZoom] = useState(1);
  const { status, blob } = useFilePreviewContent(file);
  const isPicture = PICTURES.has(
    resolveRenderer({
      fileExtension: file.fileExtension,
      fileName: file.displayName ?? file.name,
      fileType: file.fileType,
      mimeType: file.contentType,
    })
  );

  if (status === 'too-large' || status === 'error') {
    return (
      <Box
        align="center"
        className="tw:p-8"
        data-testid={`document-preview-${status}`}
        direction="col"
        gap={3}>
        <Typography color="secondary">
          {t(
            status === 'too-large'
              ? 'message.file-too-large-to-preview'
              : 'message.file-preview-render-failed'
          )}
        </Typography>
        <Button size="sm" onPress={() => handleAssetDownload(file)}>
          {t('label.download')}
        </Button>
      </Box>
    );
  }

  if (!blob) {
    return <Loader />;
  }

  return (
    <Box className="tw:h-full tw:min-h-0" direction="col">
      <Box align="center" className="tw:px-4 tw:py-2" gap={1} justify="end">
        <ButtonUtility
          data-testid="zoom-out"
          icon={ZoomOut}
          isDisabled={zoom <= ZOOM_MIN}
          size="xs"
          tooltip={t('label.zoom-out')}
          onPress={() => setZoom((current) => stepZoom(current, -1))}
        />
        <Typography data-testid="zoom-level" size="text-xs">
          {`${Math.round(zoom * 100)}%`}
        </Typography>
        <ButtonUtility
          data-testid="zoom-in"
          icon={ZoomIn}
          isDisabled={zoom >= ZOOM_MAX}
          size="xs"
          tooltip={t('label.zoom-in')}
          onPress={() => setZoom((current) => stepZoom(current, 1))}
        />
      </Box>
      <div className="tw:min-h-0 tw:flex-1 tw:overflow-auto">
        {/* Zooming the wrapper scales every file type. Text wraps again; a picture of a page fits the
            space it has, so that space has to grow with it. */}
        <div
          className="tw:mx-auto"
          data-testid="document-preview-content"
          style={{ zoom, width: isPicture ? `${zoom * 100}%` : undefined }} // style-guard-allow: the zoom level the person picked
        >
          <FilePreviewer
            content={blob}
            fileExtension={file.fileExtension}
            fileId={file.id}
            fileName={file.displayName ?? file.name}
            fileType={file.fileType}
            mimeType={file.contentType}
          />
        </div>
      </div>
    </Box>
  );
};

export default DocumentPreview;
