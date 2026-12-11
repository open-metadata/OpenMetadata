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
  Badge,
  Box,
  Button,
  ButtonUtility,
  Divider,
  Dropdown,
  NavItemBase,
  NavItemButton,
  SimpleModal,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  CollapsePanel,
  ExpandPanel,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, matchPath } from 'react-router-dom';
import { ROUTES } from '../../../constants/constants';
import {
  LOGOUT_ITEM,
  SETTING_ITEM,
} from '../../../constants/LeftSidebar.constants';
import { SidebarItem } from '../../../enums/sidebar.enum';
import { useCurrentUserPreferences } from '../../../hooks/currentUserStore/useCurrentUserStore';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useSidebarItems } from '../../../hooks/useSidebarItems';
import { LeftSidebarItem as SidebarEntry } from '../../../interface/sidebar.interface';
import { getLanguageDirection } from '../../../utils/i18next/i18nextUtil';
import leftSidebarClassBase from '../../../utils/LeftSidebarClassBase';
import {
  getSidebarActiveKeys,
  getSidebarPathname,
} from '../../../utils/LeftSidebarUtils';
import AppModeSwitcher from '../../AppModeSwitcher/AppModeSwitcher';
import { useAuthProvider } from '../../Auth/AuthProviders/AuthProvider';
import BrandImage from '../../common/BrandImage/BrandImage';
import { HIDDEN_SCROLL_Y_CLASS } from './LeftSidebar.constants';

