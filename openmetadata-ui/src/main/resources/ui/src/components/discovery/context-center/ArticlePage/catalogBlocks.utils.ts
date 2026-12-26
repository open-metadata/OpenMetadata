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
import { Node } from '@tiptap/pm/model';
import { CatalogItemKey } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.types';

export interface CatalogBlock extends CatalogItemKey {
  /** Where the first block that shows the item stands. */
  position: number;
}

/** The catalog items a text shows, each once. A block whose item nobody picked shows none. */
export const findCatalogItems = (doc?: Node): CatalogBlock[] => {
  const items = new Map<string, CatalogBlock>();
  doc?.descendants(({ type, attrs }, position) => {
    const key = `${attrs.kind} ${attrs.id}`;
    if (type.name === 'catalogItem' && attrs.id && !items.has(key)) {
      const { kind, id, assetType } = attrs;
      items.set(key, { kind, id, assetType, position });
    }
  });

  return [...items.values()];
};
