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

import { RefCallback, useEffect, useState } from 'react';

export const useElementInView = (
  options: IntersectionObserverInit
): [RefCallback<Element>, boolean] => {
  // Track the live DOM node in state so the effect re-runs (and re-observes)
  // whenever a *new* node is attached via the returned callback ref. A plain
  // `useRef` is unsuitable here: its `.current` is mutated by React without
  // notifying us, so a sentinel that unmounts and later remounts (a brand-new
  // DOM node, e.g. when the activity-feed drawer swaps list<->detail view)
  // would never be re-observed and `isInView` would be stuck at `false`.
  const [node, setNode] = useState<Element | null>(null);

  const [isInView, setIsInView] = useState(false);

  const handleObserve = (entries: IntersectionObserverEntry[]) => {
    // A busy main thread can batch several changes into one callback, oldest
    // first; only the last entry is the element's current state.
    setIsInView(entries[entries.length - 1].isIntersecting);
  };

  useEffect(() => {
    const observer = new IntersectionObserver(handleObserve, options);
    if (node) {
      observer.observe(node);
    } else {
      // No observer reports on a removed sentinel, so without this a sentinel
      // unmounted while visible would keep callers loading pages.
      setIsInView(false);
    }

    return () => {
      observer.disconnect();
    };
  }, [node, options]);

  return [setNode, isInView];
};
