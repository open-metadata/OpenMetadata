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
import { useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { showSuccessToast } from '../../../../utils/ToastUtils';
import { DraftSaveState } from './draftSync.types';

/** Says so when text that could not be sent has reached the server after all. */
export const useBackOnlineMessage = (saveState: DraftSaveState) => {
  const { t } = useTranslation();
  const wasOffline = useRef(false);

  useEffect(() => {
    if (saveState === 'offline') {
      wasOffline.current = true;
    } else if (saveState === 'saved' && wasOffline.current) {
      wasOffline.current = false;
      showSuccessToast(t('message.back-online-everything-saved'));
    }
  }, [saveState, t]);
};
