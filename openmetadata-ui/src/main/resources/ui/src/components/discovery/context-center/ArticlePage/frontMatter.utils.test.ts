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
import { writeFrontMatter } from './frontMatter.utils';

const ARTICLE = {
  title: 'Refund rules',
  status: 'approved',
  version: '0.3',
  owner: 'Credit Risk',
  assets: ['marts.fct_refunds'],
};

describe('writeFrontMatter', () => {
  it('starts the Markdown with the facts of the article', () => {
    expect(writeFrontMatter(ARTICLE)).toBe(
      '---\ntitle: Refund rules\nstatus: approved\nversion: 0.3\nowner: Credit Risk\nassets: [marts.fct_refunds]\n---\n\n'
    );
  });

  it('puts a value in quotes that YAML would read as something else', () => {
    const written = writeFrontMatter({
      ...ARTICLE,
      title: 'Refunds: the "new" rules',
      assets: ['a.b', '#c'],
    });

    expect(written).toContain('title: "Refunds: the \\"new\\" rules"');
    expect(written).toContain('assets: [a.b, "#c"]');
  });

  it.each(['No', 'null', 'TRUE', '2024', '1.5'])(
    'keeps the title %s a text',
    (title) => {
      expect(writeFrontMatter({ ...ARTICLE, title })).toContain(
        `title: "${title}"\n`
      );
    }
  );

  it('keeps an asset with a comma in its name one asset', () => {
    expect(
      writeFrontMatter({ ...ARTICLE, assets: ['bi.Sales, EMEA'] })
    ).toContain('assets: ["bi.Sales, EMEA"]');
  });

  it('leaves the owner empty when there is none', () => {
    expect(writeFrontMatter({ ...ARTICLE, owner: '' })).toContain('owner: \n');
  });
});
