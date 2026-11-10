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

const DECLARED_ENCODING = /encoding\s*=\s*["']([A-Za-z0-9._:-]+)["']/i;

const declaredEncoding = (bytes: Uint8Array): string => {
  if (bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return 'utf-8';
  }
  if (bytes[0] === 0xff && bytes[1] === 0xfe) {
    return 'utf-16le';
  }
  if (bytes[0] === 0xfe && bytes[1] === 0xff) {
    return 'utf-16be';
  }
  const head = new TextDecoder('latin1').decode(bytes.subarray(0, 200));

  return DECLARED_ENCODING.exec(head)?.[1] ?? 'utf-8';
};

/** Decodes an XML document by the encoding its declaration names; an unknown label reads as UTF-8. */
export const decodeBpmnBytes = (bytes: Uint8Array): string => {
  try {
    return new TextDecoder(declaredEncoding(bytes)).decode(bytes);
  } catch {
    return new TextDecoder('utf-8').decode(bytes);
  }
};
