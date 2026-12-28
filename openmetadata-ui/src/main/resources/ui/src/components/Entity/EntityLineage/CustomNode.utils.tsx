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
  ButtonUtility,
  Skeleton,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Dataflow01,
  Minus,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import {
  Fragment,
  memo,
  RefObject,
  useCallback,
  useMemo,
  useState,
} from 'react';
import { Handle, HandleProps, HandleType, Position } from 'reactflow';
import { EntityLineageNodeType } from '../../../enums/entity.enum';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { DataType } from '../../../generated/entity/data/table';
import { ColumnTestSummaryDefinition } from '../../../generated/tests/testCase';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { EntityChildrenItem } from '../../../interface/lineage.interface';
import { getColumnDisplayName } from '../../../utils/EntityNameUtils';
import { t } from '../../../utils/i18next/LocalUtil';
import { onColumnMouseEnter } from '../../../utils/Lineage/handlers/columnInteractions';
import { getColumnDataTypeIcon } from '../../../utils/TableUtils';
import LineageColumnMenu from '../../Lineage/LineageColumnMenu/LineageColumnMenu';
import { BASE_NODE_FILL_CLASS } from './CustomNode.constants';
import TestSuiteSummaryWidget from './TestSuiteSummaryWidget/TestSuiteSummaryWidget.component';

const DEPTH_INDENT_PX = 16;

export const getHandleByType = (
  isConnectable: HandleProps['isConnectable'],
  position: Position,
  type: HandleType,
  className?: string,
  id?: string
) => {
  return (
    <Handle
      className={className}
      id={id}
      isConnectable={isConnectable}
      position={position}
      type={type}
    />
  );
};

// Public API: openmetadata-collate builds its column handles with this.
export const getColumnHandle = (
  nodeType: string,
  isConnectable: HandleProps['isConnectable'],
  className?: string,
  id?: string
) => {
  if (nodeType === EntityLineageNodeType.NOT_CONNECTED) {
    return null;
  }

  return (
    <Fragment>
      {getHandleByType(isConnectable, Position.Left, 'target', className, id)}
      {getHandleByType(isConnectable, Position.Right, 'source', className, id)}
    </Fragment>
  );
};

const ExpandHandle = ({
  direction,
  onClickHandler,
}: {
  direction: LineageDirection;
  onClickHandler: (depth: number) => void;
}) => {
  const [showExpandAll, setShowExpandAll] = useState(false);

  const handleLineageNodeHandleClick = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
  }, []);

  const handleLineageNodeHandleMouseOver = useCallback(() => {
    setShowExpandAll(true);
  }, []);

  const handleLineageNodeHandleMouseOut = useCallback(() => {
    setShowExpandAll(false);
  }, []);

  const handleLineageExpandIconClick = useCallback(() => {
    onClickHandler(1);
  }, [onClickHandler]);

  const handleLineageExpandAllIconClick = useCallback(() => {
    onClickHandler(50);
  }, [onClickHandler]);

  return (
    <div
      className={classNames(
        'absolute lineage-node-handle-expand-all flex-center',
        direction === LineageDirection.Downstream
          ? 'react-flow__handle-right'
          : 'react-flow__handle-left'
      )}
      role="presentation"
      onBlur={handleLineageNodeHandleMouseOut}
      onClick={handleLineageNodeHandleClick}
      onFocus={handleLineageNodeHandleMouseOver}
      onMouseOut={handleLineageNodeHandleMouseOut}
      onMouseOver={handleLineageNodeHandleMouseOver}>
      <ButtonUtility
        data-testid="plus-icon"
        icon={Plus}
        size="xs"
        tooltip={t('label.expand')}
        onClick={handleLineageExpandIconClick}
      />
      {showExpandAll && (
        <>
          <div className="lineage-expand-icons-separator" />
          <ButtonUtility
            data-testid="lineage-expand-all-btn"
            icon={Dataflow01}
            size="xs"
            tooltip={t('label.expand-all')}
            onClick={handleLineageExpandAllIconClick}
          />
        </>
      )}
    </div>
  );
};

export const getExpandHandle = (
  direction: LineageDirection,
  onClickHandler: (depth: number) => void
) => {
  return <ExpandHandle direction={direction} onClickHandler={onClickHandler} />;
};

