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

/** Text YAML reads as it is, in a list too; not a number, or a word such as `no` or `null`. */
const PLAIN =
  /^(?!(?:true|false|yes|no|on|off|y|n|null)$)[a-z_(][\w ()./&'-]*$/i;

/** Puts a value in quotes where YAML would otherwise read it as something else. */
const toValue = (value: string) =>
  PLAIN.test(value) ? value : JSON.stringify(value);

export interface FrontMatter {
  title: string;
  status: string;
  version: string;
  owner: string;
  assets: string[];
}

/** What an article's Markdown starts with. */
export const writeFrontMatter = ({
  title,
  status,
  version,
  owner,
  assets,
}: FrontMatter) =>
  [
    '---',
    `title: ${toValue(title)}`,
    `status: ${status}`,
    `version: ${version}`,
    `owner: ${owner && toValue(owner)}`,
    `assets: [${assets.map(toValue).join(', ')}]`,
    '---',
    '',
    '',
  ].join('\n');
