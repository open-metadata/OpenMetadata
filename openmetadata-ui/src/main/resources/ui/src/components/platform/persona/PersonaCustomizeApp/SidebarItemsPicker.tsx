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

import {
  Box,
  Button,
  ButtonUtility,
  Input,
  Popover,
  PopoverTrigger,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Lock01,
  Plus,
  Search,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { MainNavItem } from '../../ai-shell/Sidebar/navConfig';

interface SidebarItemsPickerProps {
  items: MainNavItem[];
  shownKeys: Set<string>;
  onToggle: (key: string, isShown: boolean) => void;
}

/** "Add to sidebar": every page a persona's sidebar can hold, with a switch. */
const SidebarItemsPicker = ({
  items,
  shownKeys,
  onToggle,
}: SidebarItemsPickerProps) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const [searchText, setSearchText] = useState('');

  // Sub-menu ids are `<module>.<item>`; several modules have an "Overview".
  const entries = items.map((item) => {
    const area = items.find(
      ({ key }) => key !== item.key && key === item.key.split('.', 1)[0]
    );

    return {
      ...item,
      label: t(item.labelKey),
      areaLabel: area && t(area.labelKey),
    };
  });
  const matches = entries.filter(({ label, areaLabel }) =>
    `${label} ${areaLabel ?? ''}`
      .toLowerCase()
      .includes(searchText.trim().toLowerCase())
  );

  return (
    <PopoverTrigger
      isOpen={isOpen}
      onOpenChange={(open) => {
        setIsOpen(open);
        setSearchText('');
      }}>
      <Button
        className="tw:w-full"
        color="secondary"
        data-testid="add-to-sidebar"
        iconLeading={Plus}
        size="sm">
        {t('label.add-to-sidebar')}
      </Button>
      <Popover
        aria-label={t('label.sidebar-item-plural')}
        className="tw:w-90"
        placement="right top">
        <Box
          className="tw:max-h-150"
          data-testid="sidebar-items-picker"
          direction="col"
          gap={3}>
          <Box className="tw:px-4 tw:pt-3" direction="col" gap={3}>
            <Box align="center" justify="between">
              <Typography
                as="h2"
                className="not-prose tw:m-0"
                size="text-md"
                weight="semibold">
                {t('label.sidebar-item-plural')}
              </Typography>
              <ButtonUtility
                color="tertiary"
                icon={XClose}
                size="sm"
                tooltip={t('label.close')}
                onClick={() => setIsOpen(false)}
              />
            </Box>
            <Typography color="secondary" size="text-xs">
              {t('message.sidebar-items-summary', {
                shown: items.filter(({ key }) => shownKeys.has(key)).length,
                total: items.length,
              })}
            </Typography>
            <Input
              aria-label={t('label.search-entity', {
                entity: t('label.page-plural'),
              })}
              autoComplete="off"
              icon={Search}
              inputDataTestId="sidebar-items-search"
              placeholder={t('label.search-entity', {
                entity: t('label.page-plural'),
              })}
              size="sm"
              value={searchText}
              onChange={setSearchText}
            />
          </Box>
          <Box
            className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:border-t tw:border-secondary tw:px-4 tw:py-2"
            direction="col">
            {matches.map(
              ({ key, icon: Icon, label, areaLabel, disablePersonaHide }) => (
                <Box
                  align="center"
                  className="tw:min-h-10 tw:shrink-0"
                  gap={3}
                  key={key}>
                  <Icon
                    aria-hidden
                    className="tw:size-5 tw:shrink-0 tw:text-fg-quaternary"
                  />
                  <Typography
                    className="tw:min-w-0 tw:flex-1 tw:truncate"
                    size="text-sm"
                    weight="medium">
                    {label}
                  </Typography>
                  {areaLabel && (
                    <Typography color="quaternary" size="text-xs">
                      {areaLabel}
                    </Typography>
                  )}
                  {disablePersonaHide ? (
                    <Box align="center" gap={1}>
                      <Lock01
                        aria-hidden
                        className="tw:size-3 tw:text-fg-quaternary"
                      />
                      <Typography color="quaternary" size="text-xs">
                        {t('label.always-shown')}
                      </Typography>
                    </Box>
                  ) : (
                    <Toggle
                      aria-label={areaLabel ? `${label}, ${areaLabel}` : label}
                      data-testid={`sidebar-item-toggle-${key}`}
                      isSelected={shownKeys.has(key)}
                      size="sm"
                      onChange={(isShown) => onToggle(key, isShown)}
                    />
                  )}
                </Box>
              )
            )}
            {matches.length === 0 && (
              <Typography
                className="tw:py-4"
                color="secondary"
                data-testid="sidebar-items-no-match"
                size="text-sm">
                {t('message.no-pages-match', { searchText })}
              </Typography>
            )}
          </Box>
        </Box>
      </Popover>
    </PopoverTrigger>
  );
};

export default SidebarItemsPicker;
