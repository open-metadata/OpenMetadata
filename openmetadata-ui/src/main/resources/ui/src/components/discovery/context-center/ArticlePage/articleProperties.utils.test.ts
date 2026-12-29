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
import { EntityType } from '../../../../enums/entity.enum';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../../generated/type/tagLabel';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  getPropertiesPatch,
  readProperties,
  replaceDataAssets,
  replaceTags,
  replaceTier,
  splitPeople,
  toAssetOptions,
} from './articleProperties.utils';

const makeTag = (tagFQN: string, source = TagSource.Classification) =>
  ({
    tagFQN,
    name: tagFQN,
    source,
    labelType: LabelType.Manual,
    state: State.Confirmed,
  } as TagLabel);

const TIER = makeTag('Tier.Tier1');
const KEEP = makeTag('Policy.Keep');
const TERM = makeTag('Risk.Default', TagSource.Glossary);
const ORDERS = {
  id: 't1',
  type: EntityType.TABLE,
  name: 'orders',
  fullyQualifiedName: 'shop.orders',
};
const DANA = { id: 'u1', type: EntityType.USER, name: 'dana' };
const makePage = (page: Partial<KnowledgePage>) => page as KnowledgePage;

describe('getPropertiesPatch', () => {
  it.each([
    ['one the server left out', {}],
    ['one that was cleared before', { owners: undefined }],
  ])('adds a property to %s', (_, page) => {
    expect(getPropertiesPatch(makePage(page), { owners: [DANA] })).toEqual([
      { op: 'add', path: '/owners', value: [DANA] },
    ]);
  });

  it('clears a property', () => {
    expect(
      getPropertiesPatch(makePage({ owners: [DANA] }), { owners: [] })
    ).toEqual([{ op: 'remove', path: '/owners/0' }]);
  });

  it('sends nothing when the same was picked', () => {
    expect(
      getPropertiesPatch(makePage({ owners: [DANA] }), { owners: [DANA] })
    ).toEqual([]);
  });
});

describe('readProperties', () => {
  it('empties a property the server no longer returns', () => {
    const properties = readProperties(makePage({ owners: [DANA] }));

    expect(properties.owners).toEqual([DANA]);
    expect(properties).toHaveProperty('domains', undefined);
  });
});

describe('replacing tags', () => {
  const tags = [TIER, KEEP, TERM];

  it('replaces the classification tags and keeps the tier and terms', () => {
    const picked = makeTag('PII.Sensitive');

    expect(replaceTags(tags, 'Classification', [picked])).toEqual([
      picked,
      TIER,
      TERM,
    ]);
  });

  it('clears the terms and keeps the rest', () => {
    expect(replaceTags(tags, 'Glossary', [])).toEqual([TIER, KEEP]);
  });

  it('clears the tier and keeps the rest', () => {
    expect(replaceTier(tags)).toEqual([KEEP, TERM]);
  });
});

describe('data assets', () => {
  const page = makePage({ relatedEntities: [DANA, ORDERS] });

  it('offers only data assets, not the people an article relates to', () => {
    expect(toAssetOptions(page).map(({ value }) => value)).toEqual([
      'shop.orders',
    ]);
  });

  it('keeps the people when the data assets are replaced', () => {
    expect(replaceDataAssets(page, [])).toEqual([DANA]);
  });
});

describe('splitPeople', () => {
  it.each([
    [4, 4, 0],
    [5, 3, 2],
  ])('shows %i people as %i and counts %i', (count, shown, rest) => {
    const people = splitPeople(Array.from({ length: count }, String));

    expect(people.shown).toHaveLength(shown);
    expect(people.rest).toHaveLength(rest);
  });
});
