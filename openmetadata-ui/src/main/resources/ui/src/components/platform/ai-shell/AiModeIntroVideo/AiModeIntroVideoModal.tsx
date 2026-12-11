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

import { useTranslation } from 'react-i18next';
import { PLAYER_DIALOG_BODY_CLASS } from '../../../Learning/ResourcePlayer/ResourcePlayer.constants';
import {
  ResourcePlayerDialog,
  ResourcePlayerFrame,
} from '../../../Learning/ResourcePlayer/ResourcePlayerModal.component';
import { ResourcePlayerHeaderContent } from '../../../Learning/ResourcePlayer/ResourcePlayerModal.interface';
import { VideoPlayer } from '../../../Learning/ResourcePlayer/VideoPlayer.component';
import { AI_MODE_INTRO_VIDEO_URL } from './AiModeIntroVideo.constants';

interface AiModeIntroVideoModalProps {
  onClose: () => void;
}

const AiModeIntroVideoModal = ({ onClose }: AiModeIntroVideoModalProps) => {
  const { t } = useTranslation();
  const title = t('message.ai-mode-intro-video-title');

  const header: ResourcePlayerHeaderContent = {
    title,
    description: t('message.ai-mode-intro-video-description'),
    badges: [
      // Not `label.all-users`: Collate defines that key as sentence-case
      // "All users" for its billing pages, and its locales override OSS ones.
      { label: t('label.all-user-plural'), color: 'blue-light' },
      { label: t('label.whats-new'), color: 'blue' },
    ],
    chips: [t('label.home'), t('label.ai-mode'), t('label.navigation')],
  };

  return (
    <ResourcePlayerDialog
      isOpen
      aria-label={title}
      data-testid="ai-mode-intro-video-dialog"
      onClose={onClose}>
      <ResourcePlayerFrame
        className={PLAYER_DIALOG_BODY_CLASS}
        header={header}
        onClose={onClose}>
        <VideoPlayer title={title} url={AI_MODE_INTRO_VIDEO_URL} />
      </ResourcePlayerFrame>
    </ResourcePlayerDialog>
  );
};

export default AiModeIntroVideoModal;
