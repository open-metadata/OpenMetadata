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
  ButtonUtility,
  Popover,
  Tabs,
  Tag,
  TagGroup,
  TagList,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01, Users01 } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { isArray, isEmpty, noop, toString } from 'lodash';
import React, {
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  ADD_USER_CONTAINER_HEIGHT,
  PAGE_SIZE_MEDIUM,
} from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { EntityReference } from '../../../generated/entity/data/table';
import { searchQuery } from '../../../rest/searchAPI';
import {
  formatTeamsResponse,
  formatUsersResponse,
} from '../../../utils/APIUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityReferenceListFromEntities } from '../../../utils/EntityReferenceUtils';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import { SelectableList } from '../SelectableList/SelectableList.component';
import { UserSelectDropdownProps } from './UserTeamSelectableList.interface';
import { getTabCounts, searchOptions } from './UserTeamSelectableList.utils';

export const TeamListItemRenderer = (props: EntityReference) => {
  return (
    <span className="tw:flex tw:items-center tw:gap-2">
      <Avatar placeholderIcon={Users01} size="xxs" />
      <Typography size="text-sm">{getEntityName(props)}</Typography>
    </span>
  );
};

export const UserTeamSelectableList = ({
  hasPermission,
  owner,
  onClose,
  onUpdate = noop,
  children,
  popoverProps,
  multiple = { user: false, team: false },
  label,
  previewSelected = false,
  showTeamsTab = true,
  listHeight = ADD_USER_CONTAINER_HEIGHT,
  tooltipText,
  overlayClassName,
  triggerDataTestId = 'edit-owner',
  triggerClassName,
  options,
  teamsHint,
}: UserSelectDropdownProps) => {
  const { t } = useTranslation();
  // What the picker selects: the preview header, its tags and the dialog name.
  const getEntityLabel = () => label ?? t('label.owner-plural');
  const triggerRef = useRef<HTMLSpanElement>(null);
  // react-aria's Popover cannot position (and therefore keeps hidden) an
  // overlay whose isOpen is already true on the very first render, because
  // triggerRef is not attached yet and there is no later state change to
  // re-run positioning. Consumers that force the popover open on mount (the
  // bulk-edit grid cell editor passes popoverProps={{ open: true }}) hit this.
  // Gate isOpen behind a mounted flag so it is always a false -> true
  // transition after the trigger ref is attached. Click-to-open consumers are
  // unaffected (they start closed anyway).
  const [isMounted, setIsMounted] = useState(false);
  const [popupVisible, setPopupVisible] = useState(false);
  const [activeTab, setActiveTab] = useState<'teams' | 'users'>(
    showTeamsTab ? 'teams' : 'users'
  );
  const [count, setCount] = useState({ team: 0, user: 0 });
  // react-aria Tabs unmount the inactive panel, so each SelectableList
  // re-mounts (and would re-fetch) every time its tab is re-activated. Cache
  // the initial (empty-query) page per tab for the current open session so
  // switching tabs does not re-hit the search API, matching the legacy antd
  // Tabs. The caches are cleared when the popover closes so a re-open fetches
  // fresh data.
  const initialUserOptionsRef = useRef<{
    data: EntityReference[];
    paging: { total: number; after?: string };
  } | null>(null);
  const initialTeamOptionsRef = useRef<{
    data: EntityReference[];
    paging: { total: number; after?: string };
  } | null>(null);

  const [selectedUsers, setSelectedUsers] = useState<EntityReference[]>([]);
  // Latest list for onRemove, so removals batched before a re-render each see the
  // previous one. Written wherever the list is set, never in render.
  const selectedUsersRef = useRef(selectedUsers);
  const updateSelectedUsers = (users: EntityReference[]) => {
    selectedUsersRef.current = users;
    setSelectedUsers(users);
  };

  const ownerType = useMemo(() => {
    if (owner) {
      return owner?.[0]?.type ?? EntityType.TEAM;
    }

    return EntityType.TEAM;
  }, [owner]);

  // Ids that arrive after the picker opened must re-read the open lists.
  const optionsKey = options?.map((option) => option.id).join(',');

  const tabCounts = getTabCounts(count, options);

  const isMultiUser = multiple.user;
  const isMultiTeam = multiple.team;

  const { defaultUsers, defaultTeams } = useMemo(() => {
    return {
      defaultUsers:
        selectedUsers?.filter((item) => item.type === EntityType.USER) ?? [],
      defaultTeams:
        selectedUsers?.filter((item) => item.type === EntityType.TEAM) ?? [],
    };
  }, [selectedUsers]);

  const fetchUserOptions = async (searchText: string, after?: string) => {
    if (options) {
      return searchOptions(options, EntityType.USER, searchText);
    }
    const afterPage = isNaN(Number(after)) ? 1 : Number(after);
    const isInitialPage = !searchText && afterPage <= 1;

    if (isInitialPage && initialUserOptionsRef.current) {
      return initialUserOptionsRef.current;
    }

    try {
      const res = await searchQuery({
        query: searchText,
        pageNumber: afterPage,
        pageSize: PAGE_SIZE_MEDIUM,
        queryFilter: getTermQuery({ isBot: 'false' }),
        sortField: 'displayName.keyword',
        sortOrder: 'asc',
        searchIndex: SearchIndex.USER,
      });

      const data = getEntityReferenceListFromEntities(
        formatUsersResponse(res.hits.hits),
        EntityType.USER
      );
      setCount((pre) => ({ ...pre, user: res.hits.total.value }));

      const result = {
        data,
        paging: {
          total: res.hits.total.value,
          after: toString(afterPage + 1),
        },
      };

      if (isInitialPage) {
        initialUserOptionsRef.current = result;
      }

      return result;
    } catch (error) {
      return { data: [], paging: { total: 0 } };
    }
  };

  const fetchTeamOptions = async (searchText: string, after?: string) => {
    if (options) {
      return searchOptions(options, EntityType.TEAM, searchText);
    }
    const afterPage = isNaN(Number(after)) ? 1 : Number(after);
    const isInitialPage = !searchText && afterPage <= 1;

    if (isInitialPage && initialTeamOptionsRef.current) {
      return initialTeamOptionsRef.current;
    }

    try {
      const res = await searchQuery({
        query: searchText || '',
        pageNumber: afterPage,
        pageSize: PAGE_SIZE_MEDIUM,
        queryFilter: getTermQuery({}, 'must', undefined, {
          matchTerms: { teamType: 'Group' },
        }),
        sortField: 'displayName.keyword',
        sortOrder: 'asc',
        searchIndex: SearchIndex.TEAM,
      });

      const data = getEntityReferenceListFromEntities(
        formatTeamsResponse(res.hits.hits),
        EntityType.TEAM
      );

      setCount((pre) => ({ ...pre, team: res.hits.total.value }));

      const result = {
        data,
        paging: {
          total: res.hits.total.value,
          after: toString(afterPage + 1),
        },
      };

      if (isInitialPage) {
        initialTeamOptionsRef.current = result;
      }

      return result;
    } catch (error) {
      return { data: [], paging: { total: 0 } };
    }
  };

  const getOwnerItemBasedOnTab = (updateItems: EntityReference[]) => {
    const currentTabType =
      activeTab === 'users' ? EntityType.USER : EntityType.TEAM;
    const otherTabType =
      activeTab === 'users' ? EntityType.TEAM : EntityType.USER;

    const itemsFromOtherTab = selectedUsers.filter(
      (item) => item.type === otherTabType
    );
    const itemsFromCurrentTab = updateItems.filter(
      (item) => item.type === currentTabType
    );

    return { itemsFromOtherTab, itemsFromCurrentTab };
  };

  const handleUpdate = async (updateItems: EntityReference[]) => {
    let updateData: EntityReference[] = [];

    if (isMultiUser && isMultiTeam) {
      const { itemsFromOtherTab, itemsFromCurrentTab } =
        getOwnerItemBasedOnTab(updateItems);

      updateData = [...itemsFromOtherTab, ...itemsFromCurrentTab];
    } else if (!isEmpty(updateItems)) {
      updateData = updateItems;
    }

    try {
      await onUpdate(updateData);
    } finally {
      setPopupVisible(false);
    }
  };

  const getUserCount = async () => {
    if (options) {
      return;
    }
    const res = await searchQuery({
      query: '',
      pageNumber: 1,
      pageSize: 0,
      queryFilter: getTermQuery({ isBot: 'false' }),
      searchIndex: SearchIndex.USER,
    });

    setCount((pre) => ({ ...pre, user: res.hits.total.value }));
  };

  const getTeamCount = async () => {
    if (options) {
      return;
    }
    const res = await searchQuery({
      query: '',
      pageNumber: 1,
      pageSize: 0,
      queryFilter: getTermQuery({}, 'must', undefined, {
        matchTerms: { teamType: 'Group' },
      }),
      searchIndex: SearchIndex.TEAM,
    });

    setCount((pre) => ({ ...pre, team: res.hits.total.value }));
  };

  const init = async () => {
    if (popupVisible || popoverProps?.open) {
      if (ownerType === EntityType.USER) {
        setActiveTab('users');
        await getTeamCount();
      } else {
        setActiveTab('teams');
        await getUserCount();
      }
    }
  };

  const handleCancelSelectableList = () => {
    setPopupVisible(false);
    onClose?.();
  };

  const onRemove = (id: string) => {
    const currentUsers = selectedUsersRef.current;
    const removedUser = currentUsers.find((user) => user.id === id);
    const isTeamId = removedUser && removedUser.type === 'team';
    const isUserId = removedUser && removedUser.type === 'user';
    const updatedUsers = currentUsers.filter((user) => user.id !== id);

    updateSelectedUsers(updatedUsers);
    // Called outside the state updater so the parent's onUpdate never runs during render.
    if ((isTeamId && !isMultiTeam) || (isUserId && !isMultiUser)) {
      handleUpdate(updatedUsers);
    }
  };

  const handleChange = (selectedItems: EntityReference[]) => {
    if (isMultiUser && isMultiTeam) {
      const { itemsFromOtherTab, itemsFromCurrentTab } =
        getOwnerItemBasedOnTab(selectedItems);

      updateSelectedUsers([...itemsFromOtherTab, ...itemsFromCurrentTab]);
    } else {
      updateSelectedUsers(selectedItems);
    }
  };

  useEffect(() => {
    let activeOwners: EntityReference[] = [];
    if (isArray(owner)) {
      activeOwners = owner;
    } else if (owner) {
      activeOwners = [owner];
    }
    updateSelectedUsers(activeOwners);
  }, [owner]);

  useEffect(() => {
    init();
  }, [popupVisible]);

  // Flip the mounted flag in a layout effect (not a passive effect) so the
  // false -> true transition — and therefore the forced-open popover — happens
  // synchronously in the mount commit, before the browser paints. A passive
  // useEffect flips it only after paint, which races the react-data-grid cell
  // editor lifecycle in the bulk-edit grid: the editor could be re-rendered or
  // torn down in that gap, so the picker (select-owner-tabs) intermittently
  // never opened when a cell entered edit mode.
  useLayoutEffect(() => {
    setIsMounted(true);
  }, []);

  const isOpen = isMounted && (popoverProps?.open ?? popupVisible);

  useEffect(() => {
    // Drop the per-session list caches when the popover closes so a re-open
    // always fetches fresh options.
    if (!isOpen) {
      initialUserOptionsRef.current = null;
      initialTeamOptionsRef.current = null;
    }
  }, [isOpen]);

  const handleOpenChange = (open: boolean) => {
    setPopupVisible(open);
    popoverProps?.onOpenChange?.(open);
    if (!open) {
      onClose?.();
    }
  };

  const getEditTriggerTitle = () =>
    !isOpen
      ? tooltipText ??
        t('label.edit-entity', { entity: t('label.owner-plural') })
      : undefined;

  const handleTriggerClick = (e: React.MouseEvent) => {
    e.stopPropagation();
    // Open through handleOpenChange, not a bare setPopupVisible: when a consumer
    // controls the popover via `popoverProps.open` (e.g. DqFilterChip), `isOpen`
    // reads that prop and ignores `popupVisible`, so the picker only opens if the
    // controlled parent is told to open via `popoverProps.onOpenChange(true)`.
    handleOpenChange(true);
  };

  const defaultTrigger = hasPermission ? (
    <span className="tw:inline-flex" ref={triggerRef}>
      <ButtonUtility
        data-testid={triggerDataTestId}
        icon={Edit01}
        tooltip={getEditTriggerTitle()}
        onClick={handleTriggerClick}
      />
    </span>
  ) : null;

  const handleTriggerKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      handleOpenChange(true);
    }
  };

  // When children are provided as trigger, wrap them so any click opens the popover.
  // The children are react-aria buttons (ButtonUtility) whose press handling stops
  // the click in the bubble phase, so a bubble-phase onClick on the wrapper never
  // fires. Listen in the capture phase instead — it runs before the button can
  // swallow the event, so the popover reliably opens for add-owner/edit-owner.
  const triggerElement = children ? (
    <span
      className={triggerClassName}
      ref={triggerRef}
      onClickCapture={handleTriggerClick}
      onKeyDownCapture={handleTriggerKeyDown}>
      {children}
    </span>
  ) : (
    defaultTrigger
  );

  if (!triggerElement) {
    return null;
  }

  const renderPreviewSection = () =>
    previewSelected ? (
      <div className="tw:flex tw:flex-col tw:gap-2 tw:px-3 tw:py-3 tw:bg-secondary tw:border-b tw:border-primary">
        <Typography color="secondary" size="text-sm">
          {t('label.selected-entity', {
            entity: getEntityLabel(),
          })}
        </Typography>
        <TagGroup label={getEntityLabel()} size="sm">
          <TagList className="tw:flex tw:max-h-24 tw:flex-wrap tw:gap-1 tw:overflow-y-auto">
            {selectedUsers.map((user) => (
              <Tag
                id={user.id}
                key={user.id}
                textValue={getEntityName(user)}
                onClose={() => onRemove(user.id)}>
                <Avatar
                  initials={
                    user.type === EntityType.TEAM
                      ? undefined
                      : getEntityName(user).charAt(0).toUpperCase()
                  }
                  placeholderIcon={
                    user.type === EntityType.TEAM ? Users01 : undefined
                  }
                  size="xxs"
                />
                {getEntityName(user)}
              </Tag>
            ))}
          </TagList>
        </TagGroup>
      </div>
    ) : null;

  const usersList = (
    <SelectableList
      fetchOptions={fetchUserOptions}
      height={listHeight}
      key={optionsKey}
      multiSelect={isMultiUser}
      searchBarDataTestId="owner-select-users-search-bar"
      searchPlaceholder={t('label.search-for-type', {
        type: t('label.user'),
      })}
      selectedItems={defaultUsers}
      onCancel={handleCancelSelectableList}
      onChange={isMultiUser ? handleChange : noop}
      onUpdate={handleUpdate}
    />
  );

  const popoverContent = (
    // Stop click/enter from bubbling to parent collapsible panels
    // eslint-disable-next-line jsx-a11y/no-static-element-interactions
    <div
      className="tw:w-80"
      onClick={(e) => e.stopPropagation()}
      onKeyDown={(e) => e.key === 'Enter' && e.stopPropagation()}>
      {renderPreviewSection()}
      {showTeamsTab ? (
        <Tabs
          data-testid="select-owner-tabs"
          selectedKey={activeTab}
          onSelectionChange={(key) => setActiveTab(key as 'teams' | 'users')}>
          <Tabs.List className="tw:px-3 tw:pt-3" size="sm" type="underline">
            <Tabs.Item badge={tabCounts.team} id="teams">
              {t('label.team-plural')}
            </Tabs.Item>
            <Tabs.Item badge={tabCounts.user} id="users">
              {t('label.user-plural')}
            </Tabs.Item>
          </Tabs.List>
          <Tabs.Panel data-testid="owner-select-teams-panel" id="teams">
            {teamsHint}
            <SelectableList
              customTagRenderer={TeamListItemRenderer}
              fetchOptions={fetchTeamOptions}
              height={listHeight}
              key={optionsKey}
              multiSelect={isMultiTeam}
              searchBarDataTestId="owner-select-teams-search-bar"
              searchPlaceholder={t('label.search-for-type', {
                type: t('label.team'),
              })}
              selectedItems={defaultTeams}
              onCancel={handleCancelSelectableList}
              onChange={isMultiTeam ? handleChange : noop}
              onUpdate={handleUpdate}
            />
          </Tabs.Panel>
          <Tabs.Panel data-testid="owner-select-users-panel" id="users">
            {usersList}
          </Tabs.Panel>
        </Tabs>
      ) : (
        <div className="tw:pt-1" data-testid="owner-select-users-panel">
          {usersList}
        </div>
      )}
    </div>
  );

  return (
    <>
      {triggerElement}
      <Popover
        aria-label={t('label.select-entity', {
          entity: getEntityLabel(),
        })}
        containerClassName={classNames(
          'tw:max-h-[inherit] tw:overflow-y-auto tw:p-0',
          overlayClassName
        )}
        isOpen={isOpen}
        placement="bottom end"
        triggerRef={triggerRef}
        onOpenChange={handleOpenChange}>
        {popoverContent}
      </Popover>
    </>
  );
};
