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
import { isEqual, pick } from 'lodash';
import { EntityType } from '../../../../enums/entity.enum';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import {
  ElementLink,
  LinkTarget,
} from '../../../../generated/api/data/businessProcessLinks';
import { EntityReference } from '../../../../generated/entity/type';
import searchClassBase from '../../../../utils/SearchClassBase';
import { DataAssetOption } from '../../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList.interface';
import { ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { accessibleName } from '../ProcessCanvas/ProcessCanvas.utils';
import { LinkPickerGroups } from './ProcessElementPanel.types';

const ID_AND_TYPE = ['id', 'type'] as const;
const PEOPLE_TYPES: string[] = [EntityType.USER, EntityType.TEAM];

export const isProcessLinkType = (type: string) =>
  type === EntityType.BUSINESS_PROCESS;

export const isPeopleLinkType = (type: string) => PEOPLE_TYPES.includes(type);

export const isAssetLinkType = (type: string) =>
  !isProcessLinkType(type) && !isPeopleLinkType(type);

/** The server owns which entity types each element kind may link to; this only sorts them into pickers. */
export const getLinkPickerGroups = (
  linkTargets: LinkTarget[],
  kind: string
): LinkPickerGroups => {
  const types =
    linkTargets.find((target) => target.kind === kind)?.entityTypes ?? [];
  const searchIndexes = searchClassBase.getEntityTypeSearchIndexMapping();

  return {
    assetIndexes: types
      .filter(isAssetLinkType)
      .flatMap((type) => searchIndexes[type] ?? []),
    canLinkProcesses: types.includes(EntityType.BUSINESS_PROCESS),
    canLinkUsers: types.includes(EntityType.USER),
    canLinkTeams: types.includes(EntityType.TEAM),
  };
};

export const hasLinkPickers = ({ assetIndexes, ...flags }: LinkPickerGroups) =>
  assetIndexes.length > 0 || Object.values(flags).some(Boolean);

export const toAssetOption = (reference: EntityReference): DataAssetOption => ({
  displayName: reference.displayName ?? reference.name ?? '',
  label: reference.displayName ?? reference.name,
  name: reference.name,
  reference,
  value: reference.fullyQualifiedName,
});

/** A picker reports its whole selection, so the change is the difference from the links it started with. */
export const diffLinks = (
  elementId: string,
  current: EntityReference[],
  next: EntityReference[]
): BusinessProcessLinkChange => {
  const toLinks = (refs: EntityReference[]): ElementLink[] =>
    refs.map((ref) => ({
      elementId,
      entity: pick(ref, ID_AND_TYPE) as EntityReference,
    }));
  const has = (refs: EntityReference[], ref: EntityReference) =>
    refs.some((other) =>
      isEqual(pick(other, ID_AND_TYPE), pick(ref, ID_AND_TYPE))
    );

  return {
    add: toLinks(next.filter((ref) => !has(current, ref))),
    remove: toLinks(current.filter((ref) => !has(next, ref))),
  };
};

/** A shape's name, else its element type, else the id of a shape the diagram no longer has. */
export const shapeLabel = (
  shape: ShapeInfo | undefined,
  fallbackId: string | undefined,
  t: TFunction
) =>
  shape
    ? shape.name || accessibleName({ ...shape, name: undefined }, t)
    : fallbackId ?? '';
