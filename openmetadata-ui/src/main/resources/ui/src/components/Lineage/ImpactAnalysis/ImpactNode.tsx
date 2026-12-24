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
import { Badge, Box, Typography } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { memo } from 'react';
import { useTranslation } from 'react-i18next';
import { Handle, Position, type NodeProps } from 'reactflow';
import { ImpactResult } from '../../../generated/api/lineage/lineageAnswer';
import { EntityIconSize } from '../../../utils/EntityIconUtils';
import searchClassBase from '../../../utils/SearchClassBase';
import { getResultLabels, RESULT_COLORS } from './ImpactAnalysis.constants';
import type { ImpactNodeData } from './ImpactGraph.utils';

const BORDERS: Record<ImpactResult, string> = {
  [ImpactResult.Affected]: 'tw:border-error-subtle',
  [ImpactResult.PossiblyAffected]: 'tw:border-warning-subtle',
  [ImpactResult.NoRecordedUse]: 'tw:border-secondary tw:opacity-60',
};

const ImpactNode = ({ data }: NodeProps<ImpactNodeData>) => {
  const { t } = useTranslation();
  const { row, name, type, columns, columnCount } = data;

  return (
    <Box
      className={classNames(
        'tw:w-65 tw:rounded-lg tw:border tw:bg-surface tw:px-3 tw:py-2',
        row ? BORDERS[row.result] : 'tw:border-brand'
      )}
      data-testid={`impact-node-${name}`}
      direction="col"
      gap={1}>
      <Handle
        className="tw:invisible"
        isConnectable={false}
        position={Position.Left}
        type="target"
      />
      <Handle
        className="tw:invisible"
        isConnectable={false}
        position={Position.Right}
        type="source"
      />
      <Box align="center" direction="row" gap={2}>
        {searchClassBase.getEntityIcon(
          type,
          undefined,
          undefined,
          EntityIconSize.Size14
        )}
        <Typography ellipsis size="text-sm" weight="medium">
          {name}
        </Typography>
      </Box>
      {row ? (
        <Badge color={RESULT_COLORS[row.result]} size="sm">
          {getResultLabels(t)[row.result]}
        </Badge>
      ) : null}
      {columns.map((column) => (
        <Box className="tw:relative tw:-mx-3 tw:px-3" key={column.fqn}>
          <Handle
            className="tw:invisible"
            id={column.fqn}
            isConnectable={false}
            position={Position.Left}
            type="target"
          />
          <Typography ellipsis size="text-xs">
            {column.name}
          </Typography>
          <Handle
            className="tw:invisible"
            id={column.fqn}
            isConnectable={false}
            position={Position.Right}
            type="source"
          />
        </Box>
      ))}
      {columnCount > columns.length ? (
        <Typography className="tw:text-tertiary" size="text-xs">
          {t('label.plus-count-more', { count: columnCount - columns.length })}
        </Typography>
      ) : null}
    </Box>
  );
};

export default memo(ImpactNode);
