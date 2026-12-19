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
import CustomPropertyQuickFilter from '../../../discovery/explore/CustomPropertyQuickFilter/CustomPropertyQuickFilter';
import { AdvanceSearchProvider } from '../../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.component';

export interface GlobalSearchCustomPropertyFilterProps {
  value: string;
  onApply: (value: string) => void;
}

/** The modal sits outside Explore's provider; this one only supplies the custom property fields. */
const GlobalSearchCustomPropertyFilter = ({
  value,
  onApply,
}: GlobalSearchCustomPropertyFilterProps) => (
  <AdvanceSearchProvider
    isExplorePage={false}
    loadingFallback={null}
    updateURL={false}>
    <CustomPropertyQuickFilter
      placement="bottom end"
      value={value}
      onApply={onApply}
    />
  </AdvanceSearchProvider>
);

export default GlobalSearchCustomPropertyFilter;
