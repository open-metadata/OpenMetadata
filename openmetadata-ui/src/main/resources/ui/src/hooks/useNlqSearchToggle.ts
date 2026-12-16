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
import { useCurrentUserPreferences } from './currentUserStore/useCurrentUserStore';
import { useSearchStore } from './useSearchStore';

/**
 * Natural-language search on/off, shared by every search that offers it. The
 * choice is the user's persisted preference, so Explore and the AI-mode search
 * modal always agree on it.
 */
export const useNlqSearchToggle = () => {
  const { isNLPEnabled, isNLPActive, setNLPActive, initNLP } = useSearchStore();
  const {
    preferences: { isNLPActive: persistedNLPActive },
    setPreference,
  } = useCurrentUserPreferences();

  useEffect(() => {
    initNLP();
    if (persistedNLPActive !== undefined) {
      setNLPActive(persistedNLPActive);
    }
  }, [initNLP, persistedNLPActive, setNLPActive]);

  /** Flips the choice and returns the new value. */
  const toggle = useCallback(() => {
    const next = !isNLPActive;
    setNLPActive(next);
    setPreference({ isNLPActive: next });

    return next;
  }, [isNLPActive, setNLPActive, setPreference]);

  return { isEnabled: isNLPEnabled, isActive: isNLPActive, toggle };
};
