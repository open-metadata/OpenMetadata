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
import { getSchema, Node } from '@tiptap/core';
import StarterKit from '@tiptap/starter-kit';
import { findCatalogItems } from './catalogBlocks.utils';

const schema = getSchema([
  StarterKit,
  Node.create({
    name: 'catalogItem',
    group: 'block',
    atom: true,
    addAttributes: () => ({
      kind: { default: 'table' },
      id: { default: null },
      assetType: { default: null },
    }),
  }),
]);
const block = (kind: string, id: string | null, assetType?: string) =>
  schema.node('catalogItem', { kind, id, assetType: assetType ?? null });

describe('findCatalogItems', () => {
  it('names each item once, where it first stands', () => {
    const doc = schema.node('doc', null, [
      block('table', 't1', 'dashboard'),
      schema.node('paragraph'),
      block('metric', 'm1'),
      block('table', 't1'),
    ]);

    expect(findCatalogItems(doc)).toEqual([
      { kind: 'table', id: 't1', assetType: 'dashboard', position: 0 },
      { kind: 'metric', id: 'm1', assetType: null, position: 3 },
    ]);
  });

  it('leaves out a block whose item nobody picked', () => {
    expect(
      findCatalogItems(schema.node('doc', null, [block('table', null)]))
    ).toEqual([]);
  });

  it('finds nothing before there is a text', () => {
    expect(findCatalogItems()).toEqual([]);
  });
});
