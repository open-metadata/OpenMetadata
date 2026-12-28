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
import { readdirSync, readFileSync } from 'fs';
import { join } from 'path';
import { PipelineType } from '../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { PIPELINE_TYPE_LOCALIZATION } from './Ingestions.constant';

const LOCALE_DIR = join(__dirname, '../locale/languages');
const locales = readdirSync(LOCALE_DIR)
  .filter((file) => file.endsWith('.json'))
  .map((file) => ({
    file,
    labels: JSON.parse(readFileSync(join(LOCALE_DIR, file), 'utf-8'))
      .label as Record<string, string>,
  }));

describe('PIPELINE_TYPE_LOCALIZATION', () => {
  // Callers render t(`label.${PIPELINE_TYPE_LOCALIZATION[type]}`); a gap shows the raw key.
  it('names a label for every pipeline type', () => {
    expect(Object.keys(PIPELINE_TYPE_LOCALIZATION).sort()).toEqual(
      Object.values(PipelineType).sort()
    );
  });

  it.each(locales)('has every label in $file', ({ labels }) => {
    const missing = Object.values(PIPELINE_TYPE_LOCALIZATION).filter(
      (key) => !labels[key]
    );

    expect(missing).toEqual([]);
  });
});
