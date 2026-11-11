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

import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import {
  BusinessProcessLinks,
  ElementLink,
} from '../../../../generated/api/data/businessProcessLinks';
import { elementsById } from '../../../../utils/BpmnDocumentUtils';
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

/** Root definitions that a data reference points to; they have no shape of their own to count or edit. */
const DATA_DEFINITIONS: ReadonlySet<string> = new Set([
  'dataStore',
  'dataObject',
]);

/** The one rule for what counts as an element: every shape the user can see, so no data definition. */
export const drawnShapes = (model?: BpmnModel) =>
  [...(model?.shapes.values() ?? [])].filter(
    ({ kind }) => !DATA_DEFINITIONS.has(kind)
  );

export const countElements = (model?: BpmnModel) => drawnShapes(model).length;

/** The one rule for what counts as a flow: a sequence or message flow. */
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

export const linkKey = ({ elementId, entity }: ElementLink) =>
  `${elementId}|${entity.type}|${entity.id}`;

/** A link as a change names it: the element, and the id and type of the entity. */
const asChange = ({ elementId, entity }: ElementLink): ElementLink => ({
  elementId,
  entity: { id: entity.id, type: entity.type },
});

/** What one step of the undo history did to the draft's links. */
export interface LinkStep {
  add: ElementLink[];
  remove: ElementLink[];
}

const keysOf = (links: ElementLink[] = []) => new Set(links.map(linkKey));

/**
 * The part of `change` the server holds, from the draft's links before and after it: an added link
 * that is there now and was not before, and a removed link that was there and is gone. A link
 * another editor changed meanwhile is not named by `change`, so it is never part of the step.
 */
export const storedStep = (
  change: BusinessProcessLinkChange,
  before: ElementLink[] = [],
  after: ElementLink[] = []
): LinkStep | undefined => {
  const [added, removed] = [keysOf(change.add), keysOf(change.remove)];
  const [was, is] = [keysOf(before), keysOf(after)];
  const add = after.filter(
    (link) => added.has(linkKey(link)) && !was.has(linkKey(link))
  );
  const remove = before.filter(
    (link) => removed.has(linkKey(link)) && !is.has(linkKey(link))
  );

  return add.length + remove.length > 0 ? { add, remove } : undefined;
};

export const invertStep = ({ add, remove }: LinkStep): LinkStep => ({
  add: remove,
  remove: add,
});

/**
 * `step` as the change to send over the document `xml`, or undefined when nothing is left to send.
 * A link to a deleted entity, or one whose element `xml` lacks, cannot be added, so it is left out.
 */
export const changeOfStep = (
  { add: adding, remove: removing }: LinkStep,
  xml: string
): BusinessProcessLinkChange | undefined => {
  const live = adding.filter(({ deleted }) => !deleted);
  const elements =
    live.length > 0
      ? elementsById(new DOMParser().parseFromString(xml, 'application/xml'))
      : undefined;
  const add = live
    .filter(({ elementId }) => elements?.has(elementId))
    .map(asChange);
  const remove = removing.map(asChange);

  return add.length + remove.length > 0
    ? { ...(add.length > 0 && { add }), ...(remove.length > 0 && { remove }) }
    : undefined;
};

/**
 * The change that turns the links on screen into `target.links` over the document `target.xml`, or
 * undefined when there is none or either side is unknown.
 */
export const linkChangeTo = (
  shown: ElementLink[] | undefined,
  target: { xml: string; links?: ElementLink[] }
): BusinessProcessLinkChange | undefined => {
  if (!shown || !target.links) {
    return undefined;
  }
  const [shownKeys, targetKeys] = [keysOf(shown), keysOf(target.links)];

  return changeOfStep(
    {
      add: target.links.filter((link) => !shownKeys.has(linkKey(link))),
      remove: shown.filter((link) => !targetKeys.has(linkKey(link))),
    },
    target.xml
  );
};
