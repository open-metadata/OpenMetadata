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

import { isEqual } from 'lodash';
import { RefObject, useCallback, useEffect, useRef, useState } from 'react';
import {
  ContentsEntry,
  countReached,
  findHeadings,
  toEntry,
} from './contents.utils';

/** How far above a heading the text stops when someone goes to it. */
const SPACE_ABOVE = 6;
/** How long scrolling to a heading may take, while the headings passed on the way do not count. */
const JUMP_TIME = 900;

const getTop = (scroller: HTMLElement, heading: HTMLElement) =>
  heading.getBoundingClientRect().top - scroller.getBoundingClientRect().top;

/** The headings of the text in `scrollerRef`, whatever version it shows, and which one is being read. */
export const useContents = (scrollerRef: RefObject<HTMLElement>) => {
  const [headings, setHeadings] = useState<ContentsEntry[]>([]);
  /** The entry being read: the title, then the headings. */
  const [active, setActive] = useState(0);
  const jumpRef = useRef<ReturnType<typeof setTimeout>>();

  useEffect(() => {
    const scroller = scrollerRef.current;
    if (!scroller) {
      return undefined;
    }
    let frame = 0;
    const read = () => {
      const found = findHeadings(scroller);
      const next = found.map(toEntry);
      setHeadings((known) => (isEqual(known, next) ? known : next));
      if (jumpRef.current === undefined) {
        setActive(
          countReached(found.map((heading) => getTop(scroller, heading)))
        );
      }
    };
    const readSoon = () => {
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(read);
    };
    const observer = new MutationObserver(readSoon);
    observer.observe(scroller, {
      attributeFilter: ['hidden'],
      characterData: true,
      childList: true,
      subtree: true,
    });
    scroller.addEventListener('scroll', readSoon, { passive: true });
    readSoon();

    return () => {
      cancelAnimationFrame(frame);
      clearTimeout(jumpRef.current);
      observer.disconnect();
      scroller.removeEventListener('scroll', readSoon);
    };
  }, [scrollerRef]);

  const goTo = useCallback(
    (index: number) => {
      const scroller = scrollerRef.current;
      if (scroller) {
        const heading = findHeadings(scroller)[index - 1];
        const isCalm = matchMedia('(prefers-reduced-motion: reduce)').matches;
        clearTimeout(jumpRef.current);
        jumpRef.current = setTimeout(() => {
          jumpRef.current = undefined;
        }, JUMP_TIME);
        scroller.scrollTo({
          top: heading
            ? scroller.scrollTop + getTop(scroller, heading) - SPACE_ABOVE
            : 0,
          behavior: isCalm ? 'auto' : 'smooth',
        });
        setActive(index);
      }
    },
    [scrollerRef]
  );

  return { headings, active, goTo };
};
