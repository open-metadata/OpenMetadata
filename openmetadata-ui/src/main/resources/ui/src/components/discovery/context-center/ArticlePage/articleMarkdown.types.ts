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

import { CatalogKind } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.types';

/** What ties the items an article shows, which it stores by id, to the names Markdown uses. */
export interface CatalogName {
  kind: CatalogKind;
  id: string;
  fqn: string;
}

export type CatalogReference = Omit<CatalogName, 'id'>;

export type MarkdownProblem = 'not-closed' | 'not-in-catalog' | 'unknown-block';

export interface MarkdownError {
  /** Counted from 1. */
  line: number;
  problem: MarkdownProblem;
  name: string;
}
