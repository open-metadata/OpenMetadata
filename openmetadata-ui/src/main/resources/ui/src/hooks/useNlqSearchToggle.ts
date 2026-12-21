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
import {
  usePersistentStorage,
  useSetCurrentUserPreference,
} from './currentUserStore/useCurrentUserStore';
import { useApplicationStore } from './useApplicationStore';
import { useSearchStore } from './useSearchStore';

/**
 * Natural-language search on/off, saved as the user's preference. Every NLQ
 * surface calls it, so it also loads the server's NLQ status (once) and
 * applies the saved choice.
 */
export const useNlqSearchToggle = () => {
  const isNLPEnabled = useSearchStore((state) => state.isNLPEnabled);
  const isNLPActive = useSearchStore((state) => state.isNLPActive);
  const setNLPActive = useSearchStore((state) => state.setNLPActive);
  const initNLP = useSearchStore((state) => state.initNLP);
  const setPreference = useSetCurrentUserPreference();
  const userName = useApplicationStore((state) => state.currentUser?.name);
  // A narrow selector: the navbar mounts this hook, and a whole-preferences
  // subscription would re-render it on every unrelated preference write.
  const savedNLPActive = usePersistentStorage((state) =>
    userName ? state.preferences[userName]?.isNLPActive : undefined
  );

  useEffect(() => {
    initNLP();
  }, [initNLP]);

  // A saved "on" outlives the server setting; restoring it while the server
  // has natural-language search off would show AI suggestions with no toggle.
  useEffect(() => {
    if (savedNLPActive !== undefined) {
      setNLPActive(isNLPEnabled && savedNLPActive);
    }
  }, [isNLPEnabled, savedNLPActive, setNLPActive]);

  /** Flips the choice and returns the new value. */
  const toggle = useCallback(() => {
    const next = !isNLPActive;
    setNLPActive(next);
    setPreference({ isNLPActive: next });

    return next;
  }, [isNLPActive, setNLPActive, setPreference]);

  return { isEnabled: isNLPEnabled, isActive: isNLPActive, toggle };
};
