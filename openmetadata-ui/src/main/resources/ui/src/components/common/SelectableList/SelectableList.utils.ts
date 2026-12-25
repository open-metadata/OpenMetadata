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

interface ListBodyFlags {
  fetching: boolean;
  searching: boolean;
  updating: boolean;
  hasOptions: boolean;
}

// A search hides the previous results until it answers; the first load keeps
// the selected items on screen beside the loader.
export const getListBodyState = ({
  fetching,
  searching,
  updating,
  hasOptions,
}: ListBodyFlags) => ({
  showLoader: fetching || searching || updating,
  showOptions: hasOptions && !searching,
  showEmpty: !hasOptions && !fetching && !searching,
});
