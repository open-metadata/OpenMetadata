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
import type { Operation } from 'fast-json-patch';
import { TabSpecificField } from '../../../enums/entity.enum';
import type { Tag } from '../../../generated/entity/classification/tag';
import { EntityStatus } from '../../../generated/entity/data/table';
import type { EntityReference } from '../../../generated/type/entityReference';
import type { TagLabel } from '../../../generated/type/tagLabel';
import { addAssetsToTags, getTagByFqn } from '../../../rest/tagAPI';
import { getEntityByFqnUtil } from '../../../utils/EntityByFqnUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { updateTierTag } from '../../../utils/TagsPureUtils';
import type { ImpactedAssetDocument } from './ImpactAnalysis.types';

/** "add" also replaces a value that is there, so the value on the server need not be known. */
const patchAsset = (
  { id, entityType }: ImpactedAssetDocument,
  path: string,
  value: unknown
) => {
  const operations: Operation[] = [{ op: 'add', path, value }];

  return entityUtilClassBase.getEntityPatchAPI(entityType)(id, operations);
};

export const setOwners =
  (owners: EntityReference[]) => (asset: ImpactedAssetDocument) =>
    patchAsset(
      asset,
      '/owners',
      owners.map(({ id, type }) => ({ id, type }))
    );

export const deprecate = (asset: ImpactedAssetDocument) =>
  patchAsset(asset, '/entityStatus', EntityStatus.Deprecated);

/** The tier is one of the tags, so the others are read first and kept. */
export const setTier = (tier?: Tag) => async (asset: ImpactedAssetDocument) => {
  const current = await getEntityByFqnUtil(
    asset.entityType,
    asset.fullyQualifiedName,
    TabSpecificField.TAGS
  );
  const tags = current && 'tags' in current ? current.tags ?? [] : [];

  return patchAsset(asset, '/tags', updateTierTag(tags as TagLabel[], tier));
};

export const addTags = async (
  tags: TagLabel[],
  assets: ImpactedAssetDocument[]
) => {
  const references = assets.map(({ id, entityType }) => ({
    id,
    type: entityType,
  }));
  const found = await Promise.all(
    tags.map(({ tagFQN }) => getTagByFqn(tagFQN))
  );

  return Promise.allSettled(
    found.map(({ id = '' }) => addAssetsToTags(id, references))
  );
};