const LeftSidebar = () => {
  const location = useCustomLocation();
  const registryBrowse = Boolean(
    matchPath(ROUTES.AI_REGISTRY, location.pathname)
  );
  const { t, i18n } = useTranslation();
  const { onLogoutHandler } = useAuthProvider();
  const [isConfirmLogoutModalOpen, setIsConfirmLogoutModalOpen] =
    useState(false);
  const {
    preferences: { isSidebarCollapsed },
    setPreference,
  } = useCurrentUserPreferences();
  const expandedRegistry = registryBrowse && !isSidebarCollapsed;
  const collapsedRegistry = registryBrowse && isSidebarCollapsed;
  const isDirectionRTL = getLanguageDirection(i18n) === 'rtl';
  const [openKeys, setOpenKeys] = useState<string[]>([]);
  const [collapsedMenuKey, setCollapsedMenuKey] = useState<string>();
  const hoverCloseTimer = useRef<ReturnType<typeof setTimeout>>();
  const collapsedPopover = useRef<HTMLDivElement>(null);
  const sideBarItems = useSidebarItems();
  const selectedKeys = useMemo(
    () =>
      getSidebarActiveKeys(
        getSidebarPathname(location.pathname, location.state),
        leftSidebarClassBase.getSidebarNestedKeys(),
        leftSidebarClassBase.getSidebarPathAliases()
      ),
    [location.pathname, location.state]
  );
  const handleLogoutClick = useCallback(
    () => setIsConfirmLogoutModalOpen(true),
    []
  );
  const hideConfirmLogoutModal = () => setIsConfirmLogoutModalOpen(false);

  const cancelHoverClose = () => {
    if (hoverCloseTimer.current !== undefined) {
      clearTimeout(hoverCloseTimer.current);
      hoverCloseTimer.current = undefined;
    }
  };

  useEffect(() => {
    setCollapsedMenuKey(undefined);

    return () => {
      if (hoverCloseTimer.current !== undefined) {
        clearTimeout(hoverCloseTimer.current);
      }
    };
  }, [isSidebarCollapsed]);

  const navigateToItem = (item: SidebarEntry, parentKey?: string) => {
    setOpenKeys(parentKey ? [parentKey] : []);
    // App-mode changes must run before the router follows this item's link.
    item.onClick?.();
  };

  const toggleGroup = (groupKey: string, isOpen: boolean) => {
    const otherKeys = (keys: string[]) =>
      keys.filter((key) => key !== groupKey);
    setOpenKeys((keys) =>
      isOpen ? [...otherKeys(keys), groupKey] : otherKeys(keys)
    );
  };

  const renderLeaf = (item: SidebarEntry, parentKey?: string) => {
    const handleSelect = () => {
      navigateToItem(item, parentKey);
      if (item.key === SidebarItem.LOGOUT) {
        handleLogoutClick();
      }
    };

    // Every collapsed rail item is the same NavItemButton, so links, actions and group triggers
    // share one size and the expanded sidebar's solid look.
    if (isSidebarCollapsed) {
      return (
        <span
          className="tw:flex tw:justify-center"
          data-testid={item.dataTestId}>
          <NavItemButton
            current={selectedKeys.includes(item.key)}
            href={item.redirect_url}
            icon={item.icon}
            label={t(item.title)}
            size="xl"
            variant="solid"
            onPress={handleSelect}
          />
        </span>
      );
    }

    return (
      <NavItemBase
        current={selectedKeys.includes(item.key)}
        dataTestId={item.dataTestId}
        href={item.redirect_url}
        icon={item.icon}
        size={registryBrowse ? 'compact' : 'lg'}
        truncate={false}
        type={parentKey ? 'collapsible-child' : 'link'}
        variant={registryBrowse ? 'subtle' : 'solid'}
        onClick={handleSelect}>
        {item.isBeta ? (
          // The badge sits right after the label rather than at the row's far edge.
          <span className="tw:inline-flex tw:items-center tw:gap-2">
            {t(item.title)}
            <Badge color="brand" size="xs" type="color">
              {t('label.beta')}
            </Badge>
          </span>
        ) : (
          t(item.title)
        )}
      </NavItemBase>
    );
  };

  const renderGroup = (item: SidebarEntry) => {
    if (isSidebarCollapsed) {
      return (
        <Dropdown.Root
          isOpen={collapsedMenuKey === item.key}
          onOpenChange={(isOpen) =>
            setCollapsedMenuKey(isOpen ? item.key : undefined)
          }>
          <span
            className="tw:flex tw:items-center tw:justify-center"
            data-testid={item.dataTestId}
            role="presentation"
            onMouseEnter={() => {
              cancelHoverClose();
              setCollapsedMenuKey(item.key);
            }}
            onMouseLeave={() => {
              // A short handoff lets the pointer reach the portal without closing it mid-flight.
              cancelHoverClose();
              hoverCloseTimer.current = setTimeout(() => {
                if (
                  !collapsedPopover.current?.contains(document.activeElement)
                ) {
                  setCollapsedMenuKey(undefined);
                }
              }, 150);
            }}>
            <NavItemButton
              current={item.children?.some((child) =>
                selectedKeys.includes(child.key)
              )}
              icon={item.icon}
              label={t(item.title)}
              open={collapsedMenuKey === item.key}
              size="xl"
              variant="solid"
              // Hover has already opened the group before a pointer press reaches its trigger.
              onPress={() => setCollapsedMenuKey(item.key)}
            />
          </span>
          {/* Hover menus must leave their triggers and neighbouring groups interactive. */}
          <Dropdown.Popover
            isNonModal
            className="tw:w-auto tw:min-w-56"
            placement={isDirectionRTL ? 'left top' : 'right top'}>
            <div
              ref={collapsedPopover}
              role="presentation"
              onMouseEnter={cancelHoverClose}
              onMouseLeave={() => setCollapsedMenuKey(undefined)}>
              <Dropdown.Menu
                aria-label={t(item.title)}
                selectedKeys={new Set(selectedKeys)}>
                {item.children?.map((child) => (
                  <Dropdown.Item
                    data-testid={child.dataTestId}
                    href={child.redirect_url}
                    icon={child.icon}
                    id={child.key}
                    key={child.key}
                    label={t(child.title)}
                    size="lg"
                    onAction={() => navigateToItem(child, item.key)}
                  />
                ))}
              </Dropdown.Menu>
            </div>
          </Dropdown.Popover>
        </Dropdown.Root>
      );
    }

    return (
      <details
        className="tw:rounded-xl tw:open:border tw:open:border-t-0 tw:open:border-brand-subtle"
        open={openKeys.includes(item.key)}
        onToggle={(event) => toggleGroup(item.key, event.currentTarget.open)}>
        <NavItemBase
          current={item.children?.some((child) =>
            selectedKeys.includes(child.key)
          )}
          icon={item.icon}
          size={registryBrowse ? 'compact' : 'lg'}
          truncate={false}
          type="collapsible"
          variant={registryBrowse ? 'subtle' : 'solid'}>
          <span data-testid={item.dataTestId}>{t(item.title)}</span>
        </NavItemBase>
        <ul className="tw:m-0 tw:list-none tw:p-0">
          {item.children?.map((child) => (
            <li data-testid={`side-bar-${child.dataTestId}`} key={child.key}>
              {renderLeaf(child, item.key)}
            </li>
          ))}
        </ul>
      </details>
    );
  };

  return (
    <aside
      className={classNames(
        'app-sidebar',
        HIDDEN_SCROLL_Y_CLASS,
        'tw:h-screen',
        {
          'tw:border-e tw:border-secondary tw:bg-canvas': registryBrowse,
          'sidebar-collapsed': isSidebarCollapsed,
          'left-sidebar-col-rtl': isDirectionRTL,
          'sidebar-open': !isSidebarCollapsed,
          'tw:w-18 tw:min-w-18 tw:max-w-18': isSidebarCollapsed,
          'tw:w-57 tw:min-w-57 tw:max-w-57':
            !isSidebarCollapsed && !registryBrowse,
          'tw:w-58 tw:min-w-58 tw:max-w-58': expandedRegistry,
        }
      )}
      data-testid="left-sidebar"
      dir={getLanguageDirection(i18n)}>
      <div
        className={classNames(
          'logo-container tw:my-5 tw:h-10 tw:px-7 tw:text-left',
          {
            'tw:flex tw:items-center tw:justify-between tw:gap-1':
              registryBrowse,
            'tw:mt-3! tw:mb-3.5! tw:h-9!': expandedRegistry,
            'tw:my-4! tw:flex-col tw:px-0! tw:h-auto!': collapsedRegistry,
          }
        )}>
        <Link
          className={classNames('flex-shrink-0', { 'tw:h-9': registryBrowse })}
          id="openmetadata_logo"
          to="/">
          <BrandImage
            className="vertical-middle h-full"
            dataTestId="image"
            height={40}
            isMonoGram={isSidebarCollapsed}
            width="auto"
          />
        </Link>
        {registryBrowse && (
          <ButtonUtility
            icon={isSidebarCollapsed ? ExpandPanel : CollapsePanel}
            size="md"
            tooltip={t(isSidebarCollapsed ? 'label.expand' : 'label.collapse')}
            onPress={() =>
              setPreference({ isSidebarCollapsed: !isSidebarCollapsed })
            }
          />
        )}
      </div>
      <div className="left-sidebar-layout tw:h-[calc(100vh-80px)]">
        <Box
          className={`menu-container tw:h-full ${HIDDEN_SCROLL_Y_CLASS}`}
          direction="col">
          <nav aria-label={t('label.navigation')} className="top-menu tw:grow">
            <ul
              className={classNames(
                'left-sidebar-menu tw:m-0 tw:flex tw:list-none tw:flex-col tw:py-0',
                {
                  'tw:gap-2 tw:ps-4 tw:pe-0': !registryBrowse,
                  'tw:gap-0.5 tw:px-2.5': expandedRegistry,
                  'tw:gap-1.5 tw:px-2': collapsedRegistry,
                }
              )}>
              {sideBarItems.map((item) => (
                <li data-testid={`side-bar-${item.dataTestId}`} key={item.key}>
                  {item.children?.length ? renderGroup(item) : renderLeaf(item)}
                </li>
              ))}
            </ul>
          </nav>
          <nav
            aria-label={t('label.setting-plural')}
            className="bottom-menu tw:shrink-0 tw:ps-4">
            <Divider className="tw:mt-4 tw:mb-2" />
            <ul className="tw:m-0 tw:flex tw:list-none tw:flex-col tw:gap-2 tw:p-0">
              {[SETTING_ITEM, LOGOUT_ITEM].map((item) => (
                <li key={item.key}>{renderLeaf(item)}</li>
              ))}
            </ul>
            <AppModeSwitcher
              className={classNames('tw:mt-2 tw:mb-4', {
                'tw:flex tw:justify-center': isSidebarCollapsed,
              })}
              variant={isSidebarCollapsed ? 'icon' : 'card'}
            />
          </nav>
        </Box>
      </div>
      {isConfirmLogoutModalOpen && (
        <SimpleModal
          isOpen
          footer={
            <>
              <Button color="secondary" onClick={hideConfirmLogoutModal}>
                {t('label.cancel')}
              </Button>
              <Button
                color="primary"
                data-testid="confirm-logout"
                onClick={onLogoutHandler}>
                {t('label.logout')}
              </Button>
            </>
          }
          title={t('label.logout')}
          width={360}
          onCancel={hideConfirmLogoutModal}>
          <Typography color="secondary">
            {t('message.logout-confirmation')}
          </Typography>
        </SimpleModal>
      )}
    </aside>
  );
};

export default LeftSidebar;
