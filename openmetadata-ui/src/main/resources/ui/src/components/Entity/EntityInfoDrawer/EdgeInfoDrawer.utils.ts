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

import { TFunction } from 'i18next';
import { ReactNode } from 'react';
import { Edge, Node } from 'reactflow';
import { NO_DATA_PLACEHOLDER } from '../../../constants/constants';
import {
  ColumnLineage,
  EntityReference as LineagePipelineReference,
  LineageDetails,
} from '../../../generated/type/entityLineage';
import { getRelativeTime } from '../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getChildPathFromFQN } from '../../../utils/FqnUtils';

const getUserTimeValue = (user?: string, timestamp?: number) => {
  const valueParts = [user, getRelativeTime(timestamp)].filter(Boolean);

  return valueParts.length > 0 ? valueParts.join(' ') : NO_DATA_PLACEHOLDER;
};

export type OverviewDataItem = {
  name: string;
  value?: ReactNode;
  url?: string;
  isLink?: boolean;
  visible?: string[];
};

const getSourceOverviewItem = (
  sourceData: Node | undefined,
  t: TFunction
): OverviewDataItem | undefined => {
  if (!sourceData) {
    return undefined;
  }
  const {
    entityType: sourceEntityType = '',
    fullyQualifiedName: sourceFqn = '',
  } = sourceData?.data?.node ?? {};

  return {
    name: t('label.source'),
    value: getEntityName(sourceData?.data?.node),
    url: entityUtilClassBase.getEntityLink(sourceEntityType, sourceFqn),
    isLink: true,
  };
};

const getTargetOverviewItem = (
  targetData: Node | undefined,
  t: TFunction
): OverviewDataItem | undefined => {
  if (!targetData) {
    return undefined;
  }
  const {
    entityType: targetEntityType = '',
    fullyQualifiedName: targetFqn = '',
  } = targetData?.data?.node ?? {};

  return {
    name: t('label.target'),
    value: getEntityName(targetData?.data?.node),
    url: entityUtilClassBase.getEntityLink(targetEntityType, targetFqn),
    isLink: true,
  };
};

const getNodeFqn = (node: Node | undefined): string | undefined =>
  node?.data?.node?.fullyQualifiedName;

const getHandleOverviewItem = (
  handle: string | null | undefined,
  node: Node | undefined,
  labelKey: string,
  t: TFunction
): OverviewDataItem | undefined =>
  handle
    ? {
        name: t(labelKey),
        value: getChildPathFromFQN(handle, getNodeFqn(node)),
      }
    : undefined;

const getColumnMappingsOverviewItem = (
  columns: ColumnLineage[] | undefined,
  isColumnLineage: boolean,
  sourceData: Node | undefined,
  targetData: Node | undefined,
  t: TFunction
): OverviewDataItem | undefined => {
  const sourceFqn = getNodeFqn(sourceData);
  const targetFqn = getNodeFqn(targetData);
  const mappings = (columns ?? []).reduce<string[]>(
    (result, { fromColumns, toColumn }) => {
      if (toColumn && fromColumns?.length) {
        const from = fromColumns
          .map((column) => getChildPathFromFQN(column, sourceFqn))
          .join(', ');
        result.push(`${from} → ${getChildPathFromFQN(toColumn, targetFqn)}`);
      }

      return result;
    },
    []
  );

  return isColumnLineage || mappings.length === 0
    ? undefined
    : { name: t('label.column-plural'), value: mappings.join('; ') };
};

// A rollup edge stands for several lineage edges, so its drawer says how many
// rather than reading as one of them.
const getRollupOverviewItem = (
  weight: number | undefined,
  t: TFunction
): OverviewDataItem | undefined =>
  weight && weight > 1
    ? { name: t('label.edge-plural'), value: String(weight) }
    : undefined;

const getPipelineOverviewItem = (
  pipeline: LineagePipelineReference | undefined,
  pipelineEntityType: string | undefined,
  t: TFunction
): OverviewDataItem | undefined => {
  if (!pipeline) {
    return undefined;
  }

  return {
    name: t('label.edge'),
    value: getEntityName(pipeline),
    url: entityUtilClassBase.getEntityLink(
      pipelineEntityType as string,
      pipeline.fullyQualifiedName as string
    ),
    isLink: true,
  };
};

const getCreatedByOverviewItem = (
  edgeInfo: LineageDetails | undefined,
  t: TFunction
): OverviewDataItem | undefined =>
  edgeInfo?.createdBy || edgeInfo?.createdAt
    ? {
        name: t('label.created-by'),
        value: getUserTimeValue(edgeInfo?.createdBy, edgeInfo?.createdAt),
      }
    : undefined;

const getUpdatedByOverviewItem = (
  edgeInfo: LineageDetails | undefined,
  t: TFunction
): OverviewDataItem | undefined =>
  edgeInfo?.updatedBy || edgeInfo?.updatedAt
    ? {
        name: t('label.updated-by'),
        value: getUserTimeValue(edgeInfo?.updatedBy, edgeInfo?.updatedAt),
      }
    : undefined;

export const buildEdgeOverviewData = (
  edge: Edge,
  sourceData: Node | undefined,
  targetData: Node | undefined,
  t: TFunction
): OverviewDataItem[] => {
  const { sourceHandle, targetHandle, data } = edge;
  const edgeInfo: LineageDetails | undefined = data?.edge;
  const { pipeline, pipelineEntityType } = edgeInfo ?? {};

  return [
    getSourceOverviewItem(sourceData, t),
    getHandleOverviewItem(sourceHandle, sourceData, 'label.source-column', t),
    getTargetOverviewItem(targetData, t),
    getHandleOverviewItem(targetHandle, targetData, 'label.target-column', t),
    getRollupOverviewItem(data?.weight, t),
    getColumnMappingsOverviewItem(
      data?.edge?.columns,
      Boolean(data?.isColumnLineage),
      sourceData,
      targetData,
      t
    ),
    getPipelineOverviewItem(pipeline, pipelineEntityType, t),
    getCreatedByOverviewItem(edgeInfo, t),
    getUpdatedByOverviewItem(edgeInfo, t),
  ].filter((item): item is OverviewDataItem => Boolean(item));
};
