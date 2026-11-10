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

import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { BpmnModel } from '../ProcessCanvas/bpmn.types';
import { FLOW_NODE_KINDS } from '../ProcessCanvas/bpmnEdit.constants';
import { MetaUpdate } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.types';

const liveLinks = (links?: BusinessProcessLinks) =>
  (links?.links ?? []).filter(({ dangling }) => !dangling);

/** How many live links each element carries, for the badge on the canvas. */
export const countLinksByElement = (links?: BusinessProcessLinks) =>
  liveLinks(links).reduce<Record<string, number>>(
    (counts, { elementId }) => ({
      ...counts,
      [elementId]: (counts[elementId] ?? 0) + 1,
    }),
    {}
  );

export const findElement = (model?: BpmnModel, id?: string) =>
  id ? model?.shapes.get(id) ?? model?.edges.get(id) : undefined;

export const countFlows = (model?: BpmnModel) =>
  [...(model?.edges.values() ?? [])].filter(
    ({ kind }) => kind === 'sequenceFlow' || kind === 'messageFlow'
  ).length;

export const processCounts = (
  model?: BpmnModel,
  links?: BusinessProcessLinks
) => {
  const shapes = [...(model?.shapes.values() ?? [])];

  return {
    steps: shapes.filter(({ kind }) => FLOW_NODE_KINDS.has(kind)).length,
    lanes: shapes.filter(({ kind }) => kind === 'lane').length,
    dataAssets: new Set(liveLinks(links).map(({ entity }) => entity.id)).size,
  };
};

/** The process element fields an entity update also changes in the draft. */
export const metaMirror = (update: MetaUpdate) => ({
  ...('displayName' in update && { name: update.displayName ?? '' }),
  ...('description' in update && { documentation: update.description ?? '' }),
  ...(update.name && { id: update.name }),
});
