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

import { render, screen } from '@testing-library/react';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import ProcessMetaForm from './ProcessMetaForm';

jest.mock(
  '../../../common/DomainSelectableList/DomainSelectableList.component',
  () => ({ __esModule: true, default: () => null })
);
jest.mock(
  '../../../common/UserTeamSelectableList/UserTeamSelectableList.component',
  () => ({ UserTeamSelectableList: () => null })
);

describe('ProcessMetaForm', () => {
  it('labels the process categories through the translations, not their enum values', () => {
    render(
      <ProcessMetaForm
        businessProcess={{ name: 'P', id: '1' } as BusinessProcess}
        counts={{ elements: 0, flows: 0, links: 0 } as never}
        flags={{ canEditAll: true, canEditDomains: true, canEditOwners: true }}
        onUpdate={jest.fn()}
      />
    );

    expect(
      Array.from(
        screen.getByTestId('process-category').querySelectorAll('option')
      ).map((option) => [option.value, option.textContent])
    ).toEqual([
      ['', 'label.none'],
      ['Core', 'label.process-category-core'],
      ['Management', 'label.process-category-management'],
      ['Supporting', 'label.process-category-supporting'],
    ]);
  });
});
