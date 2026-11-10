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
import { readFileSync } from 'fs';
import { join } from 'path';
import { parseImport } from './bpmnImport.utils';

const read = (file: string) =>
  readFileSync(join(__dirname, 'templates', file), 'utf8');

describe('shipped templates', () => {
  it.each([
    ['blank.bpmn', 1],
    ['order-to-cash.bpmn', 17],
    ['procure-to-pay.bpmn', 11],
    ['employee-onboarding.bpmn', 13],
  ])('%s imports with its own layout and %d elements', (file, elements) => {
    const result = parseImport(read(file));

    expect(result.ok && result.process.summary).toMatchObject({
      elements,
      hasLayout: true,
      keptElements: 0,
    });
  });
});
