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
import { GlossaryTermDetailPageWidgetKeys } from '../../enums/CustomizeDetailPage.enum';
import { getGlossaryTermWidgetFromKey } from './GlossaryTermWidgetUtils';

jest.mock(
  '../../components/Glossary/GlossaryTermTab/GlossaryTermTab.component',
  () => ({
    __esModule: true,
    default: ({ isGlossary }: { isGlossary: boolean }) => (
      <div>{`GlossaryTermTab isGlossary=${isGlossary}`}</div>
    ),
  })
);

jest.mock('../../components/DataAssets/CommonWidgets/CommonWidgets', () => ({
  CommonWidgets: () => <div>CommonWidgets</div>,
}));

describe('getGlossaryTermWidgetFromKey', () => {
  it('renders the child-terms table for a saved Terms widget', async () => {
    render(
      getGlossaryTermWidgetFromKey({
        i: `${GlossaryTermDetailPageWidgetKeys.TERMS_TABLE}-1`,
        x: 0,
        y: 0,
        w: 6,
        h: 4,
      })
    );

    expect(
      await screen.findByText('GlossaryTermTab isGlossary=false')
    ).toBeInTheDocument();
    expect(screen.queryByText('CommonWidgets')).not.toBeInTheDocument();
  });
});
