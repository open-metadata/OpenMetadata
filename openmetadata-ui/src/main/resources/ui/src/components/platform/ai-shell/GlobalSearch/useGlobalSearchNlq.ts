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
import { useCallback, useEffect } from 'react';
import { useCurrentUserPreferences } from '../../../../hooks/currentUserStore/useCurrentUserStore';
import { useSearchStore } from '../../../../hooks/useSearchStore';

/**
 * Natural-language search in the AI-mode search panel. Its queries are
 * answered by Explore's NLQ search, too expensive to run per keystroke, so the
 * panel searches nothing while it is on and Enter hands the query to Explore.
 * Scoped search (e.g. chats) has no NLQ.
 */
export const useGlobalSearchNlq = (isScoped: boolean) => {
  const { isNLPEnabled, isNLPActive, setNLPActive, initNLP } = useSearchStore();
  const {
    preferences: { isNLPActive: persistedNLPActive },
    setPreference,
  } = useCurrentUserPreferences();

  // Explore applies the same persisted choice on mount, so the toggle here
  // and the one there always agree.
  useEffect(() => {
    initNLP();
    if (persistedNLPActive !== undefined) {
      setNLPActive(persistedNLPActive);
    }
  }, [initNLP, persistedNLPActive, setNLPActive]);

  const toggle = useCallback(() => {
    setNLPActive(!isNLPActive);
    setPreference({ isNLPActive: !isNLPActive });
  }, [isNLPActive, setNLPActive, setPreference]);

  const isAvailable = isNLPEnabled && !isScoped;

  return {
    isAvailable,
    isActive: isNLPActive,
    isNlq: isAvailable && isNLPActive,
    toggle,
  };
};
