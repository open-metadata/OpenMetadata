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

import { ComponentType } from 'react';

export type ArticleFormat = 'html' | 'markdown';

/** The text an article starts with, before it is read as blocks. */
export interface ArticleSource {
  title?: string;
  text: string;
  format: ArticleFormat;
  /** Pictures of the original that the text does not have. */
  omittedPictures?: number;
}

export interface ArticleTemplate {
  id: string;
  icon: ComponentType<{ size?: number }>;
  label: string;
  description: string;
  /** Names the Markdown the article starts with; a blank article has none. */
  content?: string;
}

export interface ImportOrigin {
  id: string;
  /** Names of products are the same in every language. */
  name: string;
  /** Says how to get a file out of the product; without it the file is chosen at once. */
  steps?: string;
  accept: string;
}
