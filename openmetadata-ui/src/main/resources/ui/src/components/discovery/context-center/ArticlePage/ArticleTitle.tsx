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
  ChangeEvent,
  FC,
  KeyboardEvent,
  useCallback,
  useLayoutEffect,
  useRef,
} from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_STYLES } from './ArticlePage.styles';

interface ArticleTitleProps {
  value: string;
  isReadOnly: boolean;
  isNew: boolean;
  onChange: (title: string) => void;
  /** Called on Enter, which continues in the first block. */
  onLeave: () => void;
}

const ArticleTitle: FC<ArticleTitleProps> = ({
  value,
  isReadOnly,
  isNew,
  onChange,
  onLeave,
}) => {
  const { t } = useTranslation();
  const ref = useRef<HTMLTextAreaElement>(null);

  useLayoutEffect(() => {
    const element = ref.current;
    if (element) {
      element.style.height = 'auto';
      element.style.height = `${element.scrollHeight}px`;
    }
  }, [value]);

  useLayoutEffect(() => {
    if (isNew) {
      ref.current?.focus();
    }
  }, [isNew]);

  const handleChange = useCallback(
    (event: ChangeEvent<HTMLTextAreaElement>) =>
      onChange(event.target.value.replace(/\s*\n\s*/g, ' ')),
    [onChange]
  );

  const handleKeyDown = useCallback(
    (event: KeyboardEvent) => {
      if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
        event.preventDefault();
        onLeave();
      }
    },
    [onLeave]
  );

  return (
    <h1>
      <textarea
        aria-label={t('label.title')}
        className={ARTICLE_STYLES.title}
        data-testid="article-title"
        placeholder={t('label.untitled')}
        readOnly={isReadOnly}
        ref={ref}
        rows={1}
        value={value}
        onChange={handleChange}
        onKeyDown={handleKeyDown}
      />
    </h1>
  );
};

export default ArticleTitle;
