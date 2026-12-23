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
import { cloneDeep } from 'lodash';
import { Document } from '../../../../generated/entity/docStore/document';
import { Persona } from '../../../../generated/entity/teams/persona';
import { Page, PageType } from '../../../../generated/system/ui/page';
import {
  selectIsDirty,
  usePersonaCustomizeStore,
} from '../../../../hooks/platform/usePersonaCustomizeStore';
import { useCustomizeStore } from '../../../../pages/CustomizablePage/CustomizeStore';
import { getDefaultTabs } from '../../../../utils/CustomizePage/CustomizePageDispatchUtils';
import PersonaPageEditor from './PersonaPageEditor';

jest.mock(
  '../../../discovery/personal-space/Profile/tabs/personas/customize/MarketplaceEditor',
  () => ({
    __esModule: true,
    default: ({ isReadOnly }: { isReadOnly: boolean }) => (
      <div data-testid="marketplace-editor">{`readOnly:${isReadOnly}`}</div>
    ),
  })
);

jest.mock(
  '../../../../pages/CustomizeDetailsPage/CustomizeDetailsPage',
  () => ({
    CustomizeDetailsPage: ({ embeddedMode }: { embeddedMode: string }) => (
      <div data-testid="details-editor">{embeddedMode}</div>
    ),
  })
);

jest.mock(
  '../../../MyData/CustomizableComponents/CustomiseGlossaryTermDetailPage/CustomiseGlossaryTermDetailPage',
  () => ({
    __esModule: true,
    default: ({ isGlossary }: { isGlossary: boolean }) => (
      <div data-testid="glossary-editor">{`glossary:${isGlossary}`}</div>
    ),
  })
);

const document = {
  id: 'doc',
  data: { pages: [] },
} as unknown as Document;

const store = () => usePersonaCustomizeStore.getState();
const flush = () => act(async () => undefined);

describe('PersonaPageEditor', () => {
  beforeEach(() => {
    store().stop();
    store().start({ id: 'p1', name: 'p1' } as Persona, document, true);
    useCustomizeStore.getState().reset();
  });

  it.each([
    [PageType.Domain, 'details-editor', 'edit'],
    [PageType.Glossary, 'glossary-editor', 'glossary:true'],
    [PageType.GlossaryTerm, 'glossary-editor', 'glossary:false'],
    [PageType.DataMarketplace, 'marketplace-editor', 'readOnly:false'],
  ])('opens the existing editor of %s', async (pageType, testId, text) => {
    render(<PersonaPageEditor mode="edit" pageType={pageType} />);

    expect(await screen.findByTestId(testId)).toHaveTextContent(text);
    expect(useCustomizeStore.getState().currentPageType).toBe(pageType);
  });

  it('copies edits into the draft, but not the report the grid makes on mount', async () => {
    render(<PersonaPageEditor mode="edit" pageType={PageType.Domain} />);
    await flush();
    const tabs = cloneDeep(getDefaultTabs(PageType.Domain));
    const report = (page: Partial<Page>) =>
      act(() =>
        useCustomizeStore
          .getState()
          .updateCurrentPage({ pageType: PageType.Domain, ...page } as Page)
      );

    report({ tabs });

    expect(selectIsDirty(store())).toBe(false);

    report({ tabs: tabs.slice(1) });

    expect(selectIsDirty(store())).toBe(true);
    expect(store().draftDocument?.data.pages).toHaveLength(1);

    report({ tabs });

    expect(selectIsDirty(store())).toBe(false);
  });

  it('never writes to the draft in preview, and clears the store it borrowed', async () => {
    const { unmount } = render(
      <PersonaPageEditor mode="preview" pageType={PageType.Domain} />
    );
    await flush();
    act(() =>
      useCustomizeStore
        .getState()
        .updateCurrentPage({ pageType: PageType.Domain, tabs: [] } as never)
    );

    expect(selectIsDirty(store())).toBe(false);

    unmount();

    expect(useCustomizeStore.getState().currentPageType).toBeNull();
  });
});
