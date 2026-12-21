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
import { Button } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { FC, lazy, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { DESCRIPTION_MAX_PREVIEW_CHARACTERS } from '../../../constants/constants';
import {
  formatClientContent,
  getTrimmedHtmlContent,
  isDescriptionContentEmpty,
} from '../../../utils/BlockEditorPureUtils';
import { getLanguageDirection } from '../../../utils/i18next/i18nextUtil';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import './rich-text-editor-previewerV1.less';
import { PreviewerProp } from './RichTextEditor.interface';

const BlockEditor = withSuspenseFallback(
  lazy(() => import('../../BlockEditor/BlockEditor'))
);

const RichTextEditorPreviewerV1: FC<PreviewerProp> = ({
  markdown = '',
  className = '',
  enableSeeMoreVariant = true,
  textVariant = 'black',
  showReadMoreBtn = true,
  maxLength = DESCRIPTION_MAX_PREVIEW_CHARACTERS,
  isDescriptionExpanded = false,
  reducePreviewLineClass,
  extensionOptions,
  readMoreSize = 'sm',
}) => {
  const { t, i18n } = useTranslation();
  const content = useMemo(() => formatClientContent(markdown), [markdown]);

  const [readMore, setReadMore] = useState<boolean>(false);

  const handleReadMoreToggle = () => setReadMore((pre) => !pre);

  const trimmedContent = useMemo(
    () =>
      enableSeeMoreVariant
        ? getTrimmedHtmlContent(content, maxLength)
        : content,
    [enableSeeMoreVariant, content, maxLength]
  );

  const hasReadMore = trimmedContent !== content;

  const viewerValue = readMore ? content : trimmedContent;

  const showToggle = hasReadMore && showReadMoreBtn;

  // A reused previewer (drawer prev/next) must not carry the expanded state to new text.
  useEffect(() => {
    setReadMore(Boolean(isDescriptionExpanded));
  }, [isDescriptionExpanded, markdown]);

  // if markdown is empty then show no description placeholder
  if (isDescriptionContentEmpty(markdown)) {
    return <span className="text-grey-muted">{t('label.no-description')}</span>;
  }

  return (
    <div
      className={classNames('rich-text-editor-container', className, {
        'text-right': getLanguageDirection(i18n) === 'rtl',
        'has-inline-toggle': showToggle,
      })}
      data-testid="viewer-container"
      dir={getLanguageDirection(i18n)}>
      <div
        className={classNames(
          'markdown-parser',
          textVariant,
          readMore ? '' : reducePreviewLineClass
        )}
        data-testid="markdown-parser">
        <BlockEditor
          // eslint-disable-next-line jsx-a11y/no-autofocus -- explicitly disabled; BlockEditor prop
          autoFocus={false}
          content={viewerValue}
          editable={false}
          extensionOptions={extensionOptions}
        />
      </div>
      {showToggle && (
        <span className="description-toggle">
          <Button
            color="link-color"
            data-testid={`read-${readMore ? 'less' : 'more'}-button`}
            size={readMoreSize}
            onPress={handleReadMoreToggle}>
            {readMore
              ? t('label.show-less-lowercase')
              : t('label.show-more-lowercase')}
          </Button>
        </span>
      )}
    </div>
  );
};

export default RichTextEditorPreviewerV1;
