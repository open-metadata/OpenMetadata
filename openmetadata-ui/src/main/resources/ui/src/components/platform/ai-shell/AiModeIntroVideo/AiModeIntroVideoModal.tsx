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

import {
  Badge,
  Box,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { Heading } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { AI_MODE_INTRO_VIDEO_EMBED_URL } from './AiModeIntroVideo.constants';

interface AiModeIntroVideoModalProps {
  /** Runs on the close button, Escape and a click outside. */
  onClose: () => void;
}

const AiModeIntroVideoModal = ({ onClose }: AiModeIntroVideoModalProps) => {
  const { t } = useTranslation();
  const title = t('message.ai-mode-intro-video-title');
  const chips = [t('label.home'), t('label.ai-mode'), t('label.navigation')];

  return (
    <ModalOverlay
      isDismissable
      isOpen
      onOpenChange={(isOpen) => {
        if (!isOpen) {
          onClose();
        }
      }}>
      <Modal>
        <Dialog
          showCloseButton
          data-testid="ai-mode-intro-video-dialog"
          dividers="scroll"
          width={1143}
          onClose={onClose}>
          <Dialog.Header className="tw:pr-12">
            <Box align="center" gap={2} wrap="wrap">
              <Heading
                className="tw:m-0 tw:text-md tw:font-semibold tw:text-primary"
                level={2}
                slot="title">
                {title}
              </Heading>
              {/* Not `label.all-users`: Collate defines that key as sentence-case
                  "All users" for its billing pages, and its locales override OSS ones. */}
              <Badge color="blue-light" size="sm" type="color">
                {t('label.all-user-plural')}
              </Badge>
              <Badge color="blue" size="sm" type="color">
                {t('label.whats-new')}
              </Badge>
            </Box>
            <Typography
              as="span"
              className="tw:block tw:pt-1"
              color="secondary"
              size="text-sm">
              {t('message.ai-mode-intro-video-description')}
            </Typography>
            <Box className="tw:pt-3" gap={2} wrap="wrap">
              {chips.map((chip) => (
                <Badge color="gray" key={chip} size="sm" type="color">
                  {chip}
                </Badge>
              ))}
            </Box>
          </Dialog.Header>
          <Dialog.Content>
            {/* Dialog.Content stops at 60vh with no bottom padding (a footer
                usually follows); keep the player inside it rather than
                scrolling, and let YouTube letterbox a shorter box. */}
            <div className="tw:mb-6 tw:aspect-video tw:max-h-[calc(60vh-3rem)] tw:w-full tw:overflow-hidden tw:rounded-lg">
              <iframe
                allowFullScreen
                allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; fullscreen"
                className="tw:size-full tw:border-0"
                sandbox="allow-scripts allow-same-origin allow-presentation allow-popups"
                src={AI_MODE_INTRO_VIDEO_EMBED_URL}
                title={title}
              />
            </div>
          </Dialog.Content>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default AiModeIntroVideoModal;
