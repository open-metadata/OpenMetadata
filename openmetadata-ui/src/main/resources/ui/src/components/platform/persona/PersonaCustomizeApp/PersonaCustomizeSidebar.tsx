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

import { Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { INERT_PROPS } from '../../../../constants/Inert.constants';
import {
  selectIsReady,
  usePersonaCustomizeStore,
} from '../../../../hooks/platform/usePersonaCustomizeStore';
import { MainNavItem } from '../../ai-shell/Sidebar/navConfig';
import NavItem from '../../ai-shell/Sidebar/NavItem';
import '../../ai-shell/Sidebar/sidebar.less';
import SidebarBrand from '../../ai-shell/Sidebar/SidebarBrand';
import SidebarSearchButton from '../../ai-shell/Sidebar/SidebarSearchButton';
import UserProfileCard from '../../ai-shell/Sidebar/UserProfileCard';
import SidebarDraftTree from './SidebarDraftTree';
import { usePersonaAppNav } from './usePersonaAppNav';

/**
 * The app sidebar of the visual customize mode. It is drawn from the draft, and
 * its items open pages of the mode instead of the real routes.
 */
const PersonaCustomizeSidebar = () => {
  const { t } = useTranslation();
  const { view, nodes, activeItem, goTo } = usePersonaAppNav();
  const isReady = usePersonaCustomizeStore(selectIsReady(view?.fqn));
  const canEdit = usePersonaCustomizeStore((store) => store.canEdit);
  const isEditing = canEdit && view?.mode === 'edit';

  const openPage = (page: string) => goTo({ page });
  const renderItem = (item: MainNavItem) => (
    <NavItem
      active={item.key === activeItem?.key}
      activeIcon={item.activeIcon}
      dataTestId={`persona-nav-item-${item.key}`}
      icon={item.icon}
      key={item.key}
      label={t(item.labelKey)}
      onClick={() => openPage(item.key)}
    />
  );

  return (
    <div
      className="ask-sidebar tw:max-md:min-w-0!"
      data-testid="persona-customize-sidebar">
      <div className="ask-main-panel tw:max-md:min-w-0! tw:max-md:shrink!">
        <div {...INERT_PROPS}>
          <header className="ask-main-panel__header">
            <div className="ask-main-panel__header-brand">
              <SidebarBrand />
            </div>
          </header>
        </div>
        <div {...INERT_PROPS}>
          <SidebarSearchButton />
        </div>
        <nav
          aria-label={t('label.app-mode-sidebar')}
          className="ask-main-panel__nav">
          {isReady && isEditing && (
            <SidebarDraftTree activeKey={activeItem?.key} onOpen={openPage} />
          )}
          {isReady &&
            !isEditing &&
            nodes.map((node) =>
              node.type === 'item'
                ? renderItem(node.item)
                : node.children.length > 0 && (
                    <div key="more">
                      <Typography
                        className="tw:px-1 tw:py-2"
                        color="quaternary"
                        size="text-xs"
                        weight="semibold">
                        {t('label.more')}
                      </Typography>
                      {node.children.map(renderItem)}
                    </div>
                  )
            )}
        </nav>
        <div className="ask-main-panel__footer" {...INERT_PROPS}>
          <UserProfileCard />
        </div>
      </div>
    </div>
  );
};

export default PersonaCustomizeSidebar;
