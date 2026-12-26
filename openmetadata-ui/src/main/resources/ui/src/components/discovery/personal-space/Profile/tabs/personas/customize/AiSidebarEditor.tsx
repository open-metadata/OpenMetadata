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
  Card,
  Toggle,
  Tree,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isEqual } from 'lodash';
import { Key, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { NavigationItem } from '../../../../../../../generated/system/ui/uiCustomization';
import {
  getModulesWithHiddenSubItems,
  getSidebarHiddenKeys,
  getSidebarNavigationItems,
  getSidebarSubNavRows,
  getSidebarTreeData,
  moveSidebarNode,
  moveSidebarNodeToRoot,
  SidebarDropPosition,
  SidebarTreeNode,
} from '../../../../../../../pages/CustomizeAppModeSidebarPage/CustomizeAppModeSidebarPage.utils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../../utils/ToastUtils';
import { useAllAppModules } from '../../../../../../platform/ai-shell/sharedAppModules';
import {
  APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT,
  APP_MODE_SIDEBAR_CUSTOMIZATION_KEY,
  APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT,
} from '../../../../../../platform/ai-shell/Sidebar/appModeSidebar.constants';
import {
  buildMainNavItems,
  buildSubNavs,
  MORE_NAV_KEY,
} from '../../../../../../platform/ai-shell/Sidebar/navConfig';
import { withPinnedSubNavItems } from '../../../../../../platform/ai-shell/Sidebar/sidebarCustomization';
import { CustomizeEditorProps } from './customizeEditor.types';
import { savePersonaDocument } from './customizeEditor.utils';

const AiSidebarEditor = ({
  document,
  onDocumentSaved,
  onActionsChange,
}: CustomizeEditorProps) => {
  const { t } = useTranslation();
  const modules = useAllAppModules();
  const moduleItems = useMemo(() => buildMainNavItems(modules), [modules]);
  const subNavs = useMemo(() => buildSubNavs(modules), [modules]);

  const storedNavigation = useMemo(
    () =>
      (document.data?.[APP_MODE_SIDEBAR_CUSTOMIZATION_KEY] ?? null) as
        | NavigationItem[]
        | null,
    [document]
  );
  // Pinned sub-nav items are part of the editable list, so saving here keeps them.
  const items = useMemo(
    () => withPinnedSubNavItems(moduleItems, subNavs, storedNavigation),
    [moduleItems, subNavs, storedNavigation]
  );

  const [treeData, setTreeData] = useState<SidebarTreeNode[]>(() =>
    getSidebarTreeData(
      items,
      storedNavigation,
      APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT
    )
  );
  const [hiddenKeys, setHiddenKeys] = useState<string[]>(() =>
    getSidebarHiddenKeys(items, storedNavigation)
  );
  const [isSaving, setIsSaving] = useState(false);
  const subNavRows = useMemo(
    () => getSidebarSubNavRows(items, subNavs, treeData),
    [items, subNavs, treeData]
  );
  // Read once on mount, as the Tree reads defaultExpandedKeys.
  const [defaultExpandedKeys] = useState(
    () =>
      new Set([
        MORE_NAV_KEY,
        ...getModulesWithHiddenSubItems(subNavRows, hiddenKeys),
      ])
  );

  const baseline = useMemo(
    () =>
      getSidebarNavigationItems(
        items,
        getSidebarTreeData(
          items,
          storedNavigation,
          APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT
        ),
        getSidebarHiddenKeys(items, storedNavigation),
        subNavs
      ),
    [items, storedNavigation, subNavs]
  );

  const current = useMemo(
    () => getSidebarNavigationItems(items, treeData, hiddenKeys, subNavs),
    [items, treeData, hiddenKeys, subNavs]
  );

  const canSave = useMemo(
    () => !isEqual(baseline, current),
    [baseline, current]
  );

  const handleToggle = useCallback((checked: boolean, key: string) => {
    setHiddenKeys((prev) =>
      checked ? prev.filter((k) => k !== key) : [...prev, key]
    );
  }, []);

  const handleReset = useCallback(() => {
    // Reset drops pins too: the default sidebar is the modules alone.
    setTreeData(
      getSidebarTreeData(moduleItems, null, APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT)
    );
    setHiddenKeys(getSidebarHiddenKeys(moduleItems, null));
  }, [moduleItems]);

  const handleSave = useCallback(async () => {
    setIsSaving(true);
    try {
      const saved = await savePersonaDocument(document, (draft) => {
        draft.data = {
          ...draft.data,
          [APP_MODE_SIDEBAR_CUSTOMIZATION_KEY]: current,
        };
      });
      onDocumentSaved(saved);
      window.dispatchEvent(
        new CustomEvent(APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT)
      );
      showSuccessToast(
        t('server.update-entity-success', {
          entity: t('label.app-mode-sidebar'),
        })
      );

      return true;
    } catch (error) {
      showErrorToast(error as AxiosError);

      return false;
    } finally {
      setIsSaving(false);
    }
  }, [document, current, onDocumentSaved, t]);

  const handleItemMove = useCallback(
    ({
      sourceKey,
      targetKey,
      dropPosition,
    }: {
      sourceKey: Key;
      targetKey: Key;
      dropPosition: SidebarDropPosition;
    }) => {
      setTreeData((prev) =>
        moveSidebarNode(
          prev,
          String(sourceKey),
          String(targetKey),
          dropPosition
        )
      );
    },
    []
  );

  const handleItemRootDrop = useCallback((sourceKey: Key) => {
    setTreeData((prev) => moveSidebarNodeToRoot(prev, String(sourceKey)));
  }, []);

  useEffect(() => {
    onActionsChange({
      onSave: handleSave,
      onReset: handleReset,
      canSave,
      isSaving,
    });
  }, [handleSave, handleReset, canSave, isSaving, onActionsChange]);

  const renderNode = (
    node: SidebarTreeNode,
    depth = 1,
    isSubNavRow = false
  ) => {
    const Icon = node.navIcon;
    const subRows = isSubNavRow ? [] : subNavRows.get(node.key) ?? [];

    return (
      <Tree.Item
        className="tw:rounded-none tw:border-b tw:border-secondary tw:last:border-b-0"
        id={node.key}
        key={node.key}
        textValue={node.title}>
        <Tree.ItemContent
          className={classNames(
            // The core indents by `marginLeft`; padding keeps the hover fill and divider full width.
            'tw:ml-0! tw:h-10 tw:rounded-none tw:py-0 tw:pr-3.5',
            {
              'tw:pl-4': depth === 1,
              'tw:pl-10': depth === 2,
              'tw:pl-16': depth > 2,
            }
          )}
          hasChildItems={Boolean(node.children?.length || subRows.length)}>
          <Box
            align="center"
            className="tw:w-full tw:justify-between tw:group"
            direction="row">
            <Box align="center" direction="row" gap={2}>
              {/* React Aria requires a drag slot on every row of a drag-enabled
                  Tree; sub-nav rows keep their module's order, so theirs is
                  disabled and hidden. */}
              <Tree.DragButton
                aria-label={t('label.move')}
                className={
                  isSubNavRow
                    ? 'tw:invisible'
                    : 'tw:opacity-0 tw:group-hover:opacity-100 tw:focus-visible:opacity-100'
                }
                data-testid="ai-sidebar-drag-handle"
                isDisabled={isSubNavRow}
              />
              {Icon && (
                <Icon className="tw:text-fg-tertiary" height={20} width={20} />
              )}
              <Typography size="text-sm">{node.title}</Typography>
            </Box>
            <Toggle
              aria-label={node.title}
              data-testid={`ai-sidebar-switch-${node.key}`}
              isDisabled={node.disablePersonaHide}
              isSelected={!hiddenKeys.includes(node.key)}
              size="sm"
              onChange={(checked) => handleToggle(checked, node.key)}
            />
          </Box>
        </Tree.ItemContent>
        {node.children?.map((child) => renderNode(child, depth + 1))}
        {subRows.map((row) => renderNode(row, depth + 1, true))}
      </Tree.Item>
    );
  };

  return (
    <Card
      className="tw:flex tw:w-95 tw:flex-col tw:overflow-hidden tw:rounded-xl"
      data-testid="ai-sidebar-editor"
      variant="muted">
      <Tree
        aria-label={t('label.app-mode-sidebar')}
        className="tw:gap-0"
        defaultExpandedKeys={defaultExpandedKeys}
        selectionMode="none"
        onItemMove={handleItemMove}
        onItemRootDrop={handleItemRootDrop}>
        {treeData.map((node) => renderNode(node))}
      </Tree>
    </Card>
  );
};

export default AiSidebarEditor;
