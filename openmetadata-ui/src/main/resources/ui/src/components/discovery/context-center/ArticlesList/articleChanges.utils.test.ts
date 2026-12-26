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
import { TagLabel } from '../../../../generated/type/tagLabel';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  getDomainPatch,
  getMovePatch,
  getTagPatch,
  getTopmostArticles,
} from './articleChanges.utils';

const folder = { id: 'f1', fullyQualifiedName: 'policies' } as KnowledgePage;
const loose = { id: 'a1' } as KnowledgePage;
const inside = { ...loose, parent: { id: 'f1', type: 'page' } };
const PII = { tagFQN: 'PII.Sensitive' } as TagLabel;
const TIER = { tagFQN: 'Tier.Tier1' } as TagLabel;

describe('getMovePatch', () => {
  it('puts an article into a folder', () => {
    expect(getMovePatch(loose, folder)).toEqual([
      {
        op: 'add',
        path: '/parent',
        value: { id: 'f1', type: 'page', fullyQualifiedName: 'policies' },
      },
    ]);
  });

  it('takes an article out of its folder', () => {
    expect(getMovePatch(inside)).toEqual([{ op: 'remove', path: '/parent' }]);
  });

  it('changes nothing for an article that is there already', () => {
    expect(getMovePatch(inside, folder)).toEqual([]);
    expect(getMovePatch(loose)).toEqual([]);
  });
});

describe('getDomainPatch', () => {
  const risk = { id: 'd1', type: 'domain', fullyQualifiedName: 'Risk' };
  const finance = { ...risk, id: 'd2', fullyQualifiedName: 'Finance' };

  it('replaces the domain an article is in', () => {
    expect(getDomainPatch({ ...loose, domains: [finance] }, risk)).toEqual([
      { op: 'add', path: '/domains', value: [risk] },
    ]);
  });

  it('changes nothing for an article that is in it already', () => {
    expect(getDomainPatch({ ...loose, domains: [risk] }, risk)).toEqual([]);
  });
});

describe('getTagPatch', () => {
  it('adds a tag to an article without any', () => {
    expect(getTagPatch(loose, [PII])).toEqual([
      { op: 'add', path: '/tags', value: [PII] },
    ]);
  });

  it('keeps the tags an article has and skips the ones it has already', () => {
    expect(getTagPatch({ ...loose, tags: [TIER] }, [TIER, PII])).toEqual([
      { op: 'add', path: '/tags/1', value: PII },
    ]);
    expect(getTagPatch({ ...loose, tags: [TIER] }, [TIER])).toEqual([]);
  });
});

describe('getTopmostArticles', () => {
  const named = (fullyQualifiedName: string) =>
    ({ fullyQualifiedName } as KnowledgePage);

  it('leaves out an article under another picked one', () => {
    const guide = named('guide');

    expect(getTopmostArticles([named('guide.chapter.section'), guide])).toEqual(
      [guide]
    );
  });

  it('keeps an article whose name only starts like another', () => {
    const picked = [named('guide'), named('guidelines')];

    expect(getTopmostArticles(picked)).toEqual(picked);
  });
});
