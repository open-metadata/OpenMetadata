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
export const PLAYER_WRAPPER_CLASS =
  'tw:flex tw:items-center tw:justify-center tw:px-12 tw:py-6';

export const PLAYER_CONTAINER_CLASS =
  'tw:relative tw:aspect-video tw:max-h-[532.6875px] tw:w-full tw:max-w-300 tw:overflow-hidden tw:rounded-lg';

export const PLAYER_IFRAME_CLASS =
  'tw:absolute tw:inset-0 tw:size-full tw:border-none';

export const PLAYER_LOADING_CLASS =
  'tw:absolute tw:top-1/2 tw:left-1/2 tw:z-1 tw:-translate-1/2';

export const ARTICLE_PANEL_CLASS =
  'tw:w-full tw:max-w-300 tw:rounded-lg tw:bg-primary tw:p-6';

export const ARTICLE_WRAPPER_CLASS =
  'tw:flex tw:items-start tw:justify-center tw:px-12 tw:py-6';

export const ARTICLE_STATE_CLASS = `tw:flex tw:min-h-100 tw:items-center tw:justify-center ${ARTICLE_PANEL_CLASS}`;
