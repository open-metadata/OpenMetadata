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

import { RefObject, useEffect, useRef, useState } from 'react';

export const useElementInView = (
  options: IntersectionObserverInit
): [RefObject<Element>, boolean] => {
  const elementRef = useRef<Element>(null);

  const [isInView, setIsInView] = useState(false);

  const handleObserve = (entries: IntersectionObserverEntry[]) => {
    // A busy main thread can batch several changes into one callback, oldest
    // first; only the last entry is the element's current state.
    setIsInView(entries[entries.length - 1].isIntersecting);
  };

  useEffect(() => {
    const observer = new IntersectionObserver(handleObserve, options);
    if (elementRef.current) {
      observer.observe(elementRef.current);
    }

    return () => {
      if (elementRef.current) {
        observer.unobserve(elementRef.current);
      }
    };
  }, [elementRef, options]);

  return [elementRef, isInView];
};
