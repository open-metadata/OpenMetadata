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

// The players sit in a padded 16:9 box capped at 1200px wide and at the
// height of a 16:9 box 947px wide (532.6875px).
// A player in a modal scrolls inside the dialog rather than past the viewport.
export const PLAYER_DIALOG_BODY_CLASS = 'tw:max-h-[90vh] tw:overflow-auto';

export const PLAYER_PADDING_CLASS = 'tw:px-12 tw:py-6';

export const PLAYER_MAX_HEIGHT_CLASS = 'tw:max-h-[532.6875px]';

export const PLAYER_CONTAINER_CLASS = `tw:relative tw:aspect-video tw:w-full tw:max-w-300 tw:overflow-hidden tw:rounded-lg ${PLAYER_MAX_HEIGHT_CLASS}`;

export const PLAYER_IFRAME_CLASS =
  'tw:absolute tw:inset-0 tw:size-full tw:border-none';

export const PLAYER_LOADING_CLASS =
  'tw:absolute tw:top-1/2 tw:left-1/2 tw:z-1 tw:-translate-1/2';

export const ARTICLE_CARD_CLASS = 'tw:w-full tw:max-w-300';
// Loading and error states keep the panel at 400px tall: 376px inside the
// 12px top and bottom Card.Content padding.
export const ARTICLE_STATE_CLASS = 'tw:min-h-94';
