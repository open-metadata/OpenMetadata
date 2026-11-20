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
import {
  BusinessProcessLinks,
  EntityReference,
} from '../../../../generated/api/data/businessProcessLinks';
import { TestCaseStatus } from '../../../../generated/tests/testCase';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  DataHealth,
  LinkedDataMark,
} from '../ProcessCanvas/ProcessCanvas.types';
import { isAssetLinkType } from '../ProcessElementPanel/ProcessElementPanel.utils';

/** Worst first, the order the data health list and the asset list read in. */
export const HEALTH_ORDER: readonly DataHealth[] = ['fail', 'warn', 'pass'];

export interface TestCounts {
  failed: number;
  total: number;
}

/** A catalog asset the process links, with what decides its health. */
export interface LinkedAsset {
  entity: EntityReference;
  /** the elements that link it, in the order of the links */
  elementIds: string[];
  /** absent when the asset has no test case or the counts could not be read */
  tests?: TestCounts;
  /** absent when the catalog could not say */
  hasOwner?: boolean;
  tier?: string;
}

/** A failing test outweighs a missing owner; an asset whose facts could not be read is not flagged. */
export const healthOf = ({ tests, hasOwner }: LinkedAsset): DataHealth => {
  if (tests?.failed) {
    return 'fail';
  }

  return hasOwner === false ? 'warn' : 'pass';
};

export const healthNote = (asset: LinkedAsset, t: TFunction): string => {
  const { tests } = asset;
  switch (healthOf(asset)) {
    case 'fail':
      return t('message.bpmn-tests-failing', {
        failed: tests?.failed,
        total: tests?.total,
      });
    case 'warn':
      return t('message.bpmn-no-owner-assigned');
    case 'pass':
      return tests?.total
        ? t('message.bpmn-tests-passing')
        : t('message.bpmn-no-quality-tests');
  }
};

export const worstHealth = (assets: readonly LinkedAsset[]): DataHealth =>
  HEALTH_ORDER.find((health) => assets.some((a) => healthOf(a) === health)) ??
  'pass';

export const byHealth = (a: LinkedAsset, b: LinkedAsset) =>
  HEALTH_ORDER.indexOf(healthOf(a)) - HEALTH_ORDER.indexOf(healthOf(b));

/** Each live data asset the links name once, with every element that links it. */
export const groupAssetLinks = (
  links?: BusinessProcessLinks
): LinkedAsset[] => {
  const assets = new Map<string, LinkedAsset>();
  (links?.links ?? [])
    .filter(
      ({ dangling, deleted, entity }) =>
        !dangling && !deleted && isAssetLinkType(entity.type)
    )
    .forEach(({ elementId, entity }) => {
      const asset = assets.get(entity.id) ?? { entity, elementIds: [] };
      if (!asset.elementIds.includes(elementId)) {
        asset.elementIds.push(elementId);
      }
      assets.set(entity.id, asset);
    });

  return [...assets.values()];
};

export type TestStatusRow = Record<string, string>;

// The report's status buckets come from a lowercase-normalised keyword field.
const FAILED = TestCaseStatus.Failed.toLowerCase();

/** Test counts by asset FQN, from the rows of a report aggregated by origin entity and status. */
export const countTests = (rows: readonly TestStatusRow[]) =>
  rows.reduce<Record<string, TestCounts>>((counts, row) => {
    const fqn = row.originEntityFQN;
    const count = Number(row.document_count) || 0;
    const current = counts[fqn] ?? { failed: 0, total: 0 };

    return {
      ...counts,
      [fqn]: {
        failed:
          current.failed +
          (row['testCaseResult.testCaseStatus']?.toLowerCase() === FAILED
            ? count
            : 0),
        total: current.total + count,
      },
    };
  }, {});

/** Each element's mark on the canvas: its worst asset, and its assets in the order of the links. */
export const marksByElement = (
  assets: readonly LinkedAsset[]
): ReadonlyMap<string, LinkedDataMark> => {
  const byElement = new Map<string, LinkedAsset[]>();
  assets.forEach((asset) =>
    asset.elementIds.forEach((id) =>
      byElement.set(id, [...(byElement.get(id) ?? []), asset])
    )
  );

  return new Map(
    [...byElement].map(([id, linked]) => [
      id,
      {
        health: worstHealth(linked),
        assets: linked.map((asset) => ({
          id: asset.entity.id,
          name: getEntityName(asset.entity),
          health: healthOf(asset),
        })),
      },
    ])
  );
};
