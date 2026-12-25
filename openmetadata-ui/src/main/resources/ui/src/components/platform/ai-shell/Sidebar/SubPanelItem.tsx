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
import { Badge, ButtonUtility } from '@openmetadata/ui-core-components';
import {
  ChevronDown,
  ChevronRight,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { isNumber } from 'lodash';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { SubNavItem, SubNavItemTree } from './navConfig';

export interface SubPanelItemProps {
  item: SubNavItem;
  isActive: boolean;
  count?: number;
  /** Where a path item leads, resolved against the current location. */
  href?: string;
  /** Set when the item opens into a tree under its row. */
  tree?: SubNavItemTree;
  onAction: (item: SubNavItem) => void;
}

type SubPanelItemRowProps = Omit<SubPanelItemProps, 'tree'> & {
  hasTree: boolean;
};

const SubPanelItemRow: FC<SubPanelItemRowProps> = ({
  item,
  isActive,
  count,
  href,
  hasTree,
  onAction,
}) => {
  const { t } = useTranslation();
  const label = t(item.labelKey);
  const Icon = isActive && item.activeIcon ? item.activeIcon : item.icon;
  const className = classNames(
    'ask-sub-panel__item tw:max-md:h-auto! tw:max-md:min-h-8!',
    {
      'tw:min-w-0 tw:flex-1': hasTree,
      'ask-sub-panel__item--active': isActive,
      'ask-sub-panel__item--emphasized': item.emphasized,
    }
  );
  const content = (
    <>
      {Icon ? (
        <span className="ask-sub-panel__item-icon">
          <Icon height={20} width={20} />
        </span>
      ) : null}
      <span className="ask-sub-panel__item-label tw:max-md:wrap-anywhere tw:max-md:whitespace-normal!">
        {label}
      </span>
      {isNumber(count) ? (
        <Badge color={item.badgeColor ?? 'gray'} size="sm">
          {count}
        </Badge>
      ) : null}
    </>
  );

  // Intent items fire an action (no route); path items render
  // as anchors so cmd/ctrl-click, middle-click and the
  // right-click "open in new tab" menu work.
  return href && !item.intent ? (
    <Link
      aria-label={label}
      className={className}
      data-testid={`ask-sub-panel-item-${item.key}`}
      to={href}>
      {content}
    </Link>
  ) : (
    <button
      aria-label={label}
      className={className}
      data-testid={`ask-sub-panel-item-${item.key}`}
      type="button"
      onClick={() => onAction(item)}>
      {content}
    </button>
  );
};

const SubPanelItem: FC<SubPanelItemProps> = ({ tree, ...rowProps }) => {
  const { t } = useTranslation();
  const { item } = rowProps;

  return tree ? (
    <li>
      <div className="tw:group/menu-row tw:flex tw:items-center tw:gap-0.5">
        <SubPanelItemRow hasTree {...rowProps} />
        {tree.actions}
        <ButtonUtility
          aria-expanded={tree.isOpen}
          data-testid={`ask-sub-panel-item-${item.key}-toggle`}
          icon={tree.isOpen ? ChevronDown : ChevronRight}
          size="xs"
          tooltip={`${t(tree.isOpen ? 'label.collapse' : 'label.expand')} ${t(
            item.labelKey
          )}`}
          type="button"
          onClick={tree.onToggle}
        />
      </div>
      {tree.isOpen ? <div className="tw:pt-1.5">{tree.content}</div> : null}
    </li>
  ) : (
    <li>
      <SubPanelItemRow {...rowProps} hasTree={false} />
    </li>
  );
};

export default SubPanelItem;
