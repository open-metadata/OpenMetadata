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
import classNames from 'classnames';
import React, { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { getSafeEmbedUrl } from '../../../utils/StringUtils';
import Loader from '../../common/Loader/Loader';
import {
  PLAYER_CONTAINER_CLASS,
  PLAYER_IFRAME_CLASS,
  PLAYER_LOADING_CLASS,
  PLAYER_WRAPPER_CLASS,
} from './ResourcePlayer.constants';

interface StorylaneTourProps {
  url: string;
  title: string;
  /** Fill the caller's space instead of the player's 16:9 box. */
  fill?: boolean;
  /** Layout only: placement and size in the caller. */
  className?: string;
}

export const StorylaneTour: React.FC<StorylaneTourProps> = ({
  url,
  title,
  fill = false,
  className,
}) => {
  const { t } = useTranslation();
  const [isLoading, setIsLoading] = useState(true);
  // Same rule as VideoPlayer: refuse non-web and same-origin URLs.
  const tourUrl = getSafeEmbedUrl(url);

  const handleLoad = useCallback(() => {
    setIsLoading(false);
  }, []);

  if (!tourUrl) {
    return (
      <div className="tw:p-4">
        <Typography as="span" size="text-sm">
          {t('label.invalid-url')}
        </Typography>
      </div>
    );
  }

  return (
    <div
      className={classNames(
        'storylane-tour-wrapper',
        fill
          ? 'storylane-tour-wrapper--fill tw:flex tw:items-center tw:justify-center'
          : PLAYER_WRAPPER_CLASS,
        className
      )}>
      <div
        className={classNames(
          'storylane-tour-container',
          fill
            ? 'tw:relative tw:h-full tw:w-full tw:overflow-hidden'
            : PLAYER_CONTAINER_CLASS
        )}>
        {isLoading && (
          <div className={`storylane-tour-loading ${PLAYER_LOADING_CLASS}`}>
            <Loader />
          </div>
        )}
        {/* eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- onLoad hides spinner */}
        <iframe
          className={`storylane-tour-iframe ${PLAYER_IFRAME_CLASS}`}
          frameBorder="0"
          sandbox="allow-scripts allow-same-origin allow-presentation allow-popups allow-forms"
          src={tourUrl}
          title={title}
          onLoad={handleLoad}
        />
      </div>
    </div>
  );
};
