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

import { Tooltip } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { FC, KeyboardEvent, RefObject, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_CONTENTS } from './ArticlePage.styles';
import { ContentsEntry, getLineGap } from './contents.utils';
import { useContents } from './useContents';

interface ArticleContentsProps {
  title: string;
  /** The element the text scrolls in. */
  scrollerRef: RefObject<HTMLElement>;
}

/** Long headings are cut off; their whole text waits for a pointer that stays. */
const TITLE_DELAY = 1000;

const LINE_WIDTHS: Record<ContentsEntry['level'], string> = {
  title: 'tw:w-[13px]',
  heading: 'tw:w-[13px]',
  smallHeading: 'tw:w-[7px]',
};

const leaveContents = () => {
  if (document.activeElement instanceof HTMLElement) {
    document.activeElement.blur();
  }
};

/** Shows how far someone has read, and takes them to another heading. */
const ArticleContents: FC<ArticleContentsProps> = ({ title, scrollerRef }) => {
  const { t } = useTranslation();
  /** Opened by a press, which also works without a pointer that hovers. */
  const [isOpen, setIsOpen] = useState(false);
  const { headings, active, goTo } = useContents(scrollerRef);
  if (headings.length < 2) {
    return null;
  }
  const entries: ContentsEntry[] = [
    { id: 'title', text: title, level: 'title' },
    ...headings,
  ];

  const handleKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      setIsOpen(false);
      leaveContents();
    }
  };

  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- Escape closes what its buttons opened
    <nav
      aria-label={t('label.contents')}
      className={ARTICLE_CONTENTS.nav}
      data-open={isOpen || undefined}
      onKeyDown={handleKey}
      onMouseEnter={() => setIsOpen(false)}>
      <button
        aria-expanded={isOpen}
        aria-label={t('label.show-contents')}
        className={ARTICLE_CONTENTS.rail}
        style={{ gap: getLineGap(entries.length) }} // style-guard-allow: the lines get closer as there are more
        type="button"
        onClick={() => setIsOpen(!isOpen)}>
        {entries.map(({ id, level }, index) => (
          <span
            className={
              index === active
                ? classNames(ARTICLE_CONTENTS.lineOn, 'tw:w-5')
                : classNames(ARTICLE_CONTENTS.line, LINE_WIDTHS[level])
            }
            key={id}
          />
        ))}
      </button>
      <div className={ARTICLE_CONTENTS.panel} data-contents-panel="">
        <div className={ARTICLE_CONTENTS.list}>
          {entries.map(({ id, level, text }, index) => (
            <div
              className={
                index === active
                  ? ARTICLE_CONTENTS.entryOn
                  : ARTICLE_CONTENTS.entry
              }
              key={id}>
              <Tooltip delay={TITLE_DELAY} placement="right" title={text}>
                <button
                  aria-current={index === active}
                  className={classNames(
                    ARTICLE_CONTENTS.link,
                    level === 'smallHeading' ? 'tw:pl-[25px]' : 'tw:pl-[9px]'
                  )}
                  type="button"
                  onClick={() => {
                    goTo(index);
                    setIsOpen(false);
                    leaveContents();
                  }}>
                  {text}
                </button>
              </Tooltip>
            </div>
          ))}
        </div>
      </div>
    </nav>
  );
};

export default ArticleContents;
