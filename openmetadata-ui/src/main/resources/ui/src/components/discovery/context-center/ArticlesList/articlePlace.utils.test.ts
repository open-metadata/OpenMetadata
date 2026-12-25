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
import {
  KnowledgePage,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import {
  getAllAncestorFqns,
  getArticleCrumbs,
  getArticlePlace,
} from './articlePlace.utils';

const makePage = (
  fullyQualifiedName: string,
  pageType = PageType.ARTICLE,
  parent?: KnowledgePage['parent']
) =>
  ({
    displayName: fullyQualifiedName.split('.').at(-1),
    fullyQualifiedName,
    pageType,
    parent,
  } as KnowledgePage);

const policies = makePage('Policies', PageType.FOLDER);
const country = makePage('Policies.Country', PageType.FOLDER);
const guide = makePage('Policies.Country.Guide');
const chapter = makePage('Policies.Country.Guide.Chapter');
const pages = new Map(
  [policies, country, guide].map((page) => [page.fullyQualifiedName, page])
);

describe('getAllAncestorFqns', () => {
  it('names each page above the articles once', () => {
    expect(getAllAncestorFqns([guide, chapter])).toEqual([
      'Policies',
      'Policies.Country',
      'Policies.Country.Guide',
    ]);
  });
});

describe('getArticlePlace', () => {
  it('tells the folders from the article it is under', () => {
    expect(getArticlePlace(chapter, pages)).toEqual({
      folders: [
        { fqn: 'Policies', name: 'Policies' },
        { fqn: 'Policies.Country', name: 'Country' },
      ],
      parentName: 'Guide',
    });
  });

  it('is nowhere for an article at the top', () => {
    expect(getArticlePlace(makePage('Loose'))).toEqual({ folders: [] });
  });

  it('is unknown until the pages above are read', () => {
    expect(getArticlePlace(guide)).toBeUndefined();
  });

  it('falls back to the name the article has for a parent that is not found', () => {
    const fresh = makePage('New.Note', PageType.ARTICLE, {
      id: 'n1',
      type: 'page',
      displayName: 'New folder',
    });

    expect(getArticlePlace(fresh, new Map())?.folders).toEqual([
      { fqn: 'New', name: 'New folder' },
    ]);
  });
});

describe('getArticleCrumbs', () => {
  it('leads from the top to the page, leaving out what cannot be read', () => {
    expect(
      getArticleCrumbs(guide, new Map([['Policies.Country', country]]))
    ).toEqual([{ fqn: 'Policies.Country', name: 'Country' }]);
    expect(getArticleCrumbs()).toEqual([]);
  });
});
