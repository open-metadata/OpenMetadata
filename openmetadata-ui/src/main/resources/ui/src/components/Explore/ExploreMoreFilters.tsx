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

import { Dropdown, TriggerButton } from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { MoreFilterItem } from './ExploreQuickFilters.interface';

interface ExploreMoreFiltersProps {
  items: MoreFilterItem[];
}

/** The "More filters" menu: lists the filters the bar has no room for. */
const ExploreMoreFilters = ({ items }: ExploreMoreFiltersProps) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const label = t('label.more-filters');

  if (items.length === 0) {
    return null;
  }

  return (
    <Dropdown.Root isOpen={isOpen} onOpenChange={setIsOpen}>
      <TriggerButton
        className="tw:shrink-0"
        count={items.length}
        hasSelection={false}
        icon={Plus}
        isOpen={isOpen}
        label={label}
        testId="explore-more-filters"
        text={label}
        variant="button"
      />
      <Dropdown.Popover className="tw:w-60">
        <Dropdown.Menu
          aria-label={label}
          selectionMode="none"
          onAction={(key) =>
            items.find((item) => item.key === key)?.onSelect()
          }>
          {items.map((item) => (
            <Dropdown.Item
              data-testid={`more-filters-item-${item.key}`}
              id={item.key}
              key={item.key}
              label={item.label}
            />
          ))}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

export default ExploreMoreFilters;