export const getCollapseHandle = (
  direction: LineageDirection,
  onClickHandler: () => void
) => {
  return (
    <ButtonUtility
      // custom-node.less `.react-flow .lineage-node-handle` owns size, radius,
      // border colour and surface bg (!important).
      className={classNames(
        'tw:absolute! lineage-node-minus lineage-node-handle flex-center nodrag nopan tw:border',
        direction === LineageDirection.Downstream
          ? 'react-flow__handle-right'
          : 'react-flow__handle-left'
      )}
      data-testid={
        direction === LineageDirection.Downstream
          ? 'downstream-collapse-handle'
          : 'upstream-collapse-handle'
      }
      // Playwright targets the glyph by test id, so it stays an element.
      icon={
        <Minus
          data-icon
          className="tw:dark:[&_path]:fill-fg-quaternary tw:text-utility-gray-500"
          data-testid="minus-icon"
        />
      }
      size="xs"
      tooltip={t('label.collapse')}
      onClick={(e: React.MouseEvent<HTMLButtonElement>) => {
        e.stopPropagation();
        onClickHandler();
      }}
    />
  );
};

// The parent path gives way first, so a deep path never hides the column name;
// the name keeps at most 3/4 so some of the path always shows.
const ColumnNameLabel = ({
  name,
  parentPath,
}: {
  name: string;
  parentPath?: string;
}) =>
  parentPath ? (
    <Tooltip
      excludeTriggerFromTabOrder
      title={`${parentPath}.${name}`}
      triggerClassName="custom-node-column-label tw:flex tw:min-w-0 tw:max-w-full">
      <Typography
        as="span"
        className="tw:min-w-0 tw:truncate"
        color="secondary">
        {`${parentPath}.`}
      </Typography>
      <Typography as="span" className="tw:max-w-3/4 tw:shrink-0 tw:truncate">
        {name}
      </Typography>
    </Tooltip>
  ) : (
    <Typography
      as="span"
      className="custom-node-column-label"
      ellipsis={{ tooltip: true }}>
      {name}
    </Typography>
  );

const getColumnNameContent = (
  column: EntityChildrenItem,
  isLoading: boolean,
  parentPath?: string
) => {
  if (isLoading) {
    return <Skeleton height={32} variant="rounded" width={72} />;
  }

  return (
    <>
      {'dataType' in column && column.dataType && (
        <div className="custom-node-name-icon">
          {getColumnDataTypeIcon({
            dataType: column.dataType as DataType,
            width: '14px',
          })}
        </div>
      )}
      <ColumnNameLabel
        name={getColumnDisplayName(column)}
        parentPath={parentPath}
      />
    </>
  );
};

interface ColumnContentProps {
  column: EntityChildrenItem;
  showDataObservabilitySummary: boolean;
  isLoading: boolean;
  summary?: ColumnTestSummaryDefinition;
  depth?: number;
  // Shown before the name when the list is flattened and parent rows are hidden.
  parentPath?: string;
  className?: string;
  onColumnHover?: (columnFqn?: string) => void;
  onColumnSelect?: (columnFqn?: string) => void;
  onColumnLineageEdit?: (
    columnFqn: string,
    direction: LineageDirection,
    triggerRef: RefObject<HTMLElement>
  ) => void;
}

