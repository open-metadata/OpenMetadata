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
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { EntityHistory } from '../../../../generated/type/entityHistory';
import { publishLabels } from '../../../../utils/BpmnDocumentUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { BpmnModel, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { CATEGORY_LABELS } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.constants';
import { healthOf, LinkedAsset } from './linkedAssets.utils';

/** “Validate order”, “Ship order”: step names as the design quotes them in running text. */
export const quoteStepNames = (names: readonly string[]) =>
  names.map((name) => `“${name}”`).join(', ');

/** The domain, owner and process type under the title, each only when set. */
export const processSubtitle = (
  { domains, owners, processCategory }: BusinessProcess,
  t: TFunction
) =>
  [
    domains?.[0] && getEntityName(domains[0]),
    owners?.[0] && getEntityName(owners[0]),
    processCategory &&
      t('label.category-process', {
        category: t(CATEGORY_LABELS[processCategory]),
      }),
  ]
    .filter(Boolean)
    .join(' · ');

export const healthHint = (assets: readonly LinkedAsset[], t: TFunction) => {
  if (assets.length === 0) {
    return t('message.bpmn-health-no-assets');
  }
  const flagged = assets.filter((asset) => healthOf(asset) !== 'pass').length;

  return flagged > 0
    ? t('message.bpmn-health-need-attention', {
        flagged,
        total: assets.length,
      })
    : t('message.bpmn-health-all-passing', { total: assets.length });
};

export interface PublishedVersion {
  /** the entity version the publish made, which its version page is at */
  version: number;
  label: string;
  isLive: boolean;
  publishedAt?: number;
  publishedBy?: string;
}

/** Every publish of the process, newest first; the newest is the one viewers see. */
export const publishedVersions = (
  history: EntityHistory
): PublishedVersion[] => {
  const labels = publishLabels(history);

  return (history.versions ?? [])
    .map(
      (v) =>
        JSON.parse(v) as Pick<
          BusinessProcess,
          'version' | 'updatedAt' | 'updatedBy'
        >
    )
    .flatMap(({ version, updatedAt, updatedBy }) => {
      const label = version === undefined ? undefined : labels.get(version);

      return version !== undefined && label
        ? [{ version, label, publishedAt: updatedAt, publishedBy: updatedBy }]
        : [];
    })
    .sort((a, b) => b.version - a.version)
    .map((row, i) => ({ ...row, isLive: i === 0 }));
};

/** Containers are where steps sit, not steps; picking one shows the process, not a step card. */
const NOT_A_STEP: ReadonlySet<ShapeInfo['kind']> = new Set([
  'lane',
  'participant',
]);

/** The step the canvas selection names, or nothing when it names no shape or only a container. */
export const stepOf = (
  model: BpmnModel | undefined,
  id: string | undefined
): ShapeInfo | undefined => {
  const shape = id ? model?.shapes.get(id) : undefined;

  return shape && !NOT_A_STEP.has(shape.kind) ? shape : undefined;
};
