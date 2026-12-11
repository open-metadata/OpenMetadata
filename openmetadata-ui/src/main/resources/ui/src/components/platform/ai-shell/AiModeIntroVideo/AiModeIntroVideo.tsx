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

import { useEffect, useState } from 'react';
import { useCurrentUserPreferences } from '../../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { AI_MODE_INTRO_VIDEO_DELAY_MS } from './AiModeIntroVideo.constants';
import AiModeIntroVideoModal from './AiModeIntroVideoModal';

/**
 * Shows where Classic pages live in AI mode: opens a few seconds into the
 * user's first visit to AI mode and never again once dismissed. Leaving AI
 * mode before then cancels it until the next visit. `AppShell` loads this
 * chunk lazily.
 *
 * ADR:2026-12-11-the-ai-mode-intro-video-opens-five-seconds-into-a-first-visit
 */
const AiModeIntroVideo = () => {
  const currentUser = useApplicationStore((state) => state.currentUser);
  const { preferences, setPreference } = useCurrentUserPreferences();
  const [isDelayOver, setIsDelayOver] = useState(false);
  // A failed save rolls the preference back; without this the modal would
  // reopen right after the user closed it instead of on their next visit.
  const [isDismissed, setIsDismissed] = useState(false);
  const isPending =
    Boolean(currentUser) && !preferences.hasSeenAiModeIntroVideo;

  useEffect(() => {
    if (!isPending) {
      return;
    }
    const timer = setTimeout(
      () => setIsDelayOver(true),
      AI_MODE_INTRO_VIDEO_DELAY_MS
    );

    return () => clearTimeout(timer);
  }, [isPending]);

  return isPending && isDelayOver && !isDismissed ? (
    <AiModeIntroVideoModal
      onClose={() => {
        setIsDismissed(true);
        setPreference({ hasSeenAiModeIntroVideo: true });
      }}
    />
  ) : null;
};

export default AiModeIntroVideo;
