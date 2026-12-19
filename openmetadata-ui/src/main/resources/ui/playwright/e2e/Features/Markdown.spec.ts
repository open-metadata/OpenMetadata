/*
 *  Copyright 2025 Collate.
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
import test, { expect } from '@playwright/test';
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { Glossary } from '../../support/glossary/Glossary';
import { createNewPage, redirectToHomePage } from '../../utils/common';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

const glossary = new Glossary();
glossary.data.description = `# Heading 1
## Heading 2

Normal text with **bold** and *italic* and ~~strikethrough~~ and _underline_.

* Bullet point 1
* Bullet point 2
  * Nested bullet point

1. Numbered list
2. Second item

> Blockquote text

\`inline code\`

\`\`\`
code block
multiple lines
\`\`\`

| Table | Header |
|-------|--------|
| Cell 1 | Cell 2 |

[Link](https://example.com)

:smile: emoji`;

// Already-rendered HTML carrying nested lists, with prose that also looks like
// markdown. Descriptions written through the block editor and saved back come
// in this shape. Routing it through the markdown converter makes Showdown hash
// the list markup as inline spans, and its unhash pass gives up after 10
// levels of nesting — leaving `\u00a8C<n>C` placeholders where the list items
// should be.
const htmlGlossary = new Glossary();
htmlGlossary.data.description =
  'Legacy notes: **see wiki**' +
  '<p><strong>Discontinued UEs:</strong></p>' +
  '<ol class="om-list-decimal">' +
  '<li class="om-leading-normal"><p>High Definition Media UEs</p>' +
  '<ul class="om-list-disc">' +
  '<li class="om-leading-normal"><p>HD: Capable</p></li>' +
  '<li class="om-leading-normal"><p>HD: Display Capable</p></li>' +
  '<li class="om-leading-normal"><p>HD: Receivable</p></li>' +
  '</ul></li>' +
  '<li class="om-leading-normal"><p>VCR and Analog UEs</p>' +
  '<ul class="om-list-disc">' +
  '<li class="om-leading-normal"><p>AnalogCableOnlyWithPay</p></li>' +
  '<li class="om-leading-normal"><p>PresVCRYes</p></li>' +
  '</ul></li>' +
  '<li class="om-leading-normal"><p>Cable UE</p>' +
  '<ul class="om-list-disc">' +
  '<li class="om-leading-normal"><p>CableNotADS</p></li>' +
  '<li class="om-leading-normal"><p>CableAndADS</p></li>' +
  '</ul></li>' +
  '</ol>';

// The placeholder Showdown leaves behind when it cannot finish unhashing.
const SHOWDOWN_SPAN_PLACEHOLDER = /\u00a8C\d+C/;

test.describe('Markdown', PLAYWRIGHT_BASIC_TEST_TAG_OBJ, () => {
  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await glossary.create(apiContext);
    await htmlGlossary.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await glossary.delete(apiContext);
    await htmlGlossary.delete(apiContext);
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
    await glossary.visitPage(page);
  });

  test(
    'should render markdown',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryDescriptionMarkdown.browser.test.tsx'
    ),
    async ({ page }) => {
      // Verify various markdown elements are rendered correctly
      const container = page.getByTestId('asset-description-container');

      await expect(container.locator('h1')).toHaveText('Heading 1');
      await expect(container.locator('h2')).toHaveText('Heading 2');
      await expect(container.locator('strong')).toHaveText('bold');
      await expect(container.locator('em')).toHaveText('italic');
      await expect(container.locator('s')).toHaveText('strikethrough');
      await expect(
        container.locator('a[href="https://example.com"]')
      ).toHaveText('Link');
      await expect(container.locator('table')).toBeVisible();
      await expect(container.locator('ol > li')).toHaveCount(2);
      await expect(container.locator('ul > li')).toHaveCount(3);
      await expect(
        container
          .getByTestId('read-more-button')
          .or(container.getByTestId('read-less-button'))
      ).toHaveCount(0);
    }
  );

  test(
    'should render nested lists in an HTML description',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryDescriptionMarkdown.browser.test.tsx'
    ),
    async ({ page }) => {
      await htmlGlossary.visitPage(page);

      const container = page.getByTestId('asset-description-container');

      // Count the items first: the assertion retries until the description has
      // rendered, so the text assertions below cannot pass against an empty
      // container. Both read the DOM rather than the layout, which keeps them
      // independent of whether the preview is clamped — no Read More click, and
      // so no race against the button's own asynchronous overflow measurement.
      await expect(container.locator('ol > li')).toHaveCount(3);
      await expect(container.locator('ul > li')).toHaveCount(7);

      // Every list item must carry its own text. Before the fix only the first
      // ~11 hashed spans were restored and the rest rendered as `¨C45C`.
      await expect(container).not.toContainText(SHOWDOWN_SPAN_PLACEHOLDER);

      await expect(container).toContainText('VCR and Analog UEs');
      await expect(container).toContainText('AnalogCableOnlyWithPay');
      await expect(container).toContainText('Cable UE');
      await expect(container).toContainText('CableAndADS');
    }
  );
});
