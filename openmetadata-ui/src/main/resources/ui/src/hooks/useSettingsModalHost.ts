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
import { useCallback } from 'react';
import { usePersonalSpaceStore } from './usePersonalSpaceStore';
import { useSettingsHashSync } from './useSettingsHash';
import { useSettingsLinkInterceptor } from './useSettingsLinkInterceptor';

/**
 * What the shell hosting the settings modal wires up: settings links open the
 * modal, the URL hash opens it on Profile, and closing it clears the hash.
 * `isHashShownOutside` says the shell itself shows the current hash's view.
 */
export const useSettingsModalHost = (isHashShownOutside = false) => {
  useSettingsLinkInterceptor();
  const isPersonalSpaceOpen = usePersonalSpaceStore(
    (state) => state.activePanel !== null
  );
  const openPersonalSpace = usePersonalSpaceStore((state) => state.open);
  const closePersonalSpace = usePersonalSpaceStore((state) => state.close);
  const suppressHashClear = usePersonalSpaceStore(
    (state) => state.suppressHashClear
  );
  const clearSuppressHashClear = usePersonalSpaceStore(
    (state) => state.clearSuppressHashClear
  );
  const openProfile = useCallback(
    (panel: 'profile') => openPersonalSpace(panel),
    [openPersonalSpace]
  );
  // Here, not in the lazy PersonalSpaceModal: closing pops the history entries
  // this hook counted, and a Settings click that lands before the modal chunk
  // loads would go uncounted, leaving settings entries behind the page.
  useSettingsHashSync(
    openProfile,
    isPersonalSpaceOpen,
    suppressHashClear,
    clearSuppressHashClear,
    closePersonalSpace,
    isHashShownOutside
  );
};
