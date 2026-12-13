/*
 *  Copyright 2022 Collate.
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

// Nearest status tokens for the legacy tints (#f7fbf9/#b0e7d4, #fbf8f8/#fec0ac, #fbfaf9/#fee39c).
export const TEST_INDICATOR_TYPE_CLASSES: Record<string, string> = {
  success: 'tw:border tw:border-utility-success-200 tw:bg-utility-success-50',
  failed: 'tw:border tw:border-utility-error-200 tw:bg-utility-error-50',
  aborted: 'tw:border tw:border-utility-warning-200 tw:bg-utility-warning-50',
};
