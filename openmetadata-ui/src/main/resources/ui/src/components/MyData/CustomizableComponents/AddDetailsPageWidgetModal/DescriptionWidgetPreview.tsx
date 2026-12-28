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
import { Box, Card, Typography } from '@openmetadata/ui-core-components';
import {
  Edit01,
  MessageChatSquare,
} from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import RichTextEditorPreviewerV1 from '../../../common/RichTextEditor/RichTextEditorPreviewerV1';
import { DescriptionWidgetPreviewProps } from './AddDescriptionWidgetTabContent.interface';

const PREVIEW_MAX_LENGTH = 180;

export const DescriptionWidgetPreview = ({
  style,
}: DescriptionWidgetPreviewProps) => {
  const { t } = useTranslation();

  return (
    <div
      className="tw:rounded-xl tw:border tw:border-dashed tw:border-secondary tw:bg-page tw:p-4"
      data-testid="description-widget-preview">
      <Card size="sm">
        <Card.Content>
          <Box direction="col" gap={4}>
            <Box align="center" gap={3}>
              <Typography
                as="span"
                className="tw:text-secondary"
                size="text-sm"
                weight="semibold">
                {t('label.description')}
              </Typography>
              <Edit01 aria-hidden className="tw:size-4 tw:text-fg-quaternary" />
              <MessageChatSquare
                aria-hidden
                className="tw:size-4 tw:text-fg-quaternary"
              />
            </Box>
            {/* Keyed by style so switching back to Compact collapses the text again. */}
            <RichTextEditorPreviewerV1
              enableSeeMoreVariant={style === 'compact'}
              key={style}
              markdown={t('message.description-widget-preview-sample')}
              maxLength={PREVIEW_MAX_LENGTH}
            />
          </Box>
        </Card.Content>
      </Card>
    </div>
  );
};
