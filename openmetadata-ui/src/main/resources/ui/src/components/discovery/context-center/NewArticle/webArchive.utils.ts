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

const HTML_PART = /^content-type:\s*text\/html/im;
const QUOTED_PRINTABLE = /^content-transfer-encoding:\s*quoted-printable/im;
const BOUNDARY = /boundary="?([^"\n;]+)"?/i;

const decodeQuotedPrintable = (text: string) =>
  text
    .replace(/=\n/g, '')
    .replace(/(?:=[\dA-F]{2})+/gi, (codes) =>
      new TextDecoder().decode(
        Uint8Array.from(codes.slice(1).split('='), (code) =>
          Number.parseInt(code, 16)
        )
      )
    );

/**
 * The page in a web archive (MIME HTML), which is what Confluence saves as a Word document.
 * Unset for any other file, such as a document of an old Word.
 */
export const readWebArchive = (file: string): string | undefined => {
  const archive = file.replace(/\r\n?/g, '\n');
  const boundary = BOUNDARY.exec(archive)?.[1];
  const parts = boundary ? archive.split(`--${boundary}`) : [archive];

  return parts
    .map((part) => {
      const text = part.trimStart();
      const end = text.indexOf('\n\n');

      return { headers: text.slice(0, end), body: text.slice(end + 2) };
    })
    .filter(({ headers }) => HTML_PART.test(headers))
    .map(({ headers, body }) =>
      QUOTED_PRINTABLE.test(headers) ? decodeQuotedPrintable(body) : body
    )[0];
};