const ColumnContentInner = ({
  column,
  showDataObservabilitySummary,
  isLoading,
  summary,
  depth = 0,
  parentPath,
  className = '',
  onColumnHover,
  onColumnSelect,
  onColumnLineageEdit,
}: ColumnContentProps) => {
  const { selectedColumn, setSelectedColumn, setTracedColumns, tracedColumns } =
    useLineageStore();

  const { fullyQualifiedName } = column;

  const isColumnTraced = tracedColumns.has(fullyQualifiedName ?? '');

  const handleClick = useCallback(
    (e: React.MouseEvent) => {
      e.stopPropagation();
      setSelectedColumn(fullyQualifiedName ?? '');
      onColumnSelect?.(fullyQualifiedName);
    },
    [fullyQualifiedName, onColumnSelect, setSelectedColumn]
  );

  const handleMouseEnter = useCallback(() => {
    if (selectedColumn) {
      return;
    }
    onColumnHover?.(fullyQualifiedName);
    onColumnMouseEnter(fullyQualifiedName ?? '');
  }, [fullyQualifiedName, onColumnHover, selectedColumn]);

  const handleMouseLeave = useCallback(() => {
    if (selectedColumn) {
      return;
    }
    onColumnHover?.(undefined);
    setTracedColumns(new Set());
  }, [onColumnHover, selectedColumn, setTracedColumns]);

  const columnNameContentRender = useMemo(
    () => getColumnNameContent(column, isLoading, parentPath),
    [column, isLoading, parentPath]
  );

  return (
    <div
      className={classNames(
        `custom-node-column-container tw:text-primary ${className}`,
        { 'custom-node-header-column-tracing': isColumnTraced }
      )}
      data-testid={`column-${fullyQualifiedName}`}
      role="presentation"
      style={{
        paddingLeft: depth * DEPTH_INDENT_PX + 8, // 8px is base padding
      }}
      onClick={handleClick}
      onMouseDown={handleClick}
      onMouseEnter={handleMouseEnter}
      onMouseLeave={handleMouseLeave}>
      <div
        className={classNames('custom-node-column-row tw:group', {
          // Room for the absolutely positioned column menu.
          'tw:pr-7': onColumnLineageEdit && fullyQualifiedName,
        })}>
        <div className="custom-node-name-container">
          {columnNameContentRender}
        </div>

        {'constraint' in column && column.constraint && (
          <div
            className={
              showDataObservabilitySummary
                ? 'custom-node-constraint text-left'
                : 'custom-node-constraint text-right'
            }>
            {column.constraint}
          </div>
        )}
        {showDataObservabilitySummary && (
          <div className="custom-node-summary">
            <TestSuiteSummaryWidget
              isLoading={isLoading}
              size="small"
              summary={summary}
            />
          </div>
        )}
        {onColumnLineageEdit && fullyQualifiedName && (
          <span className="lineage-column-menu tw:absolute tw:top-1/2 tw:right-1 tw:flex tw:-translate-y-1/2 tw:items-center tw:opacity-0 tw:group-hover:opacity-100 tw:focus-within:opacity-100">
            <LineageColumnMenu
              onEdit={(direction, triggerRef) =>
                onColumnLineageEdit(fullyQualifiedName, direction, triggerRef)
              }
            />
          </span>
        )}
      </div>
    </div>
  );
};

export const ColumnContent = memo(ColumnContentInner, (prev, next) => {
  const coreColumnPropsEqual =
    prev.column === next.column &&
    prev.isLoading === next.isLoading &&
    prev.showDataObservabilitySummary === next.showDataObservabilitySummary;
  const renderPropsEqual =
    prev.summary === next.summary &&
    prev.depth === next.depth &&
    prev.parentPath === next.parentPath &&
    prev.className === next.className;
  const columnCallbacksEqual =
    prev.onColumnHover === next.onColumnHover &&
    prev.onColumnSelect === next.onColumnSelect &&
    prev.onColumnLineageEdit === next.onColumnLineageEdit;

  return coreColumnPropsEqual && renderPropsEqual && columnCallbacksEqual;
});

/**
 * Dark swaps the static grey node/badge/handle borders (custom-node.less
 * `@lineage-border`) for border-primary. A variable rather than a border class so
 * the less hover/highlight/tracing states keep winning over it.
 */
export const LINEAGE_NODE_DARK_CLASS =
  'tw:dark:[--lineage-node-border:var(--tw-color-border-primary)]';

/**
 * The base node's own fill is a gradient layer, which would sit above the
 * background-color that the selected states set (brand, or error when quality
 * failed), so it yields while selected. An unselected failed-quality node only
 * changes its border, so it keeps the fill.
 */
export const hasBaseNodeFill = ({
  isBaseNode,
  isSelected,
}: {
  isBaseNode: boolean;
  isSelected: boolean;
}) => isBaseNode && !isSelected;

export function getNodeClassNames({
  isSelected,
  showDqTracing,
  isTraced,
  isBaseNode,
  isChildrenListExpanded,
}: {
  isSelected: boolean;
  showDqTracing: boolean;
  isTraced: boolean;
  isBaseNode: boolean;
  isChildrenListExpanded: boolean;
}) {
  return classNames(
    'lineage-node p-0',
    LINEAGE_NODE_DARK_CLASS,
    isSelected ? 'custom-node-header-active' : 'custom-node-header-normal',
    {
      'data-quality-failed-custom-node-header': showDqTracing,
      'custom-node-header-tracing': isTraced,
      'lineage-base-node': isBaseNode,
      [BASE_NODE_FILL_CLASS]: hasBaseNodeFill({ isBaseNode, isSelected }),
      'columns-expanded': isChildrenListExpanded,
    }
  );
}
