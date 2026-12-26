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
import { compare, Operation } from 'fast-json-patch';
import { difference, isNil, omitBy, pick } from 'lodash';
import { Tag } from '../../../../generated/entity/classification/tag';
import { EntityReference } from '../../../../generated/entity/type';
import {
  LabelType,
  State,
  TagLabel,
} from '../../../../generated/type/tagLabel';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getFilterTags } from '../../../../utils/TableTags/TableTags.utils';
import { updateTierTag } from '../../../../utils/TagsPureUtils';
import { DataAssetOption } from '../../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList.interface';
import { getDataAssets } from './ArticlePage.utils';

const PROPERTIES = [
  'certification',
  'dataProducts',
  'domains',
  'owners',
  'relatedEntities',
  'reviewers',
  'tags',
] as const;

/** What people set about an article beside its title and text. */
export type ArticlePropertyChange = Partial<
  Pick<KnowledgePage, (typeof PROPERTIES)[number]>
>;

export const getPropertiesPatch = (
  article: KnowledgePage,
  change: ArticlePropertyChange
): Operation[] =>
  compare(omitBy(pick(article, Object.keys(change)), isNil), change);

/** Every property as it was saved. One left out of the answer is empty now. */
export const readProperties = (saved: KnowledgePage): ArticlePropertyChange =>
  Object.fromEntries(PROPERTIES.map((name) => [name, saved[name]]));

/** The tags with the ones of one kind replaced; those of other kinds and the tier stay. */
export const replaceTags = (
  tags: TagLabel[],
  kind: keyof ReturnType<typeof getFilterTags>,
  picked: TagLabel[]
): TagLabel[] => [
  ...picked.map((tag) => ({
    ...tag,
    labelType: tag.labelType ?? LabelType.Manual,
    state: tag.state ?? State.Confirmed,
  })),
  ...difference(tags, getFilterTags(tags)[kind]),
];

export const replaceTier = (tags: TagLabel[], tier?: Tag): TagLabel[] =>
  updateTierTag(tags, tier);

export const toAssetOptions = (article: KnowledgePage): DataAssetOption[] =>
  getDataAssets(article).map((reference) => ({
    displayName: getEntityName(reference),
    label: getEntityName(reference),
    reference,
    value: reference.fullyQualifiedName,
  }));

/** What the article relates to, with its data assets replaced; people and teams stay. */
export const replaceDataAssets = (
  article: KnowledgePage,
  picked: DataAssetOption[]
): EntityReference[] => [
  ...difference(article.relatedEntities ?? [], getDataAssets(article)),
  ...picked.map(({ reference }) => reference),
];

const MOST_PEOPLE = 4;

/** Who is shown, and who is only counted: the last place goes to the count when they do not fit. */
export const splitPeople = <Person>(people: Person[]) => {
  const shown =
    people.length > MOST_PEOPLE ? people.slice(0, MOST_PEOPLE - 1) : people;

  return { shown, rest: people.slice(shown.length) };
};
