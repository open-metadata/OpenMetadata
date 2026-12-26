/*
 *  Copyright 2024 Collate.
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

import { Typography } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { readDriveWordDocument } from '../../../rest/assetAPI';
import Loader from '../Loader/Loader';
import { PreviewRendererProps } from './FilePreviewer.types';
import HtmlDocument from './HtmlDocument';
import { toDocumentHtml } from './htmlDocument.utils';
import UnsupportedRenderer from './UnsupportedRenderer';

/** A Word file as a page. The server reads it, since a browser can not. */
const WordRenderer = (props: PreviewRendererProps) => {
  const { fileId = '' } = props;
  const { t } = useTranslation();
  const { data, isLoading } = useQuery({
    enabled: Boolean(fileId),
    queryKey: ['driveWordDocument', fileId],
    queryFn: async () => {
      const { content, omittedPictures } = await readDriveWordDocument(fileId);

      return { html: toDocumentHtml(content), omittedPictures };
    },
    retry: false,
  });

  if (isLoading) {
    return <Loader />;
  }

  if (!data) {
    return <UnsupportedRenderer {...props} />;
  }

  return (
    <div className="tw:p-4" data-testid="word-preview">
      {Boolean(data.omittedPictures) && (
        <Typography as="p" className="tw:mb-3" color="secondary" size="text-sm">
          {t('message.file-preview-pictures-left-out')}
        </Typography>
      )}
      <HtmlDocument html={data.html} variant="page" />
    </div>
  );
};

export default WordRenderer;
