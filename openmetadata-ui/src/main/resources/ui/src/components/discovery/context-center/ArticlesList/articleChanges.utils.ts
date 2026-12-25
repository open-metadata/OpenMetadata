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
import { uniqBy } from 'lodash';
import { EntityType } from '../../../../enums/entity.enum';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';

/** Puts an article into a folder, or at the top level without one. */
export const getMovePatch = (
  { parent }: KnowledgePage,
  folder?: KnowledgePage
): Operation[] => {
  let patch: Operation[] = [];
  if (folder && folder.id !== parent?.id) {
    const { id, fullyQualifiedName } = folder;
    patch = [
      {
        op: 'add',
        path: '/parent',
        value: { id, type: EntityType.KNOWLEDGE_PAGE, fullyQualifiedName },
      },
    ];
  } else if (!folder && parent) {
    patch = [{ op: 'remove', path: '/parent' }];
  }

  return patch;
};

/** Adds tags to the ones an article has. */
export const getTagPatch = (
  article: KnowledgePage,
  added: TagLabel[]
): Operation[] =>
  compare(article, {
    ...article,
    tags: uniqBy([...(article.tags ?? []), ...added], 'tagFQN'),
  });

/** The picked articles without those under another picked one: what happens to that one reaches them. */
export const getTopmostArticles = (articles: KnowledgePage[]) =>
  articles.filter(
    ({ fullyQualifiedName }) =>
      !articles.some((other) =>
        fullyQualifiedName.startsWith(`${other.fullyQualifiedName}.`)
      )
  );
