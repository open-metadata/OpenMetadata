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
  readConfluenceFile,
  readImportedFile,
  readMarkdownFile,
  UnreadableFileError,
} from './importFile.utils';

const exportFromConfluence = (html: string) =>
  [
    'Date: Thu, 24 Dec 2026 10:00:00 +0000 (UTC)',
    'MIME-Version: 1.0',
    'Content-Type: multipart/related; ',
    '\tboundary="----=_Part_1_2.3"',
    '',
    '------=_Part_1_2.3',
    'Content-Type: text/html; charset=UTF-8',
    'Content-Transfer-Encoding: quoted-printable',
    'Content-Location: file:///C:/exported.html',
    '',
    html,
    '------=_Part_1_2.3',
    'Content-Type: image/png',
    '',
    'iVBORw0KGgo=',
    '------=_Part_1_2.3--',
  ].join('\r\n');

describe('readMarkdownFile', () => {
  it.each([
    [
      'its front matter',
      '---\r\ntitle: "Refunds: rules"\r\n---\r\n\r\n# Scope\r\n',
      { title: 'Refunds: rules', text: '\n# Scope\n' },
    ],
    [
      'its first heading, which leaves the text',
      '# Refunds\n\nFive days.',
      { title: 'Refunds', text: '\nFive days.' },
    ],
    [
      'the file, when the text does not start with one',
      'Five days.\n\n# Later',
      { title: 'refund.rules', text: 'Five days.\n\n# Later' },
    ],
  ])('takes the title from %s', (_, source, expected) => {
    expect(readMarkdownFile('refund.rules.md', source)).toMatchObject(expected);
  });
});

describe('readConfluenceFile', () => {
  it('reads the exported page without its title and pictures', () => {
    const page = exportFromConfluence(
      '<html><head><title>Refunds</title></head><body><h1>Refunds</h1>' +
        '<h1>Sc=\r\nope</h1><h2>Caf=C3=A9</h2><p>a =3D b</p><img src=3D"cid"></body></html>'
    );

    expect(readConfluenceFile('Refunds.doc', page)).toEqual({
      title: 'Refunds',
      text: '<h2>Scope</h2><h3>Café</h3><p>a = b</p>',
      format: 'html',
      omittedPictures: 1,
    });
  });

  it('refuses a document of another program', () => {
    expect(() => readConfluenceFile('old.doc', '\u00D0\u00CF binary')).toThrow(
      UnreadableFileError
    );
  });
});

describe('readImportedFile', () => {
  it('refuses a kind of file it does not know', async () => {
    await expect(readImportedFile(new File([''], 'a.pdf'))).rejects.toThrow(
      UnreadableFileError
    );
  });
});
