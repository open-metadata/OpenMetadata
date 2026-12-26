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

import { act, renderHook } from '@testing-library/react';
import { PropsWithChildren } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { Document } from '../../../../generated/entity/docStore/document';
import { Persona } from '../../../../generated/entity/teams/persona';
import {
  selectIsDirty,
  usePersonaCustomizeStore,
} from '../../../../hooks/platform/usePersonaCustomizeStore';
import { getSidebarNavigation } from './personaCustomizeApp.utils';
import { usePersonaSidebarDraft } from './usePersonaSidebarDraft';

jest.mock(
  '../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({ useApplicationsProvider: () => ({ plugins: [] }) })
);

const navItem = (id: string) => ({
  id,
  pageId: id,
  title: id,
  isHidden: false,
});

const layoutDocument = {
  id: 'doc-id',
  data: {
    askCollateSidebar: ['home', 'marketplace.domains', 'explore'].map(navItem),
  },
} as unknown as Document;

const store = () => usePersonaCustomizeStore.getState();

const renderDraft = () =>
  renderHook(() => usePersonaSidebarDraft(), {
    wrapper: ({ children }: PropsWithChildren) => (
      <MemoryRouter>{children}</MemoryRouter>
    ),
  }).result;

const shownIds = () =>
  getSidebarNavigation(store().draftDocument)
    ?.filter(({ isHidden }) => !isHidden)
    .map(({ id }) => id);

describe('usePersonaSidebarDraft', () => {
  beforeEach(() => {
    store().stop();
    store().start({ id: 'p1', name: 'p1' } as Persona, layoutDocument, true);
  });

  it('writes a moved item to the draft, and moving it back leaves no change', () => {
    const result = renderDraft();

    act(() => result.current.move('explore', 'marketplace.domains', 'before'));

    expect(shownIds()?.slice(0, 3)).toEqual([
      'home',
      'explore',
      'marketplace.domains',
    ]);
    expect(selectIsDirty(store())).toBe(true);

    act(() => result.current.move('explore', 'marketplace.domains', 'after'));

    expect(selectIsDirty(store())).toBe(false);
  });

  it('moves an item to the end', () => {
    const result = renderDraft();

    act(() => result.current.moveToEnd('home'));

    const ids = result.current.visibleTree.map(({ key }) => key);

    expect(ids[ids.length - 1]).toBe('home');
    expect(selectIsDirty(store())).toBe(true);
  });
});
