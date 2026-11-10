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

export const OM_NS = 'https://open-metadata.org/schema/bpmn';

/** Spec NFR-4: a larger file is refused with a message and never read. */
export const MAX_IMPORT_BYTES = 5 * 1024 * 1024;

export const BPMN_FILE_EXTENSIONS = ['.bpmn', '.xml', '.json'];
export const BPMN_FILE_TYPES = [...BPMN_FILE_EXTENSIONS, 'application/xml'];

export const BPMN_XML_MEDIA_TYPE = 'application/xml';
export const JSON_MEDIA_TYPE = 'application/json';
export const SVG_MEDIA_TYPE = 'image/svg+xml';

export type ImportErrorCode =
  | 'empty'
  | 'tooLarge'
  | 'malformedJson'
  | 'jsonWithoutXml'
  | 'malformedXml'
  | 'notBpmn'
  | 'dtd';

export interface ImportError {
  code: ImportErrorCode;
  detail?: string;
}
