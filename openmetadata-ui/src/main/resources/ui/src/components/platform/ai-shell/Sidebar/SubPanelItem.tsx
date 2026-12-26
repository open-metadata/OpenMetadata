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
  /** The row's controls take the place of its count while the row is in use. */
  hasActions?: boolean;
};

const COUNT_WITH_ACTIONS =
  'tw:group-hover/menu-row:opacity-0 tw:group-focus-within/menu-row:opacity-0 tw:[@media(hover:none)]:opacity-0';

const SubPanelItemRow: FC<SubPanelItemRowProps> = ({
  item,
  isActive,
  count,
  href,
  hasActions = false,
  onAction,
}) => {
  const { t } = useTranslation();
  const label = t(item.labelKey);
  const Icon = isActive && item.activeIcon ? item.activeIcon : item.icon;
  const className = classNames(
    'ask-sub-panel__item tw:max-md:h-auto! tw:max-md:min-h-8!',
    {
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
        <Badge
          className={classNames({ [COUNT_WITH_ACTIONS]: hasActions })}
          color={item.badgeColor ?? 'gray'}
          size="sm">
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
      <div className="tw:group/menu-row tw:relative">
        <ButtonUtility
          aria-expanded={tree.isOpen}
          className="tw:absolute tw:top-1/2 tw:-left-3.5 tw:-translate-y-1/2"
          data-testid={`ask-sub-panel-item-${item.key}-toggle`}
          icon={tree.isOpen ? ChevronDown : ChevronRight}
          size="xs"
          tooltip={`${t(tree.isOpen ? 'label.collapse' : 'label.expand')} ${t(
            item.labelKey
          )}`}
          type="button"
          onClick={tree.onToggle}
        />
        <SubPanelItemRow
          {...rowProps}
          hasActions={Boolean(tree.actions)}
          isActive={rowProps.isActive && !tree.hasActiveRow}
        />
        {tree.actions ? (
          <span className="tw:absolute tw:inset-y-0 tw:right-2 tw:flex tw:items-center">
            {tree.actions}
          </span>
        ) : null}
      </div>
      {tree.isOpen ? <div className="tw:pt-1.5">{tree.content}</div> : null}
    </li>
  ) : (
    <li>
      <SubPanelItemRow {...rowProps} />
    </li>
  );
};

export default SubPanelItem;
