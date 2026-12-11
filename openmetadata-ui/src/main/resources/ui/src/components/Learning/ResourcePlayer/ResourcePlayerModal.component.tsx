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
  Badge,
  Box,
  ButtonUtility,
  Dialog,
  Modal,
  ModalOverlay,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Maximize01,
  Minimize01,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { TFunction } from 'i18next';
import { DateTime } from 'luxon';
import React, { FC, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { PAGE_IDS, ResourceType } from '../../../constants/Learning.constants';
import type { LearningResource } from '../../../rest/learningResourceAPI';
import { getLearningResourceById } from '../../../rest/learningResourceAPI';
import { getDurationUnitLabelKey } from '../../../utils/platform/learning.utils';
import { showErrorToast } from '../../../utils/ToastUtils';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import {
  CATEGORY_BADGE_COLORS,
  LEARNING_CATEGORIES,
  ResourceCategory,
} from '../Learning.interface';
import { ArticleViewer } from './ArticleViewer.component';
import { PdfViewer } from './PdfViewer';
import { PLAYER_DIALOG_BODY_CLASS } from './ResourcePlayer.constants';
import {
  ResourcePlayerDialogProps,
  ResourcePlayerFrameProps,
  ResourcePlayerHeaderContent,
  ResourcePlayerModalProps,
} from './ResourcePlayerModal.interface';
import { StorylaneTour } from './StorylaneTour.component';
import { VideoPlayer } from './VideoPlayer.component';

const FULLSCREEN_PLAYER_CLASS = [
  'tw:flex-1 tw:min-h-0',
  'tw:[&>*]:size-full! tw:[&>*]:p-4!',
  'tw:[&>*>*]:size-full! tw:[&>*>*]:max-h-none! tw:[&>*>*]:max-w-none! tw:[&>*>*]:aspect-auto!',
].join(' ');

const getFormattedDuration = (
  resource: LearningResource,
  t: TFunction
): string | null =>
  resource.estimatedDuration
    ? `${Math.floor(resource.estimatedDuration / 60)} ${t(
        getDurationUnitLabelKey(resource.resourceType)
      )}`
    : null;

const getFormattedDate = (resource: LearningResource): string | null =>
  resource.updatedAt
    ? DateTime.fromMillis(resource.updatedAt).toFormat('LLL d, yyyy')
    : null;

const getContextLabel = (pageId: string) =>
  PAGE_IDS.find((c) => c.value === pageId)?.label ?? pageId;

const getCategoryLabel = (category: string) =>
  LEARNING_CATEGORIES[category as ResourceCategory]?.label ?? category;

const getCategoryColor = (category: string) =>
  CATEGORY_BADGE_COLORS[category as ResourceCategory] ?? 'gray';

interface ResourceHeaderProps {
  content: ResourcePlayerHeaderContent;
  isFullScreen: boolean;
  onFullScreenToggle: () => void;
  onClose?: () => void;
}

const ResourceDateDuration: FC<{ resource: LearningResource }> = ({
  resource,
}) => {
  const { t } = useTranslation();
  const formattedDate = getFormattedDate(resource);
  const formattedDuration = getFormattedDuration(resource, t);

  if (!formattedDate && !formattedDuration) {
    return null;
  }

  // The extra right margin separates the metadata from the header icon buttons,
  // which stay tightly grouped by the parent's gap.
  return (
    <Box
      align="center"
      className="tw:mr-2"
      data-testid="resource-date-duration"
      gap={1}>
      {formattedDate && (
        <Typography as="span" className="tw:text-tertiary" size="text-xs">
          {formattedDate}
        </Typography>
      )}
      {formattedDate && formattedDuration && (
        <Typography as="span" className="tw:text-quaternary" size="text-xs">
          |
        </Typography>
      )}
      {formattedDuration && (
        <Typography as="span" className="tw:text-quaternary" size="text-xs">
          {formattedDuration}
        </Typography>
      )}
    </Box>
  );
};

const getResourceHeaderContent = (
  resource: LearningResource
): ResourcePlayerHeaderContent => ({
  title: resource.displayName || resource.name,
  description: resource.description,
  badges: (resource.categories ?? []).map((category) => ({
    label: getCategoryLabel(category),
    color: getCategoryColor(category),
  })),
  chips: (resource.contexts ?? []).map((ctx) => getContextLabel(ctx.pageId)),
  meta: <ResourceDateDuration resource={resource} />,
});

const ResourceHeaderTitleRow: FC<ResourceHeaderProps> = ({
  content,
  isFullScreen,
  onFullScreenToggle,
  onClose,
}) => {
  const { t } = useTranslation();

  return (
    <Box align="start" className="tw:justify-between" gap={2}>
      <Box className="tw:flex-1 tw:min-w-0" direction="col">
        <Box align="center" className="tw:flex-wrap tw:gap-1.5">
          <Typography
            className="tw:text-primary tw:break-words"
            size="text-md"
            weight="semibold">
            {content.title}
          </Typography>
          {content.badges.map((badge) => (
            <Badge color={badge.color} key={badge.label} size="sm" type="color">
              {badge.label}
            </Badge>
          ))}
        </Box>

        {content.description && (
          <Typography
            aria-label={content.description}
            className="tw:pt-1 tw:text-[13px] tw:text-tertiary"
            size="text-sm">
            {content.description}
          </Typography>
        )}
      </Box>

      <Box align="center" className="tw:shrink-0" gap={1}>
        {content.meta}
        <ButtonUtility
          aria-label={
            isFullScreen ? t('label.exit-full-screen') : t('label.fullscreen')
          }
          data-testid={isFullScreen ? 'minimize-button' : 'maximize-button'}
          icon={isFullScreen ? Minimize01 : Maximize01}
          size="lg"
          tooltip={
            isFullScreen ? t('label.exit-full-screen') : t('label.fullscreen')
          }
          onClick={onFullScreenToggle}
        />
        {onClose && (
          <ButtonUtility
            aria-label={t('label.close')}
            data-testid="close-resource-player"
            icon={XClose}
            size="lg"
            onClick={onClose}
          />
        )}
      </Box>
    </Box>
  );
};

const ResourceHeaderMetaRow: FC<{ chips: string[] }> = ({ chips }) => {
  if (chips.length === 0) {
    return null;
  }

  return (
    <Box className="tw:flex-wrap tw:gap-2 tw:pt-3">
      {chips.map((chip) => (
        <Badge color="gray" key={chip} size="sm" type="color">
          {chip}
        </Badge>
      ))}
    </Box>
  );
};

const ResourceHeader: FC<ResourceHeaderProps> = ({
  content,
  isFullScreen,
  onFullScreenToggle,
  onClose,
}) => (
  <Box
    className={classNames(
      'tw:border-b tw:border-secondary tw:px-6 tw:py-3',
      isFullScreen && 'tw:shrink-0'
    )}
    direction="col">
    <ResourceHeaderTitleRow
      content={content}
      isFullScreen={isFullScreen}
      onClose={onClose}
      onFullScreenToggle={onFullScreenToggle}
    />
    <ResourceHeaderMetaRow chips={content.chips} />
  </Box>
);

/**
 * The player chrome — header (title, badges, chips, meta) with fullscreen and
 * close controls above the player itself. Also used for videos that are not
 * learning resources, such as the AI-mode intro.
 */
export const ResourcePlayerFrame: FC<ResourcePlayerFrameProps> = ({
  header,
  onClose,
  className,
  children,
}) => {
  const containerRef = useRef<HTMLDivElement>(null);
  const [isFullScreen, setIsFullScreen] = useState(false);

  useEffect(() => {
    const handleFullscreenChange = () => {
      setIsFullScreen(Boolean(document.fullscreenElement));
    };
    document.addEventListener('fullscreenchange', handleFullscreenChange);

    return () => {
      document.removeEventListener('fullscreenchange', handleFullscreenChange);
      if (document.fullscreenElement) {
        void document.exitFullscreen();
      }
    };
  }, []);

  const handleFullScreenToggle = async () => {
    const element = containerRef.current;
    if (!element) {
      return;
    }
    try {
      if (document.fullscreenElement) {
        await document.exitFullscreen();
        setIsFullScreen(false);
      } else {
        await element.requestFullscreen();
        setIsFullScreen(true);
      }
    } catch {
      setIsFullScreen((prev) => !prev);
    }
  };

  return (
    <Box
      className={classNames(
        'tw:flex tw:flex-col tw:min-h-0',
        isFullScreen
          ? 'tw:h-screen tw:w-screen tw:overflow-hidden tw:bg-tertiary'
          : className
      )}
      direction="col"
      ref={containerRef}>
      <ResourceHeader
        content={header}
        isFullScreen={isFullScreen}
        onClose={onClose}
        onFullScreenToggle={handleFullScreenToggle}
      />

      <Box
        className={classNames(
          'tw:w-full tw:bg-tertiary',
          isFullScreen && FULLSCREEN_PLAYER_CLASS
        )}
        direction="col">
        {children}
      </Box>
    </Box>
  );
};

interface ResourcePlayerProps {
  /** Shown while the full resource loads; the player fetches it by id. */
  resource?: LearningResource;
  resourceId: string;
  /** Renders a close button in the header when set. */
  onClose?: () => void;
  className?: string;
}

/** Header (title, badges, meta) plus the player for one learning resource. */
export const ResourcePlayer: FC<ResourcePlayerProps> = ({
  resource,
  resourceId,
  onClose,
  className,
}) => {
  const { t } = useTranslation();
  const [fetchedResource, setFetchedResource] =
    useState<LearningResource | null>(null);

  const [hasFetchFailed, setHasFetchFailed] = useState(false);
  const hasFallback = Boolean(resource);

  // Only the current id's response may land, and a failure matters only when
  // there is no list row to fall back on (the settings sub-page).
  useEffect(() => {
    let isCurrent = true;
    setFetchedResource(null);
    setHasFetchFailed(false);
    getLearningResourceById(resourceId)
      .then((data) => {
        if (isCurrent) {
          setFetchedResource(data);
        }
      })
      .catch((error) => {
        if (isCurrent) {
          setHasFetchFailed(true);
          if (!hasFallback) {
            showErrorToast(error as AxiosError);
          }
        }
      });

    return () => {
      isCurrent = false;
    };
  }, [resourceId, hasFallback]);

  const displayResource = fetchedResource ?? resource;

  if (!displayResource) {
    return hasFetchFailed ? (
      <Box className="tw:relative tw:min-h-90">
        <NoDataPlaceholder
          data-testid="resource-not-found"
          title={t('label.no-entity-found', {
            entity: t('label.learning-resource'),
          })}
        />
      </Box>
    ) : (
      <Skeleton height={400} variant="rounded" width="100%" />
    );
  }

  const renderPlayer = () => {
    switch (displayResource.resourceType) {
      case ResourceType.Video:
        return (
          <VideoPlayer
            title={displayResource.displayName || displayResource.name}
            url={displayResource.source.url}
          />
        );
      case ResourceType.Storylane:
        return (
          <StorylaneTour
            title={displayResource.displayName || displayResource.name}
            url={displayResource.source.url}
          />
        );
      case ResourceType.Article:
        return <ArticleViewer resource={displayResource} />;
      case ResourceType.PDF:
        return <PdfViewer resource={displayResource} />;
      default:
        return (
          <Typography as="span" className="tw:p-4" size="text-sm">
            {t('message.unsupported-resource-type')}
          </Typography>
        );
    }
  };

  return (
    <ResourcePlayerFrame
      className={className}
      header={getResourceHeaderContent(displayResource)}
      onClose={onClose}>
      {renderPlayer()}
    </ResourcePlayerFrame>
  );
};

/** The modal a resource player opens in; also used by the AI-mode intro video. */
export const ResourcePlayerDialog: FC<ResourcePlayerDialogProps> = ({
  'aria-label': ariaLabel,
  isOpen,
  onClose,
  'data-testid': testId,
  children,
}) => (
  <ModalOverlay
    isDismissable
    isOpen={isOpen}
    onOpenChange={(isOpenState) => {
      if (!isOpenState) {
        onClose();
      }
    }}>
    <Modal>
      <Dialog aria-label={ariaLabel} data-testid={testId} width={1143}>
        {children}
      </Dialog>
    </Modal>
  </ModalOverlay>
);

export const ResourcePlayerModal: React.FC<ResourcePlayerModalProps> = ({
  open,
  resource,
  onClose,
}) => (
  <ResourcePlayerDialog
    aria-label={resource.displayName || resource.name}
    data-testid="resource-player-dialog"
    isOpen={open}
    onClose={onClose}>
    <ResourcePlayer
      className={PLAYER_DIALOG_BODY_CLASS}
      resource={resource}
      resourceId={resource.id}
      onClose={onClose}
    />
  </ResourcePlayerDialog>
);
