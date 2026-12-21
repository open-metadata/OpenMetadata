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
/**
 * playwright/e2e/Features/Markdown.spec.ts: a glossary's description renders
 * markdown as formatted text, and an already-rendered HTML description with
 * nested lists keeps every item's text.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { Glossary } from '../../../generated/entity/data/glossary';
import { servePickers } from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage, waitForTerms } from './glossaryPage';

const MARKDOWN = `# Heading 1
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

// Rendered HTML with nested lists, as the block editor saves it, after prose
// that also looks like markdown. Through the markdown converter, Showdown
// hashes the list markup as inline spans and gives up unhashing after 10
// levels, leaving `¨C<n>C` placeholders where list items should be.
const NESTED_HTML =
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

const SHOWDOWN_SPAN_PLACEHOLDER = /¨C\d+C/;

/** Opens the glossary page for a glossary holding `description`. */
const openGlossary = async (description: string) => {
  const glossary: Glossary = {
    ...glossaryOf('PW_Markdown_Glossary', 301),
    description,
  };
  servePickers();
  worker.use(
    http.get('/api/v1/system/settings/glossarySettings', () =>
      HttpResponse.json({ config_type: 'glossarySettings', config_value: {} })
    )
  );
  serveGlossaryPage([{ glossary, terms: [{ name: 'PW_Markdown_Term' }] }]);
  const server = serveEntity('glossaries', glossary);
  await renderApp(`/glossary/${glossary.fullyQualifiedName}`);
  await waitForTerms('PW_Markdown_Term');

  return server;
};

const container = () => page.getByTestId('asset-description-container');
const count = (selector: string) =>
  container().getByCSS(selector).elements().length;

describe('Glossary description markdown', suiteTimeout(90_000), () => {
  test('markdown renders as headings, emphasis, lists, a table and a link', async () => {
    const server = await openGlossary(MARKDOWN);

    await expect
      .element(container().getByCSS('h1'))
      .toHaveTextContent('Heading 1');
    await expect
      .element(container().getByCSS('h2'))
      .toHaveTextContent('Heading 2');
    await expect
      .element(container().getByCSS('strong'))
      .toHaveTextContent('bold');
    await expect
      .element(container().getByCSS('em'))
      .toHaveTextContent('italic');
    await expect
      .element(container().getByCSS('s'))
      .toHaveTextContent('strikethrough');
    await expect
      .element(container().getByCSS('a[href="https://example.com"]'))
      .toHaveTextContent('Link');
    await expect.element(container().getByCSS('table')).toBeVisible();
    expect(count('ol > li')).toBe(2);
    expect(count('ul > li')).toBe(3);
    // Short enough to show in full, with no Read More toggle.
    expect(
      container().getByTestId('read-more-button').query() ??
        container().getByTestId('read-less-button').query()
    ).toBeNull();
    // Rendering is read-only: nothing is written back.
    expect(server.patches).toHaveLength(0);
  });

  test('nested lists in an HTML description keep every item', async () => {
    const server = await openGlossary(NESTED_HTML);

    await expect.poll(() => count('ol > li')).toBe(3);
    expect(count('ul > li')).toBe(7);

    const text = container().element().textContent ?? '';

    expect(text).not.toMatch(SHOWDOWN_SPAN_PLACEHOLDER);

    for (const item of [
      'VCR and Analog UEs',
      'AnalogCableOnlyWithPay',
      'Cable UE',
      'CableAndADS',
    ]) {
      expect(text).toContain(item);
    }

    expect(server.patches).toHaveLength(0);
  });
});
