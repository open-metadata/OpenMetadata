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
import { getSchema } from '@tiptap/core';
import i18next, { TFunction } from 'i18next';
import { DateTime } from 'luxon';
import enUS from '../../../../locale/languages/en-us.json';
import { getArticleExtensions } from './articleExtensions';
import { compareDocuments } from './documentDiff.utils';
import {
  formatVersionTime,
  readVersions,
  summarizeDetails,
  summarizeText,
  toDocument,
} from './versions.utils';

const schema = getSchema(getArticleExtensions(((key: string) => key) as never));
const i18n = i18next.createInstance();
let t: TFunction;

beforeAll(async () => {
  await i18n.init({
    lng: 'en-US',
    resources: { 'en-US': { translation: enUS } },
  });
  t = i18n.t;
});

const summarize = (before: string, after: string) =>
  summarizeText(
    t,
    compareDocuments(toDocument(schema, before), toDocument(schema, after))
  );

describe('readVersions', () => {
  it('gives each version the text before it, and tells which left the text alone', () => {
    const versions = readVersions({
      entityType: 'page',
      versions: [
        { version: 0.3, description: '<p>b</p>', updatedBy: 'ann' },
        { version: 0.2, description: '<p>b</p>' },
        { version: 0.1, description: '<p>a</p>' },
      ].map((page) => JSON.stringify(page)),
    });

    expect(
      versions.map(({ version, hasNewText, previousText }) => ({
        version,
        hasNewText,
        previousText,
      }))
    ).toEqual([
      { version: '0.3', hasNewText: false, previousText: '<p>b</p>' },
      { version: '0.2', hasNewText: true, previousText: '<p>a</p>' },
      { version: '0.1', hasNewText: true, previousText: undefined },
    ]);
  });
});

describe('summarizeText', () => {
  const rule = '<div data-type="rule" data-level="must">Mask it</div>';

  it.each([
    ['one kind of block', '<p>a</p>', `<p>a</p>${rule}`, 'Added 1 rule'],
    [
      'several kinds of blocks',
      '<p>a</p>',
      `<p>a</p>${rule}<h2>b</h2>`,
      'Added 2 blocks',
    ],
    [
      'several kinds of changes',
      '<p>one two</p><p>gone</p>',
      `<p>one three</p>${rule}`,
      'Added 1 rule, changed 1 line, removed 1 line',
    ],
    ['the same text', '<p>a</p>', '<p>a</p>', 'No text changes'],
  ])('says what changed: %s', (_, before, after, expected) => {
    expect(summarize(before, after)).toBe(expected);
  });
});

describe('summarizeDetails', () => {
  it.each([
    [
      'a tag',
      { fieldsAdded: [{ name: 'tags', newValue: '[{"tagFQN":"Keep"}]' }] },
      'Added the tag Keep',
    ],
    [
      'data assets',
      { fieldsAdded: [{ name: 'relatedEntities', newValue: '[{},{}]' }] },
      'Linked 2 data assets',
    ],
    [
      'other fields, each once',
      {
        fieldsAdded: [{ name: 'owners', newValue: '[]' }],
        fieldsDeleted: [{ name: 'owners', oldValue: '[]' }],
        fieldsUpdated: [{ name: 'displayName' }],
      },
      'Changed Title, Owners',
    ],
    ['nothing it knows', undefined, 'Changed Details'],
  ])('says what changed: %s', (_, changeDescription, expected) => {
    expect(summarizeDetails(t, { changeDescription })).toBe(expected);
  });
});

describe('formatVersionTime', () => {
  const now = DateTime.local(2026, 12, 24, 12, 17);
  const clean = (text: string) => text.replaceAll('\u202f', ' ');

  it.each([
    ['today', '2026-12-24T09:05:00', 'Today, 9:05 AM'],
    ['this year', '2026-12-14T20:59:00', 'Dec 14, 8:59 PM'],
    ['an earlier year', '2025-12-14T20:59:00', 'Dec 14, 2025, 8:59 PM'],
  ])('names the day: %s', (_, time, expected) => {
    expect(
      clean(formatVersionTime(t, DateTime.fromISO(time).toMillis(), now))
    ).toBe(expected);
  });
});
