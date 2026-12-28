/*
 *  Copyright 2024 Collate.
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
  readMarkdownFile,
  sanitizeSvg,
  toDocumentHtml,
} from './htmlDocument.utils';

const render = (html: string) => {
  const host = document.createElement('div');
  host.innerHTML = html;

  return host;
};

describe('readMarkdownFile', () => {
  it('reads tables, checklists and code', () => {
    const file = render(
      readMarkdownFile(
        '| Name | Rule |\n| --- | --- |\n| dob | Mask |\n\n- [x] Done\n- [ ] Open\n\n```sql\nselect 1\n```'
      )
    );

    expect(file.querySelector('td')).toHaveTextContent('dob');
    expect(
      [...file.querySelectorAll('input')].map(({ checked }) => checked)
    ).toEqual([true, false]);
    expect(file.querySelector('pre code')).toHaveTextContent('select 1');
  });

  it('keeps the lines at the start of a file as they are written', () => {
    const file = render(
      readMarkdownFile('---\ntitle: Rules\nstatus: approved\n---\n# Rules')
    );

    expect(file.querySelector('pre')).toHaveTextContent('title: Rules');
    expect(file.querySelectorAll('h1, h2, hr')).toHaveLength(1);
  });

  it('does not break a line where the file only wraps it', () => {
    expect(readMarkdownFile('One\ntwo')).not.toContain('<br');
  });

  it('runs nothing from the file', () => {
    const html = readMarkdownFile(
      '<script>alert(1)</script><img src="x" onerror="alert(1)">\n\n[x](javascript:alert(1))'
    );

    expect(html).not.toMatch(/script|onerror/);
  });
});

describe('toDocumentHtml', () => {
  it.each([
    [
      'a link hidden in an entity link',
      '<a title="<#E::a" href="javascript:alert(1)" y=">">go</a>',
    ],
    [
      'a form hidden in an entity link',
      '<form title="<#E::a" action="javascript:alert(1)" y=">"><button>go</button></form>',
    ],
    [
      'a form that posts elsewhere',
      '<form action="https://example.com"><input type="password" name="p"><button>Sign in</button></form>',
    ],
    ['a style sheet', '<p>x</p><style>body{display:none}</style>'],
    [
      'an element laid over the app',
      '<div style="position:fixed" class="tw:fixed tw:inset-0" id="root">x</div>',
    ],
  ])('leaves out %s', (_, html) => {
    const file = render(toDocumentHtml(html));

    expect(
      file.querySelector('form, button, input, style, [style], [class], [id]')
    ).toBeNull();
    expect(file.innerHTML).not.toContain('javascript:');
  });

  it('opens links in a tab of their own', () => {
    const link = render(
      toDocumentHtml('<a href="./other.md">Other</a>')
    ).querySelector('a');

    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
  });

  it.each(['/\\evil.com', '//evil.com', '\\/evil.com', '\\\\evil.com'])(
    'strips protocol-relative or backslash-disguised off-origin href %s',
    (href) => {
      const link = render(
        toDocumentHtml(`<a href="${href}">External</a>`)
      ).querySelector('a');

      expect(link).not.toHaveAttribute('href');
    }
  );

  it('disables checklist checkboxes so previews stay read-only', () => {
    const input = render(
      toDocumentHtml('<input type="checkbox" checked>')
    ).querySelector('input');

    expect(input).toBeDisabled();
  });

  it('blocks same-origin relative and SVG data URI images while allowing safe images with no-referrer', () => {
    const file = render(
      toDocumentHtml(
        '<img src="/api/v1/users"><img src="data:image/svg+xml;base64,PHN2Zz48L3N2Zz4="><img src="https://example.com/a.png">'
      )
    );
    const images = [...file.querySelectorAll('img')];

    expect(images[0]).not.toHaveAttribute('src');
    expect(images[1]).not.toHaveAttribute('src');
    expect(images[2]).toHaveAttribute('src', 'https://example.com/a.png');
    expect(images[2]).toHaveAttribute('referrerpolicy', 'no-referrer');
  });
});

describe('sanitizeSvg', () => {
  it('strips scripts, event handlers, foreignObject and external references', () => {
    const dirty =
      '<svg xmlns="http://www.w3.org/2000/svg" onload="alert(1)"><script>alert(1)</script><foreignObject><body>x</body></foreignObject><image href="https://evil.example/track.png"/><rect width="10" height="10" fill="url(#grad)"/></svg>';
    const clean = sanitizeSvg(dirty);

    expect(clean).not.toMatch(/script|onload|foreignObject|evil\.example/i);
    expect(clean).toContain('rect');
  });
});
