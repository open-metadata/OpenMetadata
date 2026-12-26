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

import { act, render, screen } from '@testing-library/react';
import { Document } from '../../../../generated/entity/docStore/document';
import { Persona } from '../../../../generated/entity/teams/persona';
import { PageType } from '../../../../generated/system/ui/page';
import {
  selectIsDirty,
  usePersonaCustomizeStore,
} from '../../../../hooks/platform/usePersonaCustomizeStore';
import { WidgetConfig } from '../../../../interface/customization.interface';
import PersonaHomePage from './PersonaHomePage';

let mockReportLayout: (layout: WidgetConfig[]) => void;

jest.mock(
  '../../../MyData/CustomizableComponents/CustomizeMyData/CustomizeMyData',
  () =>
    ({ onLayoutChange }: { onLayoutChange: typeof mockReportLayout }) => {
      mockReportLayout = onLayoutChange;

      return <div data-testid="home-editor" />;
    }
);

jest.mock(
  '../../../MyData/HomeLandingPage/TopicsSection',
  () =>
    ({ layout }: { layout: WidgetConfig[] }) =>
      <div data-testid="home-preview">{layout.map(({ i }) => i).join()}</div>
);

const widget = (i: string, x: number) => ({ i, x, y: 0, w: 1, h: 3 });
const domains = widget('KnowledgePanel.Domains', 0);
const products = widget('KnowledgePanel.DataProducts', 1);

const document = {
  id: 'doc',
  data: {
    pages: [{ pageType: PageType.LandingPage, layout: [domains, products] }],
  },
} as unknown as Document;

const store = () => usePersonaCustomizeStore.getState();

describe('PersonaHomePage', () => {
  beforeEach(() => {
    store().stop();
    store().start({ id: 'p1', name: 'p1' } as Persona, document, true);
  });

  it('previews the widgets of the draft', () => {
    render(<PersonaHomePage mode="preview" />);

    expect(screen.getByTestId('home-preview')).toHaveTextContent(
      'KnowledgePanel.Domains,KnowledgePanel.DataProducts'
    );
  });

  it('writes a changed layout to the draft and undoes it when put back', () => {
    render(<PersonaHomePage mode="edit" />);

    act(() => mockReportLayout([domains]));

    expect(selectIsDirty(store())).toBe(true);
    expect(store().draftDocument?.data.pages).toEqual([
      expect.objectContaining({ layout: [domains] }),
    ]);

    // The grid also reports heights and flags that the saved layout lacks.
    act(() => mockReportLayout([{ ...domains, static: false }, products]));

    expect(selectIsDirty(store())).toBe(false);
  });

  it('does not take the height the grid reports for an edit', () => {
    render(<PersonaHomePage mode="edit" />);

    act(() => mockReportLayout([{ ...domains, h: 4 }, products]));

    expect(selectIsDirty(store())).toBe(false);
  });

  it("writes a changed widget's settings to the draft", () => {
    render(<PersonaHomePage mode="edit" />);
    const configured = { ...domains, config: { title: 'Tier 1 tables' } };

    act(() => mockReportLayout([configured, products]));

    expect(selectIsDirty(store())).toBe(true);
    expect(store().draftDocument?.data.pages[0].layout).toEqual([
      configured,
      products,
    ]);
  });
});
