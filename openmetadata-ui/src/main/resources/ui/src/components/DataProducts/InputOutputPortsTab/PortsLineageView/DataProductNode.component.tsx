/*
 *  Copyright 2025 Collate.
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
import { DataProduct } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { memo } from 'react';
import { useTranslation } from 'react-i18next';
import { Handle, Position } from 'reactflow';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { LINEAGE_NODE_DARK_CLASS } from '../../../Entity/EntityLineage/CustomNode.utils';
import { DataProductNodeProps } from './PortsLineageView.types';

const CENTER_NODE_CLASS = classNames(
  'data-product-center-node tw:relative tw:max-w-75 tw:min-w-55 tw:rounded-xl tw:border-2 tw:border-fg-brand-primary',
  'tw:bg-surface tw:px-6 tw:py-4 tw:shadow-[0_4px_12px_var(--tw-shadow-color)] tw:shadow-utility-brand-700/15'
);
const BADGE_CLASS = classNames(
  'data-product-badge tw:absolute tw:-top-3 tw:left-1/2 tw:flex tw:-translate-x-1/2 tw:items-center tw:gap-1 tw:rounded-lg',
  'tw:bg-brand-solid tw:px-3 tw:py-0.5 tw:text-(length:--tw-text-xs) tw:font-semibold tw:text-primary_on-brand'
);

const DataProductNode = memo(({ data }: DataProductNodeProps) => {
  const { t } = useTranslation();
  const { dataProduct } = data;

  return (
    <div
      className={classNames(CENTER_NODE_CLASS, LINEAGE_NODE_DARK_CLASS)}
      data-testid="data-product-center-node">
      <Handle
        className="lineage-node-handle"
        id={`${dataProduct.id}-left`}
        position={Position.Left}
        type="target"
      />
      <Handle
        className="lineage-node-handle"
        id={`${dataProduct.id}-right`}
        position={Position.Right}
        type="source"
      />

      <div className={BADGE_CLASS}>
        <DataProduct size={12} />
        {t('label.data-product')}
      </div>

      <div className="data-product-content tw:mt-2 tw:flex tw:flex-col tw:items-center tw:gap-2">
        <div className="data-product-icon-container tw:flex tw:size-10 tw:items-center tw:justify-center tw:rounded-full tw:bg-utility-brand-100">
          <DataProduct size={24} />
        </div>
        <Typography
          as="h4"
          className="tw:text-center"
          color="secondary"
          title={getEntityName(dataProduct)}>
          {getEntityName(dataProduct)}
        </Typography>
      </div>
    </div>
  );
});

DataProductNode.displayName = 'DataProductNode';

export default DataProductNode;
