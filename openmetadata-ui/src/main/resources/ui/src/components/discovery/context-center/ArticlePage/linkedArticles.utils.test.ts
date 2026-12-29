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
import { getLinkedArticles } from './linkedArticles.utils';

const link = (href: string) => `<p><a href="${href}">words</a></p>`;
const ARTICLES = '/context-center/articles/';

describe('getLinkedArticles', () => {
  it('lists each article once, in the order the text mentions them', () => {
    const text = [
      link(`${ARTICLES}Policies.%22PII%20rules%22`),
      link(`${globalThis.location.origin}${ARTICLES}Refunds?x=1#top`),
      link(`${ARTICLES}Refunds`),
    ].join('');

    expect(getLinkedArticles(text, 'Own')).toEqual([
      'Policies."PII rules"',
      'Refunds',
    ]);
  });

  it.each([
    ['another site', `https://example.com${ARTICLES}Refunds`],
    ['another page of the product', '/table/orders'],
    ['the article itself', `${ARTICLES}Own`],
    ['the list of articles', ARTICLES],
    ['something that is no address', 'http://['],
    ['a badly encoded name', `${ARTICLES}%zz`],
  ])('leaves out %s', (_, href) => {
    expect(getLinkedArticles(link(href), 'Own')).toEqual([]);
  });
});
