/*
 *  Copyright 2022 Collate.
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
import { Button, Typography } from '@openmetadata/ui-core-components';

import classNames from 'classnames';
import { Change } from 'diff';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import TaskDescriptionPreviewer from '../../../components/common/RichTextEditor/TaskDescriptionPreviewer';

export const DiffViewNew = ({
  diffArr,
  showDescTitle = false,
}: {
  diffArr: Change[];
  className?: string;
  showDescTitle?: boolean;
}) => {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);
  const [shouldShowViewMore, setShouldShowViewMore] = useState<boolean>(false);
  const contentRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const checkHeight = () => {
      if (contentRef.current) {
        const computedStyle = window.getComputedStyle(contentRef.current);
        const lineHeight = Number.parseInt(computedStyle.lineHeight, 10);

        // Force the content to be unclamped temporarily for measurement
        (contentRef.current.style as unknown as Record<string, string>)[
          '-webkit-line-clamp'
        ] = 'none';
        contentRef.current.style.maxHeight = 'none';

        // Get the full height
        const fullHeight = contentRef.current.scrollHeight;

        // Reset the styles
        (contentRef.current.style as unknown as Record<string, string>)[
          '-webkit-line-clamp'
        ] = '';
        contentRef.current.style.maxHeight = '';

        // Calculate max height based on number of lines
        const maxLines = showDescTitle ? 3 : 2;
        const maxHeight = lineHeight * maxLines;

        setShouldShowViewMore(fullHeight > maxHeight);
      }
    };

    checkHeight();

    const timer = setTimeout(checkHeight, 200);

    return () => {
      clearTimeout(timer);
    };
  }, [diffArr, showDescTitle]);

  const contentClassName = useMemo(() => {
    if (expanded) {
      return '';
    }

    return showDescTitle
      ? 'clamp-text-3 overflow-hidden'
      : 'clamp-text-2 overflow-hidden';
  }, [expanded, showDescTitle]);

  const getDiffKey = (diff: Change) => {
    if (diff.added) {
      return `diff-${diff.value}-${diff.removed}-${diff.added}-added`;
    }
    if (diff.removed) {
      return `diff-${diff.value}-${diff.removed}-${diff.added}-removed`;
    }

    return `diff-${diff.value}-${diff.removed}-${diff.added}-normal`;
  };

  const elements = useMemo(
    () =>
      diffArr.map((diff) => {
        const key = getDiffKey(diff);

        if (diff.added) {
          return (
            <ins className="diff-added-new" data-testid="diff-added" key={key}>
              <TaskDescriptionPreviewer
                enableSeeMoreVariant={false}
                markdown={diff.value}
                showReadMoreBtn={false}
              />
            </ins>
          );
        }
        if (diff.removed) {
          return (
            <del
              className="diff-removed-new"
              data-testid="diff-removed-new"
              key={key}>
              <TaskDescriptionPreviewer
                enableSeeMoreVariant={false}
                markdown={diff.value}
                showReadMoreBtn={false}
              />
            </del>
          );
        }

        return (
          <span
            className="diff-normal-new"
            data-testid="diff-normal-new"
            key={key}>
            <TaskDescriptionPreviewer
              enableSeeMoreVariant={false}
              markdown={diff.value}
              showReadMoreBtn={false}
            />
          </span>
        );
      }),
    [diffArr]
  );

  return (
    <div
      className={classNames(
        'w-full overflow-y-auto p-md border-radius-xs tw:border-[0.5px] tw:border-secondary tw:bg-surface',
        showDescTitle
          ? 'diff-view-container-card-right-panel tw:max-h-100'
          : 'diff-view-container-card tw:max-h-50'
      )}
      style={{
        ...(showDescTitle
          ? {
              borderRadius: '12px',
            }
          : {
              padding: '20px',
              borderRadius: '8px',
              margin: '16px 0px',
            }),
      }}>
      {showDescTitle && (
        <Typography
          className="task-tab-description-header tw:text-primary"
          size="text-sm"
          weight="semibold">
          {t('label.description')}
        </Typography>
      )}
      <pre
        className="whitespace-pre-wrap m-b-0"
        data-testid="diff-container"
        style={showDescTitle ? { marginTop: '14px' } : {}}>
        {diffArr.length ? (
          <div
            className={classNames('relative', contentClassName)}
            ref={contentRef}>
            {elements}
          </div>
        ) : (
          <Typography color="secondary" data-testid="noDiff-placeholder">
            {t('label.no-diff-available')}
          </Typography>
        )}
      </pre>
      {/* Outside the <pre>, which made it monospace; a link like the
          description preview's View more, not a bordered button. */}
      {diffArr.length > 0 && shouldShowViewMore && (
        <Button
          color="link-color"
          data-testid="view-more-button"
          size="sm"
          onClick={() => setExpanded(!expanded)}>
          {expanded ? t('label.view-less') : t('label.view-more')}
        </Button>
      )}
    </div>
  );
};
