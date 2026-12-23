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
import searchClassBase from '../../../../utils/SearchClassBase';
import { CSV_JOB_TYPE_LABEL_KEYS } from './CsvJobsTray.constants';

describe('CSV_JOB_TYPE_LABEL_KEYS', () => {
  // An Explore export's job carries the tab's search index as its entity type.
  it('labels an export from every Explore tab', () => {
    const unlabelled = Object.keys(searchClassBase.getTabsInfo()).filter(
      (index) => !CSV_JOB_TYPE_LABEL_KEYS[index]
    );

    expect(unlabelled).toEqual([]);
  });
});
