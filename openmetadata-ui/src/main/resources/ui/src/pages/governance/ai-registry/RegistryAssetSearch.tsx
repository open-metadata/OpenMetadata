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
  ButtonUtility,
  Popover,
  PopoverTrigger,
  Select,
} from '@openmetadata/ui-core-components';
import { Search } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import classNames from 'classnames';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { OPEN_SEARCH_SHORTCUT } from '../../../components/platform/ai-shell/GlobalSearch/GlobalSearch.constants';
import {
  AI_REGISTRY_ASSETS,
  isAIRegistryEntityType,
} from '../../../constants/aiRegistry.constants';
import { useDebouncedValue } from '../../../hooks/common/useDebouncedValue';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { searchQuery } from '../../../rest/searchAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getAIRegistryDetailPath } from '../../../utils/RouterUtils';
import { getRegistryPresentation } from './RegistryPresentation.constants';

const registryIndexes = AI_REGISTRY_ASSETS.map((asset) => asset.searchIndex);

export default function RegistryAssetSearch({
  asAction = false,
}: {
  asAction?: boolean;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const field = useRef<HTMLDivElement | null>(null);
  const attachField = useCallback(
    (element: HTMLDivElement | null) => {
      field.current = element;
      if (asAction) {
        element?.querySelector('input')?.focus();
      }
    },
    [asAction]
  );
  const [input, setInput] = useState('');
  const [open, setOpen] = useState(false);
  const query = useDebouncedValue(input.trim(), 250);
  const domain = useDomainStore((state) => state.activeDomain);
  const ready = Boolean(query) && query === input.trim();
  const result = useQuery({
    queryKey: ['ai-registry-suggestions', domain, query],
    enabled: ready,
    queryFn: ({ signal }) =>
      searchQuery({
        searchIndex: registryIndexes,
        query,
        pageNumber: 1,
        pageSize: 10,
        fetchSource: true,
        includeFields: [
          'name',
          'displayName',
          'entityType',
          'fullyQualifiedName',
          'applicationType',
        ],
        signal,
      }),
  });
  const items = ready
    ? (result.data?.hits.hits ?? []).flatMap(({ _source: asset }) => {
        if (
          !isAIRegistryEntityType(asset.entityType) ||
          !asset.fullyQualifiedName
        ) {
          return [];
        }
        const { icon, labelKey } = getRegistryPresentation(
          asset.entityType,
          'applicationType' in asset ? asset.applicationType : undefined
        );

        return [
          {
            id: getAIRegistryDetailPath(
              asset.entityType,
              asset.fullyQualifiedName
            ),
            label: getEntityName(asset),
            supportingText: t(labelKey),
            icon,
          },
        ];
      })
    : [];
  const label = t('label.search-ai-registry');
  const emptyState = result.isError
    ? t('message.something-went-wrong')
    : t('label.no-results-found');

  useEffect(() => {
    const focusSearch = (event: KeyboardEvent) => {
      const shortcut =
        (event.metaKey || event.ctrlKey) && event.code === 'KeyK';
      const reserved = event.altKey || event.shiftKey || event.defaultPrevented;
      if (
        shortcut &&
        !reserved &&
        !document.querySelector('[aria-modal="true"]')
      ) {
        event.preventDefault();
        event.stopPropagation();
        if (asAction) {
          setOpen(true);
        }
        field.current?.querySelector('input')?.focus();
      }
    };
    document.addEventListener('keydown', focusSearch, true);

    return () => document.removeEventListener('keydown', focusSearch, true);
  }, [asAction]);

  const searchField = (
    <div
      className={
        asAction
          ? 'tw:w-72 tw:max-w-full'
          : classNames(
              'tw:relative tw:ms-auto tw:max-w-90 tw:min-w-[min(100%,10rem)] tw:flex-1 tw:focus-within:z-10',
              'tw:@max-md:min-w-24 tw:@max-[16rem]:min-w-37',
              'tw:@max-md:focus-within:absolute tw:@max-[16rem]:focus-within:fixed tw:@max-md:focus-within:inset-x-3 tw:@max-md:focus-within:w-auto tw:@max-md:focus-within:max-w-none'
            )
      }
      ref={attachField}
      onKeyDownCapture={(event) => {
        if (event.key === 'Escape') {
          setInput('');
        }
      }}>
      <Select.ComboBox
        allowsEmptyCollection={Boolean(input.trim())}
        aria-label={label}
        className={classNames({
          'tw:[&_input]:ps-9 tw:[&_input]:pe-11 tw:[&_input]:text-ellipsis tw:[&_input]:text-[13.5px] tw:@max-md:[&_input]:pe-0':
            !asAction,
          'tw:[&_[role=group]]:bg-utility-gray-100 tw:[&_[role=group]]:shadow-none':
            !asAction,
        })}
        emptyState={
          !ready || result.isFetching ? t('label.loading') : emptyState
        }
        fontSize="sm"
        inputValue={input}
        items={items}
        menuTrigger="input"
        placeholder={label}
        shortcutClassName="tw:hidden"
        size="sm"
        value={null}
        onBlur={() => setInput('')}
        onChange={(path) => {
          if (path) {
            if (asAction) {
              setOpen(false);
            }
            navigate(String(path));
          }
        }}
        onInputChange={setInput}>
        {(item) => <Select.Item {...item} />}
      </Select.ComboBox>
      {!asAction && (
        <kbd
          aria-hidden
          className={classNames(
            'tw:pointer-events-none tw:absolute tw:end-3 tw:top-1/2 tw:-translate-y-1/2 tw:@max-md:hidden',
            'tw:rounded tw:border tw:border-secondary tw:bg-surface tw:px-1.5 tw:text-xs tw:text-tertiary'
          )}>
          {OPEN_SEARCH_SHORTCUT}
        </kbd>
      )}
    </div>
  );

  if (!asAction) {
    return searchField;
  }

  return (
    <PopoverTrigger isOpen={open} onOpenChange={setOpen}>
      <ButtonUtility
        color="tertiary"
        icon={Search}
        size="sm"
        tooltip={`${label} (${OPEN_SEARCH_SHORTCUT})`}
      />
      <Popover
        aria-label={label}
        containerClassName="tw:p-2"
        placement="bottom end">
        {searchField}
      </Popover>
    </PopoverTrigger>
  );
}
