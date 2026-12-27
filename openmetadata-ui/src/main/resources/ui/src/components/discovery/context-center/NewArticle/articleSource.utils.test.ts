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

import { TFunction } from 'i18next';
import { toArticleContent } from './articleSource.utils';

const t = ((key: string) => key) as TFunction;

describe('toArticleContent', () => {
  it('leaves out pictures that were beside the file, and counts them', async () => {
    const { content, omittedPictures } = await toArticleContent(t, {
      format: 'markdown',
      text: [
        'Before.',
        '![Flow](images/flow.png)',
        '![Plan](../plan.png)',
        '![Logo](https://x.y/logo.png)',
        '![Own](/api/v1/attachments/1)',
        '- ![Only](only.png)',
        '```\n![Code](code.png)\n```',
      ].join('\n\n'),
    });

    expect(omittedPictures).toBe(3);
    expect(content).not.toMatch(/flow\.png|plan\.png|only\.png/);
    expect(content).toContain('data-url="https://x.y/logo.png"');
    expect(content).toContain('data-url="/api/v1/attachments/1"');
    expect(content).toContain('![Code](code.png)');
  });

  it('adds them to the pictures the import already left out', async () => {
    await expect(
      toArticleContent(t, {
        format: 'html',
        text: '<p>Five days.</p>',
        omittedPictures: 2,
      })
    ).resolves.toMatchObject({ omittedPictures: 2 });
  });
});
