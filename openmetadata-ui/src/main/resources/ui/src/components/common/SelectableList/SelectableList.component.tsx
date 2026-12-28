/*
 *  Copyright 2023 Collate.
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
  Avatar,
  Button,
  ButtonUtility,
  CheckboxBase,
} from '@openmetadata/ui-core-components';
import { XCircle } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { cloneDeep, debounce, isEmpty } from 'lodash';
import VirtualList from 'rc-virtual-list';
import {
  MouseEvent,
  UIEventHandler,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  ADD_USER_CONTAINER_HEIGHT,
  pagingObject,
} from '../../../constants/constants';
import { EntityReference } from '../../../generated/entity/data/table';
import { Paging } from '../../../generated/type/paging';
import { useRovingFocus } from '../../../hooks/useRovingFocus';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { isNearScrollBottom } from '../../../utils/ScrollUtils';
import Loader from '../Loader/Loader';
import Searchbar from '../SearchBarComponent/SearchBar.component';
import { SelectableListProps } from './SelectableList.interface';
import { getListBodyState } from './SelectableList.utils';

const RemoveIcon = ({
  removeOwner,
  removeIconTooltipLabel,
}: {
  removeOwner?: () => void;
  removeIconTooltipLabel?: string;
}) => {
  const { t } = useTranslation();

  return (
    <ButtonUtility
      data-testid="remove-owner"
      icon={XCircle}
      size="xs"
      tooltip={
        removeIconTooltipLabel ??
        t('label.remove-entity', {
          entity: t('label.owner-lowercase'),
        })
      }
      onClick={(e: MouseEvent) => {
        e.stopPropagation();
        removeOwner?.();
      }}
    />
  );
};

export const SelectableList = ({
  fetchOptions,
  multiSelect,
  selectedItems,
  onUpdate,
  onCancel,
  onChange,
  searchPlaceholder,
  customTagRenderer,
  searchBarDataTestId,
  removeIconTooltipLabel,
  emptyPlaceholderText,
  height = ADD_USER_CONTAINER_HEIGHT,
}: SelectableListProps) => {
  const [listOptions, setListOptions] = useState<EntityReference[]>([]);
  const [uniqueOptions, setUniqueOptions] = useState<EntityReference[]>([]);
  const [searchText, setSearchText] = useState('');
  const { t } = useTranslation();
  const [pagingInfo, setPagingInfo] = useState<Paging>(pagingObject);
  // Guards against duplicate page fetches: several scroll events can land in the
  // bottom threshold before the in-flight request settles.
  const isFetchingNextPage = useRef(false);
  // Bumped on every new search so a pagination response that resolves after the
  // search replaced the list is dropped instead of appending stale/duplicate rows.
  const requestGeneration = useRef(0);
  // Identifies the latest search so an older search whose response resolves last
  // cannot overwrite the newer query's results, cursor, and text.
  const latestSearch = useRef(0);

  const [selectedItemsInternal, setSelectedItemsInternal] = useState<
    Map<string, EntityReference>
  >(() => {
    const selectedItemMap = new Map();

    selectedItems.forEach((item) => selectedItemMap.set(item.id, item));

    return selectedItemMap;
  });

  // Latest selection for selectionHandler, so toggles batched before a re-render each
  // build on the previous one. Written wherever the selection is set, never in render,
  // so a render that has not applied a queued toggle cannot reset it.
  const selectedItemsRef = useRef(selectedItemsInternal);
  const updateSelectedItems = (items: Map<string, EntityReference>) => {
    selectedItemsRef.current = items;
    setSelectedItemsInternal(items);
  };

  const [fetching, setFetching] = useState(false);
  const [searching, setSearching] = useState(false);
  const [fetchOptionFailed, setFetchOptionFailed] = useState(false);
  const [updating, setUpdating] = useState(false);

  const checkActiveSelectedItem = (item: EntityReference) => {
    return (
      selectedItemsInternal.has(item.id) ||
      selectedItemsInternal.has(item.name ?? '')
    );
  };

  useEffect(() => {
    const selectedItemMap = new Map<string, EntityReference>();

    selectedItems.forEach((item) => selectedItemMap.set(item.id, item));
    updateSelectedItems(selectedItemMap);
  }, [selectedItems]);

  const sortUniqueListFromSelectedList = useCallback(
    (items: Map<string, EntityReference>, listOptions: EntityReference[]) => {
      if (!items.size) {
        return listOptions;
      }

      return [
        ...items.values(),
        ...listOptions.filter((option) => !checkActiveSelectedItem(option)),
      ];
    },
    [selectedItemsInternal]
  );

  const fetchListOptions = useCallback(async () => {
    setFetching(true);
    try {
      const { data, paging } = await fetchOptions('');

      setListOptions(data);
      setPagingInfo(paging);
      fetchOptionFailed && setFetchOptionFailed(false);
    } catch {
      setFetchOptionFailed(true);
    } finally {
      setFetching(false);
    }
  }, [selectedItemsInternal, sortUniqueListFromSelectedList]);

  useEffect(() => {
    fetchListOptions();
  }, []);

  useEffect(() => {
    setUniqueOptions(
      sortUniqueListFromSelectedList(selectedItemsInternal, listOptions)
    );
  }, [listOptions]);

  const handleSearch = useCallback(
    async (search: string) => {
      const searchId = ++latestSearch.current;
      try {
        const { data, paging } = await fetchOptions(search);

        // Drop this response if a newer search has since been issued, so a slow
        // older request cannot overwrite the newer query's results.
        if (searchId !== latestSearch.current) {
          return;
        }

        // Bump at the moment the list is replaced — after the await — so any page that
        // started before now (including one begun while this search was in flight)
        // captured a lower generation and is dropped instead of appending stale rows.
        requestGeneration.current += 1;

        setUniqueOptions(
          isEmpty(search)
            ? sortUniqueListFromSelectedList(selectedItemsInternal, data)
            : data
        );

        setPagingInfo(paging);
        setSearchText(search);
      } finally {
        if (searchId === latestSearch.current) {
          setSearching(false);
        }
      }
    },
    [selectedItemsInternal]
  );

  // Debounced here rather than in the Searchbar, so the list can show loading
  // from the keystroke instead of offering the previous results meanwhile.
  const handleSearchRef = useRef(handleSearch);
  handleSearchRef.current = handleSearch;
  const debouncedSearch = useMemo(
    () => debounce((search: string) => handleSearchRef.current(search), 500),
    []
  );
  useEffect(() => () => debouncedSearch.cancel(), [debouncedSearch]);

  const handleSearchInput = (search: string) => {
    setSearching(true);
    if (search) {
      debouncedSearch(search);
    } else {
      debouncedSearch.cancel();
      handleSearchRef.current(search);
    }
  };

  const onScroll: UIEventHandler<HTMLElement> = useCallback(
    async (e) => {
      if (
        !isNearScrollBottom(e.currentTarget) ||
        !pagingInfo.after ||
        uniqueOptions.length >= pagingInfo.total ||
        isFetchingNextPage.current
      ) {
        return;
      }

      isFetchingNextPage.current = true;
      const generation = requestGeneration.current;
      try {
        const { data, paging } = await fetchOptions(
          searchText,
          pagingInfo.after
        );

        // Drop the page if a search superseded this request while it was in flight.
        if (generation !== requestGeneration.current) {
          return;
        }

        setUniqueOptions((prevData) => [...prevData, ...data]);
        setPagingInfo(paging);
      } finally {
        isFetchingNextPage.current = false;
      }
    },
    [pagingInfo, uniqueOptions, searchText, fetchOptions]
  );

  const handleUpdate = useCallback(
    async (updateItems: EntityReference[]) => {
      setUpdating(true);
      try {
        await onUpdate?.(updateItems);
      } finally {
        setUpdating(false);
      }
    },
    [setUpdating, onUpdate]
  );

  const selectionHandler = (item: EntityReference) => {
    if (multiSelect) {
      const newItemsMap = cloneDeep(selectedItemsRef.current);
      if (newItemsMap.has(item.id)) {
        newItemsMap.delete(item.id);
      } else {
        newItemsMap.set(item.id, item);
      }

      // Notify the parent here, not inside a state updater: updaters run during
      // render, so a parent setState there updates another component mid-render.
      updateSelectedItems(newItemsMap);
      onChange?.([...newItemsMap.values()]);
    } else {
      handleUpdate(selectedItemsInternal.has(item.id) ? [] : [item]);
    }
  };

  const { containerRef, getItemProps } = useRovingFocus({
    totalItems: uniqueOptions.length,
    onSelect: (index) => selectionHandler(uniqueOptions[index]),
  });

  const handleUpdateClick = async () => {
    handleUpdate([...selectedItemsInternal.values()]);
  };

  const handleRemoveClick = useCallback(async () => {
    handleUpdate([]);
  }, [handleUpdate]);

  const handleClearAllClick = () => {
    updateSelectedItems(new Map());
    onChange?.([]);
  };

  const { showLoader, showOptions, showEmpty } = getListBodyState({
    fetching,
    searching,
    updating,
    hasOptions: uniqueOptions.length > 0,
  });

  return (
    <div data-testid="selectable-list">
      {/* Header — search bar */}
      <div className="tw:px-3 tw:pt-2 tw:pb-1">
        <Searchbar
          removeMargin
          placeholder={searchPlaceholder ?? t('label.search')}
          searchBarDataTestId={searchBarDataTestId}
          typingInterval={0}
          onSearch={handleSearchInput}
        />
      </div>

      {/* List body */}
      <div
        className="tw:relative"
        data-testid="selectable-list-body"
        style={{ minHeight: height }}>
        {showLoader && (
          <div className="tw:flex tw:items-center tw:justify-center tw:py-4">
            <Loader size="small" />
          </div>
        )}
        {showEmpty && (
          <div className="tw:px-3 tw:py-4 tw:text-sm tw:text-tertiary">
            {emptyPlaceholderText ?? t('message.no-data-available')}
          </div>
        )}
        {showOptions && (
          <ul
            className="tw:p-0 tw:m-0 tw:list-none"
            ref={(element) => {
              containerRef.current = element;
            }}>
            <VirtualList
              className="selectable-list-virtual-list tw:px-2 tw:pb-2"
              data={uniqueOptions}
              height={height}
              itemHeight={40}
              itemKey="id"
              onScroll={onScroll}>
              {(item, index) => (
                <li
                  className={classNames(
                    'selectable-list-item',
                    'tw:flex tw:items-center tw:rounded-md tw:hover:bg-primary_hover',
                    {
                      'tw:bg-active active': checkActiveSelectedItem(item),
                    }
                  )}
                  key={item.id}>
                  <button
                    className={classNames(
                      'tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:justify-between tw:px-2 tw:py-2 tw:rounded-md',
                      'tw:cursor-pointer tw:select-none tw:border-0 tw:bg-transparent tw:text-left',
                      'tw:focus-visible:outline-2 tw:focus-visible:outline-focus-ring'
                    )}
                    data-testid="owner-option"
                    type="button"
                    {...getItemProps(index)}
                    onClick={(e) => {
                      e.stopPropagation();
                      selectionHandler(item);
                    }}>
                    <div className="tw:flex tw:items-center tw:min-w-0 tw:flex-1">
                      {customTagRenderer ? (
                        customTagRenderer(item)
                      ) : (
                        <span className="tw:flex tw:min-w-0 tw:items-center tw:gap-2">
                          <Avatar
                            initials={getEntityName(item)
                              .charAt(0)
                              .toUpperCase()}
                            size="xs"
                          />
                          <span className="tw:truncate tw:text-sm tw:text-primary">
                            {getEntityName(item)}
                          </span>
                        </span>
                      )}
                    </div>
                    {multiSelect && (
                      <div className="tw:flex tw:items-center tw:shrink-0 tw:ml-2">
                        <CheckboxBase
                          isSelected={checkActiveSelectedItem(item)}
                          size="sm"
                        />
                      </div>
                    )}
                  </button>
                  {!multiSelect && checkActiveSelectedItem(item) && (
                    <div className="tw:flex tw:items-center tw:shrink-0 tw:px-2">
                      <RemoveIcon
                        removeIconTooltipLabel={removeIconTooltipLabel}
                        removeOwner={handleRemoveClick}
                      />
                    </div>
                  )}
                </li>
              )}
            </VirtualList>
          </ul>
        )}
      </div>

      {/* Footer — multiselect controls */}
      {multiSelect && (
        <div className="tw:flex tw:items-center tw:justify-between tw:gap-4 tw:px-3 tw:py-3 tw:border-t tw:border-primary">
          <Button
            color="link-gray"
            data-testid="clear-all-button"
            size="sm"
            onPress={handleClearAllClick}>
            {t('label.clear-entity', { entity: t('label.all-lowercase') })}
          </Button>
          <div className="tw:flex tw:items-center tw:gap-2">
            <Button
              color="secondary"
              data-testid="cancel-button"
              size="sm"
              onPress={onCancel}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              data-testid="selectable-list-update-btn"
              isLoading={updating}
              size="sm"
              onPress={handleUpdateClick}>
              {t('label.update')}
            </Button>
          </div>
        </div>
      )}
    </div>
  );
};
