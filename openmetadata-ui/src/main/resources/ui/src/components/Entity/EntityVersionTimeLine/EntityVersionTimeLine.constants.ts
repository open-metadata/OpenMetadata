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

// The version panel sits fixed on the viewport's right edge at full height; pages
// reserve its width with `version-data` (or `tw:w-[calc(100%-330px)]` on PageLayout).
export const VERSION_PANEL_CLASS =
  'tw:fixed tw:inset-y-0 tw:right-0 tw:z-1000 tw:flex tw:w-[330px] tw:flex-col tw:border-l tw:border-secondary tw:bg-surface';
