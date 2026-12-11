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

import { Box, Typography } from '@openmetadata/ui-core-components';
import React, { useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { LearningResource } from '../../../rest/learningResourceAPI';
import { getSafeEmbedUrl } from '../../../utils/StringUtils';
import Loader from '../../common/Loader/Loader';
import {
  PLAYER_CONTAINER_CLASS,
  PLAYER_IFRAME_CLASS,
  PLAYER_LOADING_CLASS,
  PLAYER_PADDING_CLASS,
} from './ResourcePlayer.constants';

interface VideoPlayerProps {
  resource: LearningResource;
}

const YOUTUBE_HOSTNAMES = new Set([
  'youtube.com',
  'www.youtube.com',
  'm.youtube.com',
  'youtu.be',
]);

const VIMEO_HOSTNAMES = new Set([
  'vimeo.com',
  'www.vimeo.com',
  'player.vimeo.com',
]);

const buildYouTubeEmbedUrl = (videoId: string) =>
  `https://www.youtube.com/embed/${videoId}?enablejsapi=1&origin=${window.location.origin}`;

const getYouTubeEmbedUrl = (parsedUrl: URL, originalUrl: string): string => {
  const hostname = parsedUrl.hostname.toLowerCase();

  if (hostname === 'youtu.be') {
    // Short URL: https://youtu.be/<videoId>?...
    const pathParts = parsedUrl.pathname.split('/').filter(Boolean);
    const videoId = pathParts[0] || '';

    return videoId ? buildYouTubeEmbedUrl(videoId) : originalUrl;
  }

  if (parsedUrl.pathname.startsWith('/watch')) {
    // Watch URL: https://www.youtube.com/watch?v=<videoId>&...
    const videoId = parsedUrl.searchParams.get('v') || '';

    return videoId ? buildYouTubeEmbedUrl(videoId) : originalUrl;
  }

  if (parsedUrl.pathname.startsWith('/embed/')) {
    // Already an embed URL; preserve as-is.
    return originalUrl;
  }

  return originalUrl;
};

const getVimeoEmbedUrl = (parsedUrl: URL, originalUrl: string): string => {
  // Vimeo URL: https://vimeo.com/<videoId> or https://player.vimeo.com/video/<videoId>
  const pathParts = parsedUrl.pathname.split('/').filter(Boolean);
  // For both vimeo.com/<id> and player.vimeo.com/video/<id>, the last path segment is typically the video ID.
  const videoId = pathParts[pathParts.length - 1] || '';

  return videoId ? `https://player.vimeo.com/video/${videoId}` : originalUrl;
};

// Takes a URL getSafeEmbedUrl has already accepted, so it always parses.
const getEmbedUrl = (url: string): string => {
  const parsedUrl = new URL(url);
  const hostname = parsedUrl.hostname.toLowerCase();

  if (YOUTUBE_HOSTNAMES.has(hostname)) {
    // Handle different YouTube URL formats
    return getYouTubeEmbedUrl(parsedUrl, url);
  }

  if (VIMEO_HOSTNAMES.has(hostname)) {
    return getVimeoEmbedUrl(parsedUrl, url);
  }

  return url;
};

export const VideoPlayer: React.FC<VideoPlayerProps> = ({ resource }) => {
  const { t } = useTranslation();
  const [isLoading, setIsLoading] = useState(true);

  // allow-scripts with allow-same-origin: refuse non-web and same-origin URLs.
  const embedUrl = useMemo(() => {
    const safeUrl = getSafeEmbedUrl(resource.source.url);

    return safeUrl && getEmbedUrl(safeUrl);
  }, [resource.source.url]);

  const handleLoad = useCallback(() => {
    setIsLoading(false);
  }, []);

  if (!embedUrl) {
    return (
      <div className="tw:p-4">
        <Typography as="span" size="text-sm">
          {t('label.invalid-url')}
        </Typography>
      </div>
    );
  }

  return (
    <Box
      align="center"
      className={`video-player-wrapper ${PLAYER_PADDING_CLASS}`}
      justify="center">
      <div className={`video-player-container ${PLAYER_CONTAINER_CLASS}`}>
        {isLoading && (
          <div className={`video-player-loading ${PLAYER_LOADING_CLASS}`}>
            <Loader />
          </div>
        )}
        {/* eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- lifecycle, not interaction */}
        <iframe
          allowFullScreen
          allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; fullscreen"
          className={`video-player-iframe ${PLAYER_IFRAME_CLASS}`}
          frameBorder="0"
          sandbox="allow-scripts allow-same-origin allow-presentation allow-popups"
          src={embedUrl}
          title={resource.displayName || resource.name}
          onLoad={handleLoad}
        />
      </div>
    </Box>
  );
};
