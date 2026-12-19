/*
 *  Copyright 2025 Collate.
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
import { FC, lazy, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  formatClientContent,
  isDescriptionContentEmpty,
} from '../../../utils/BlockEditorPureUtils';
import { getLanguageDirection } from '../../../utils/i18next/i18nextUtil';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import './rich-text-editor-previewerV1.less';
import { PreviewerProp } from './RichTextEditor.interface';

const BlockEditor = withSuspenseFallback(
  lazy(() => import('../../BlockEditor/BlockEditor'))
);

const TaskDescriptionPreviewer: FC<PreviewerProp> = ({
  markdown = '',
  className = '',
  enableSeeMoreVariant = false,
  textVariant = 'black',
  showReadMoreBtn = true,
}) => {
  const { t, i18n } = useTranslation();
  const [content, setContent] = useState<string>('');
  const [readMore, setReadMore] = useState<boolean>(false);
  const [isOverflowing, setIsOverflowing] = useState<boolean>(false);
  const contentRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    setContent(formatClientContent(markdown));
  }, [markdown]);

  useEffect(() => {
    if (contentRef.current) {
      const overflow =
        contentRef.current.scrollHeight > contentRef.current.clientHeight;
      setIsOverflowing(overflow);
      setReadMore(overflow);
    }
  }, [content]);

  const handleReadMoreToggle = () => {
    setReadMore(!readMore);
  };

  if (isDescriptionContentEmpty(markdown)) {
    return (
      <Typography color="secondary">{t('label.no-description')}</Typography>
    );
  }

  return (
    <div
      className={classNames('rich-text-editor-container', className, {
        'text-right': getLanguageDirection(i18n) === 'rtl',
      })}
      data-testid="viewer-container"
      dir={getLanguageDirection(i18n)}>
      <div
        className={classNames('markdown-parser', textVariant)}
        data-testid="markdown-parser"
        ref={contentRef}
        style={
          enableSeeMoreVariant
            ? {
                display: '-webkit-box',
                WebkitBoxOrient: 'vertical',
                WebkitLineClamp: readMore ? 'unset' : 2,
                overflow: 'hidden',
                transition: 'max-height 0.3s ease',
              }
            : undefined
        }>
        {/* eslint-disable-next-line jsx-a11y/no-autofocus -- autofocus explicitly off */}
        <BlockEditor autoFocus={false} content={content} editable={false} />
      </div>
      {isOverflowing && showReadMoreBtn && enableSeeMoreVariant && (
        <Button
          color="link-color"
          data-testid={`read-${readMore ? 'less' : 'more'}-button`}
          size="sm"
          onClick={handleReadMoreToggle}>
          {readMore
            ? t('label.show-less-lowercase')
            : t('label.show-more-lowercase')}
        </Button>
      )}
    </div>
  );
};

export default TaskDescriptionPreviewer;
