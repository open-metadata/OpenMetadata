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
import { useEffect, useMemo } from 'react';
import { useLocation } from 'react-router-dom';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import {
  getActivePageFqn,
  getFqnChain,
  getPageKey,
} from '../../../../utils/ContextCenterMenuUtils';

const NO_CHAIN: string[] = [];

/**
 * The pages from the top of the tree down to the open article, or to the folder the list is
 * filtered to. Going to one opens the tree to it and to what it holds.
 */
export const useActiveArticleChain = (): string[] => {
  const { pathname, search } = useLocation();
  const expandKeys = useContextCenterMenuStore((state) => state.expandKeys);
  const activeFqn = getActivePageFqn(
    pathname,
    search,
    contextCenterClassBase.getArticlesListPath()
  );
  const activeChain = useMemo(
    () => (activeFqn ? getFqnChain(activeFqn) : NO_CHAIN),
    [activeFqn]
  );

  // Runs once per page, so the person can close the levels afterwards.
  useEffect(() => {
    expandKeys('articles', activeChain.map(getPageKey));
  }, [activeChain, expandKeys]);

  return activeChain;
};
