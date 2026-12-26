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

import { Editor } from '@tiptap/core';
import blockEditorExtensionsClassBase from '../../../../utils/BlockEditorExtensionsClassBase';

const save = (content: string) => {
  const editor = new Editor({
    content,
    extensions: blockEditorExtensionsClassBase.getExtensions(),
  });

  return editor.getHTML();
};

describe('ArticleBlocks', () => {
  it.each([
    '<div data-level="never" data-type="rule">Mask the <strong>date</strong></div>',
    '<div data-type="agents">Cite this article</div>',
    '<div data-type="toggle"><p>Title</p><p>Detail</p></div>',
    '<div data-question="How many?" data-type="query"><pre>SELECT 1\n  FROM t</pre></div>',
    '<div data-kind="metric" data-id="m1" data-type="catalog-item"></div>',
  ])('are saved unchanged by the editor Classic mode uses: %s', (block) => {
    expect(save(block)).toContain(block);
  });

  it('reads a query whose SQL is not in a pre', () => {
    expect(save('<div data-type="query">SELECT 1</div>')).toContain(
      'data-type="query"><pre>SELECT 1</pre></div>'
    );
  });

  it('reads a file whose upload state cannot be understood', () => {
    expect(
      save(
        '<div data-type="file-attachment" data-url="/a.png" data-temp-file="{"></div><p>After</p>'
      )
    ).toMatch(/data-url="\/a\.png".*<p>After<\/p>/);
  });

  it('gives a rule with an unknown level the strictest one', () => {
    expect(
      save('<div data-type="rule" data-level="maybe">Text</div>')
    ).toContain('data-level="must"');
  });
});
