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

import {
  Alert,
  Box,
  Button,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { LinkExternal01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import React, { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { LearningResource } from '../../../rest/learningResourceAPI';
import { getSanitizeContent } from '../../../utils/sanitize.utils';
import { getSafeHttpUrl } from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import Loader from '../../common/Loader/Loader';
import RichTextEditorPreviewerV1 from '../../common/RichTextEditor/RichTextEditorPreviewerV1';
import {
  ARTICLE_CARD_CLASS,
  ARTICLE_STATE_CLASS,
  PLAYER_MAX_HEIGHT_CLASS,
  PLAYER_PADDING_CLASS,
} from './ResourcePlayer.constants';

interface ArticleViewerProps {
  resource: LearningResource;
}

export const ArticleViewer: React.FC<ArticleViewerProps> = ({ resource }) => {
  const { t } = useTranslation();
  const [content, setContent] = useState<string>('');
  const [isLoading, setIsLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const fetchContent = useCallback(async () => {
    try {
      setIsLoading(true);
      setError(null);

      // Check for embedded content in embedConfig first
      if (resource.source.embedConfig?.content) {
        setContent(
          getSanitizeContent(resource.source.embedConfig.content as string)
        );
      } else if (resource.source.url.startsWith('http')) {
        const response = await fetch(resource.source.url);
        if (!response.ok) {
          throw new Error(`Failed to fetch article: ${response.statusText}`);
        }
        const text = await response.text();
        setContent(getSanitizeContent(text));
      } else {
        setContent(getSanitizeContent(resource.source.url));
      }
    } catch (err) {
      const errorMessage =
        err instanceof Error ? err.message : 'Failed to load article';
      setError(errorMessage);
      showErrorToast(err as AxiosError, t('server.article-fetch-error'));
    } finally {
      setIsLoading(false);
    }
  }, [resource.source.url, resource.source.embedConfig, t]);

  useEffect(() => {
    fetchContent();
  }, [fetchContent]);

  if (isLoading) {
    return (
      <Box
        align="start"
        className={`article-viewer-wrapper ${PLAYER_PADDING_CLASS}`}
        justify="center">
        <Card
          className={`article-viewer-loading ${ARTICLE_CARD_CLASS}`}
          variant="muted">
          <Card.Content>
            <Box
              align="center"
              className={ARTICLE_STATE_CLASS}
              justify="center">
              <Box align="center" direction="col" gap={2}>
                <Loader />
                <Typography className="tw:text-brand-secondary">
                  {t('label.loading-article')}
                </Typography>
              </Box>
            </Box>
          </Card.Content>
        </Card>
      </Box>
    );
  }

  if (error) {
    return (
      <Box
        align="start"
        className={`article-viewer-wrapper ${PLAYER_PADDING_CLASS}`}
        justify="center">
        <Card
          className={`article-viewer-error ${ARTICLE_CARD_CLASS}`}
          variant="muted">
          <Card.Content>
            <Box
              align="center"
              className={ARTICLE_STATE_CLASS}
              justify="center">
              <Alert
                rightContent={
                  <Button
                    color="link-color"
                    href={getSafeHttpUrl(resource.source.url)}
                    iconLeading={LinkExternal01}
                    rel="noopener noreferrer"
                    size="sm"
                    target="_blank">
                    {t('label.open-original')}
                  </Button>
                }
                title={t('message.failed-to-load-article')}
                variant="error">
                {error}
              </Alert>
            </Box>
          </Card.Content>
        </Card>
      </Box>
    );
  }

  return (
    <Box
      align="start"
      className={`article-viewer-wrapper ${PLAYER_PADDING_CLASS}`}
      justify="center">
      <Card
        className={`article-viewer-container ${ARTICLE_CARD_CLASS}`}
        variant="muted">
        <Card.Content
          className={`tw:overflow-y-auto ${PLAYER_MAX_HEIGHT_CLASS}`}>
          <div className="article-viewer-content tw:mx-auto tw:max-w-200">
            <RichTextEditorPreviewerV1
              enableSeeMoreVariant={false}
              markdown={content}
            />
          </div>
        </Card.Content>
      </Card>
    </Box>
  );
};
