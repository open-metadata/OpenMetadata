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
  ButtonUtility,
  Tooltip,
  Tree,
  Typography,
} from '@openmetadata/ui-core-components';
import { Lock01, XClose } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { SidebarTreeNode } from '../../../../pages/CustomizeAppModeSidebarPage/CustomizeAppModeSidebarPage.utils';
import { MORE_NAV_KEY } from '../../ai-shell/Sidebar/navConfig';
import SidebarItemsPicker from './SidebarItemsPicker';
import { usePersonaSidebarDraft } from './usePersonaSidebarDraft';

interface SidebarDraftTreeProps {
  activeKey?: string;
  onOpen: (key: string) => void;
}

/** The sidebar while editing: drag to reorder, remove, open or add items. */
const SidebarDraftTree = ({ activeKey, onOpen }: SidebarDraftTreeProps) => {
  const { t } = useTranslation();
  const {
    visibleTree,
    shownKeys,
    moduleItems,
    pinnableItems,
    setShown,
    move,
    moveToEnd,
  } = usePersonaSidebarDraft();

  const renderNode = (node: SidebarTreeNode) => {
    const Icon = node.navIcon;
    const isMore = node.key === MORE_NAV_KEY;

    return (
      <Tree.Item
        className="tw:group/row"
        id={node.key}
        key={node.key}
        textValue={node.title}>
        <Tree.ItemContent
          hasChildItems={isMore}
          indentPerLevel={16}
          showExpandIcon={isMore}>
          <Box align="center" className="tw:min-w-0 tw:flex-1" gap={2}>
            <Tree.DragButton
              aria-label={t('label.drag-to-reorder-entity', {
                entity: node.title,
              })}
              data-testid={`sidebar-drag-${node.key}`}
            />
            {Icon && (
              <Icon
                aria-hidden
                className="tw:size-5 tw:shrink-0 tw:text-fg-quaternary"
              />
            )}
            <Typography
              className="tw:min-w-0 tw:flex-1 tw:truncate"
              color={node.key === activeKey ? 'brand' : undefined}
              size="text-sm"
              weight={node.key === activeKey ? 'semibold' : 'medium'}>
              {node.title}
            </Typography>
            {node.disablePersonaHide && (
              <Tooltip title={t('label.always-shown')}>
                <Lock01
                  aria-label={t('label.always-shown')}
                  className="tw:size-3.5 tw:shrink-0 tw:text-fg-quaternary"
                />
              </Tooltip>
            )}
            {!node.disablePersonaHide && !isMore && (
              <ButtonUtility
                className="tw:opacity-0 tw:group-focus-within/row:opacity-100 tw:group-hover/row:opacity-100"
                color="tertiary"
                data-testid={`sidebar-remove-${node.key}`}
                icon={XClose}
                size="xs"
                tooltip={t('label.remove-entity', { entity: node.title })}
                onClick={() => setShown(node.key, false)}
              />
            )}
          </Box>
        </Tree.ItemContent>
        {node.children?.map(renderNode)}
      </Tree.Item>
    );
  };

  return (
    <Box data-testid="sidebar-draft-tree" direction="col" gap={2}>
      <Tree
        aria-label={t('label.app-mode-sidebar')}
        defaultExpandedKeys={[MORE_NAV_KEY]}
        selectionMode="none"
        onAction={(key) => key !== MORE_NAV_KEY && onOpen(String(key))}
        onItemMove={({ sourceKey, targetKey, dropPosition }) =>
          move(String(sourceKey), String(targetKey), dropPosition)
        }
        onItemRootDrop={(key) => moveToEnd(String(key))}>
        {visibleTree.map(renderNode)}
      </Tree>
      <SidebarItemsPicker
        items={[...moduleItems, ...pinnableItems]}
        shownKeys={shownKeys}
        onToggle={setShown}
      />
    </Box>
  );
};

export default SidebarDraftTree;
