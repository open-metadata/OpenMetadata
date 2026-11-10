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

import { AxiosError } from 'axios';
import { useCallback, useRef } from 'react';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import {
  BusinessProcessLinks,
  ElementLink,
} from '../../../../generated/api/data/businessProcessLinks';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { patchBusinessProcessLinksInParts } from './draftLinks.utils';

interface Options {
  id: string;
  /** the draft's links as the server last returned them */
  links?: BusinessProcessLinks;
  onLinksStored: (links: BusinessProcessLinks) => void;
  /** reads the draft's links again and resolves to them */
  onReloadLinks: () => Promise<BusinessProcessLinks | undefined>;
}

export interface LinkSync {
  /** the draft's links the caller may view once the change ended, as the server holds them */
  links?: ElementLink[];
  /** every link of the change was stored */
  isComplete: boolean;
}

/**
 * Sends the designer's link changes in parts the server takes. Each response becomes the links on
 * screen, and with them the links revision a publish names. A change that did not go through in full
 * is followed by a reload, so the screen never shows links the server does not hold.
 */
export const useDraftLinks = ({
  id,
  links,
  onLinksStored,
  onReloadLinks,
}: Options) => {
  // set as each response lands, so a publish or undo right after works from the newest links even
  // before the owner renders them; links the owner loads anew replace them
  const shown = useRef(links);
  const loaded = useRef(links);
  if (loaded.current !== links) {
    loaded.current = links;
    shown.current = links;
  }

  const sendLinks = useCallback(
    async (
      change: BusinessProcessLinkChange,
      onRefused?: (part: BusinessProcessLinkChange) => void
    ): Promise<LinkSync> => {
      let isComplete = true;
      const store = (stored?: BusinessProcessLinks) => {
        if (stored) {
          shown.current = stored;
          onLinksStored(stored);
        }
      };
      try {
        await patchBusinessProcessLinksInParts(id, change, {
          onStored: store,
          onRefused:
            onRefused &&
            ((part) => {
              isComplete = false;
              onRefused(part);
            }),
        });
      } catch (error) {
        isComplete = false;
        showErrorToast(error as AxiosError);
      }
      if (!isComplete) {
        store(await onReloadLinks());
      }

      return { links: shown.current?.links, isComplete };
    },
    [id, onLinksStored, onReloadLinks]
  );

  return { shown, sendLinks };
};
