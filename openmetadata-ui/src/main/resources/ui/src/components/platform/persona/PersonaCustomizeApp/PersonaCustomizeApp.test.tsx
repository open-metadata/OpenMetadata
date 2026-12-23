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

import { act, fireEvent, screen, within } from '@testing-library/react';
import { applyPatch, Operation } from 'fast-json-patch';
import { cloneDeep } from 'lodash';
import { BrowserRouter } from 'react-router-dom';
import { Document } from '../../../../generated/entity/docStore/document';
import { Persona } from '../../../../generated/entity/teams/persona';
import { PageType } from '../../../../generated/system/ui/page';
import { usePersonaCustomizeStore } from '../../../../hooks/platform/usePersonaCustomizeStore';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { usePersonalSpaceStore } from '../../../../hooks/usePersonalSpaceStore';
import { resetSettingsHashForTests } from '../../../../hooks/useSettingsHash';
import {
  createDocument,
  getDocumentByFQN,
  updateDocument,
} from '../../../../rest/DocStoreAPI';
import { getPersonaByName } from '../../../../rest/PersonaAPI';
import {
  renderWithQueryClient,
  runQueryNotificationsSynchronously,
} from '../../../../test/unit/test-utils';
import { updatePersonaDocumentPage } from '../../../../utils/CustomizePage/PersonaPage.utils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import PersonaCustomizeApp from './PersonaCustomizeApp';
import PersonaCustomizeSidebar from './PersonaCustomizeSidebar';

jest.mock('../../../../rest/PersonaAPI', () => ({
  getPersonaByName: jest.fn(),
}));

jest.mock('../../../../rest/DocStoreAPI', () => ({
  createDocument: jest.fn(),
  getDocumentByFQN: jest.fn(),
  updateDocument: jest.fn(),
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock(
  '../../../../hooks/useEntityPermissions/useEntityPermissions',
  () => ({ useEntityPermissions: jest.fn() })
);

jest.mock(
  '../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({ useApplicationsProvider: () => ({ plugins: [] }) })
);

jest.mock('../../ai-shell/Sidebar/SidebarBrand', () => () => null);
jest.mock('../../ai-shell/Sidebar/SidebarSearchButton', () => () => null);
jest.mock('../../ai-shell/Sidebar/UserProfileCard', () => () => null);

const mockEditPage = (pageType: string) =>
  usePersonaCustomizeStore.getState().updateDraft((draft) =>
    updatePersonaDocumentPage(draft, pageType, {
      pageType: pageType as PageType,
      tabs: [],
    } as never)
  );

// The page editors have their own tests; here they only stand for an edit.
jest.mock('./PersonaHomePage', () => ({ mode }: { mode: string }) => (
  <div data-testid="home-page">{mode}</div>
));

jest.mock(
  './PersonaPageEditor',
  () =>
    ({ mode, pageType }: { mode: string; pageType: string }) =>
      (
        <button
          data-testid="page-editor"
          onClick={() => mockEditPage(pageType)}>
          {`${pageType} ${mode}`}
        </button>
      )
);

// A custom persona: the mode must not depend on it being a prebuilt one.
const persona = {
  id: 'p1',
  name: 'steward',
  fullyQualifiedName: 'steward',
} as Persona;

const HIDDEN_KEYS = [
  'chat',
  'explore',
  'lineage',
  'entity',
  'connections',
  'observability',
  'govern',
  'context-center',
  'marketplace',
  'ai-registry',
];

const navItem = (id: string, isHidden = false) => ({
  id,
  pageId: id,
  title: id,
  isHidden,
});

const layoutDocument = {
  id: 'doc-id',
  name: 'steward-steward',
  fullyQualifiedName: 'persona.steward',
  entityType: 'Page',
  data: {
    askCollateSidebar: [
      navItem('home'),
      navItem('marketplace.domains'),
      navItem('marketplace.data-products'),
      ...HIDDEN_KEYS.map((key) => navItem(key, true)),
    ],
    navigation: null,
    pages: [],
  },
} as unknown as Document;

const NOT_FOUND = { response: { status: 404 } };

const flush = () => act(async () => undefined);

const renderApp = async (path: string) => {
  window.history.replaceState(null, '', `/#personas/steward/app/${path}`);
  renderWithQueryClient(
    <BrowserRouter>
      <PersonaCustomizeSidebar />
      <PersonaCustomizeApp />
    </BrowserRouter>
  );
  await flush();
};

const navKeys = () =>
  screen
    .getAllByTestId(/^(persona-nav-item|sidebar-drag)-/)
    .map((item) =>
      item.dataset.testid?.replace(/^(persona-nav-item|sidebar-drag)-/, '')
    );

const mockPermission = (canEditAll: boolean) =>
  (useEntityPermissions as jest.Mock).mockReturnValue({
    canEditAll,
    isLoading: false,
  });

describe('PersonaCustomizeApp', () => {
  runQueryNotificationsSynchronously();

  beforeEach(() => {
    jest.clearAllMocks();
    usePersonaCustomizeStore.getState().stop();
    mockPermission(true);
    (getPersonaByName as jest.Mock).mockResolvedValue(persona);
    (getDocumentByFQN as jest.Mock).mockImplementation((fqn: string) =>
      fqn === 'persona.steward'
        ? Promise.resolve(cloneDeep(layoutDocument))
        : Promise.reject(NOT_FOUND)
    );
    (updateDocument as jest.Mock).mockImplementation(() =>
      Promise.resolve(
        cloneDeep(usePersonaCustomizeStore.getState().draftDocument)
      )
    );
  });

  afterEach(() => {
    window.history.replaceState(null, '', '/');
    resetSettingsHashForTests();
  });

  it('shows members the sidebar of the persona and its Home in preview', async () => {
    await renderApp('preview/home');

    expect(navKeys()).toEqual([
      'home',
      'marketplace.domains',
      'marketplace.data-products',
    ]);
    expect(screen.getByTestId('home-page')).toHaveTextContent('preview');
    expect(screen.queryByTestId('add-to-sidebar')).toBeNull();
  });

  it('goes from the listing to the details page and back, in either mode', async () => {
    await renderApp('preview/home');
    fireEvent.click(screen.getByTestId('persona-nav-item-marketplace.domains'));
    fireEvent.click(
      within(screen.getByTestId('preview-listing-table')).getAllByRole(
        'rowheader'
      )[0]
    );
    await flush();

    expect(screen.getByTestId('page-editor')).toHaveTextContent(
      'Domain preview'
    );
    expect(window.location.hash).toBe(
      '#personas/steward/app/preview/marketplace.domains/Domain'
    );

    fireEvent.click(screen.getByTestId('mode-edit'));
    await flush();

    expect(screen.getByTestId('page-editor')).toHaveTextContent('Domain edit');

    fireEvent.click(screen.getByTestId('persona-customize-back'));
    await flush();

    expect(screen.getByTestId('preview-listing-page')).toBeInTheDocument();
  });

  it('ignores a details page the open listing does not lead to', async () => {
    await renderApp('edit/marketplace.domains/Table');

    expect(screen.getByTestId('preview-listing-page')).toBeInTheDocument();
  });

  it('says when a page is not part of the preview', async () => {
    await renderApp('preview/connections');

    expect(screen.getByTestId('page-not-in-preview')).toBeInTheDocument();
  });

  it('saves sidebar and page edits in one write', async () => {
    await renderApp('edit/marketplace.domains/Domain');

    expect(screen.getByTestId('persona-customize-save')).toBeDisabled();

    fireEvent.click(screen.getByTestId('page-editor'));
    fireEvent.click(
      screen.getByTestId('sidebar-remove-marketplace.data-products')
    );

    expect(navKeys()).toEqual(['home', 'marketplace.domains']);
    expect(updateDocument).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('persona-customize-save'));
    await flush();

    expect(updateDocument).toHaveBeenCalledTimes(1);

    const [id, patch] = (updateDocument as jest.Mock).mock.calls[0];

    expect(id).toBe('doc-id');
    expect(JSON.stringify(patch)).toContain('"pageType":"Domain"');
    expect(JSON.stringify(patch)).toContain('/data/askCollateSidebar');
    expect(screen.queryByTestId('unsaved-changes-badge')).toBeNull();
  });

  it('keeps an edit made while saving, and saves it next', async () => {
    let finishSave: () => void = () => undefined;
    (updateDocument as jest.Mock).mockImplementationOnce(() => {
      const sent = cloneDeep(usePersonaCustomizeStore.getState().draftDocument);

      return new Promise((resolve) => {
        finishSave = () => resolve(sent);
      });
    });
    await renderApp('edit/marketplace.domains/Domain');
    fireEvent.click(screen.getByTestId('page-editor'));
    fireEvent.click(screen.getByTestId('persona-customize-save'));
    await flush();
    fireEvent.click(
      screen.getByTestId('sidebar-remove-marketplace.data-products')
    );
    finishSave();
    await flush();

    expect(navKeys()).toEqual(['home', 'marketplace.domains']);
    expect(screen.getByTestId('unsaved-changes-badge')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('persona-customize-save'));
    await flush();

    const patch = JSON.stringify(
      (updateDocument as jest.Mock).mock.calls[1][1]
    );

    expect(patch).toContain('/data/askCollateSidebar');
    expect(patch).not.toContain('"pageType"');
  });

  it('saves on top of what someone else saved meanwhile', async () => {
    const pageOf = (pageType: PageType) => ({ pageType, tabs: [] });
    await renderApp('edit/marketplace.domains/Domain');

    // Another admin moves the last items to the front and adds a page.
    let stored = cloneDeep(layoutDocument);
    stored.data.askCollateSidebar.reverse();
    // The null is what older versions could store; the patch counts it too.
    stored.data.pages = [null, pageOf(PageType.Metric)];
    (getDocumentByFQN as jest.Mock).mockImplementation(async () =>
      cloneDeep(stored)
    );
    (updateDocument as jest.Mock).mockImplementation(
      async (_, patch: Operation[]) => {
        stored = applyPatch(cloneDeep(stored), patch).newDocument;

        return cloneDeep(stored);
      }
    );

    const { revision } = usePersonaCustomizeStore.getState();
    fireEvent.click(screen.getByTestId('page-editor'));
    fireEvent.click(screen.getByTestId('persona-customize-save'));
    await flush();

    // The open editors reload what the other admin saved.
    expect(usePersonaCustomizeStore.getState().revision).toBe(revision + 1);
    expect(stored.data.pages).toEqual([
      pageOf(PageType.Metric),
      pageOf(PageType.Domain),
    ]);
    expect(stored.data.askCollateSidebar).toEqual(
      cloneDeep(layoutDocument).data.askCollateSidebar.reverse()
    );
    expect(navKeys()).toEqual([
      'marketplace.data-products',
      'marketplace.domains',
      'home',
    ]);

    // The first admin puts it back; removing an item must remove that same one.
    stored.data.askCollateSidebar.reverse();
    fireEvent.click(
      screen.getByTestId('sidebar-remove-marketplace.data-products')
    );
    fireEvent.click(screen.getByTestId('persona-customize-save'));
    await flush();

    // Both changed the sidebar, so the last save wins, as that admin saw it.
    expect(
      stored.data.askCollateSidebar
        .filter(({ isHidden }: { isHidden: boolean }) => !isHidden)
        .map(({ id }: { id: string }) => id)
    ).toEqual(['marketplace.domains', 'home', 'more']);
    expect(screen.queryByTestId('unsaved-changes-badge')).toBeNull();
  });

  it('keeps the changes when saving fails', async () => {
    (updateDocument as jest.Mock).mockRejectedValue(new Error('failed'));
    await renderApp('edit/marketplace.domains/Domain');
    fireEvent.click(screen.getByTestId('page-editor'));
    fireEvent.click(screen.getByTestId('persona-customize-save'));
    await flush();

    expect(showErrorToast).toHaveBeenCalled();
    expect(screen.getByTestId('unsaved-changes-badge')).toBeInTheDocument();
  });

  it('adds a page from the picker, and removing it again leaves no change', async () => {
    await renderApp('edit/home');
    fireEvent.click(screen.getByTestId('add-to-sidebar'));

    const search = screen.getByTestId('sidebar-items-search');
    const toggle = () =>
      within(screen.getByTestId('sidebar-item-toggle-explore')).getByRole(
        'switch'
      );
    fireEvent.change(search, { target: { value: 'explore' } });

    expect(toggle()).not.toBeChecked();

    fireEvent.click(toggle());

    expect(toggle()).toBeChecked();
    expect(screen.getByTestId('sidebar-drag-explore')).toBeInTheDocument();
    expect(screen.getByTestId('unsaved-changes-badge')).toBeInTheDocument();

    fireEvent.click(toggle());

    expect(screen.queryByTestId('sidebar-drag-explore')).toBeNull();
    expect(screen.queryByTestId('unsaved-changes-badge')).toBeNull();

    fireEvent.change(search, { target: { value: 'nothing like it' } });

    expect(screen.getByTestId('sidebar-items-no-match')).toBeInTheDocument();
  });

  it('discards the edits', async () => {
    await renderApp('edit/home');
    fireEvent.click(screen.getByTestId('sidebar-remove-marketplace.domains'));
    fireEvent.click(screen.getByTestId('persona-customize-discard'));

    expect(navKeys()).toContain('marketplace.domains');
    expect(screen.queryByTestId('unsaved-changes-badge')).toBeNull();
  });

  it('restores only the open details page', async () => {
    await renderApp('edit/marketplace.domains/Domain');
    fireEvent.click(screen.getByTestId('page-editor'));
    fireEvent.click(
      screen.getByTestId('sidebar-remove-marketplace.data-products')
    );
    fireEvent.click(screen.getByTestId('persona-customize-actions'));
    fireEvent.click(screen.getByTestId('restore-to-default'));
    await flush();

    const { draftDocument } = usePersonaCustomizeStore.getState();

    expect(draftDocument?.data.pages).toEqual([]);
    expect(navKeys()).not.toContain('marketplace.data-products');
  });

  it('asks before closing with unsaved changes, then returns to the persona', async () => {
    await renderApp('edit/home');
    fireEvent.click(screen.getByTestId('sidebar-remove-marketplace.domains'));
    fireEvent.click(screen.getByTestId('persona-customize-close'));

    expect(window.location.hash).toContain('/app/edit/home');

    fireEvent.click(screen.getByText('label.discard-and-go'));
    await flush();

    expect(window.location.hash).toBe('#personas/steward');
    expect(usePersonalSpaceStore.getState().activePanel).toBe('profile');
    expect(usePersonaCustomizeStore.getState().draftDocument).toBeUndefined();
  });

  it('warns before a reload only while there are unsaved changes', async () => {
    await renderApp('edit/home');
    const reload = () => {
      const event = new Event('beforeunload', { cancelable: true });
      window.dispatchEvent(event);

      return event.defaultPrevented;
    };

    expect(reload()).toBe(false);

    fireEvent.click(screen.getByTestId('sidebar-remove-marketplace.domains'));

    expect(reload()).toBe(true);
  });

  it('only previews without edit permission, whatever the URL says', async () => {
    mockPermission(false);
    await renderApp('edit/home');

    expect(screen.getByTestId('home-page')).toHaveTextContent('preview');
    expect(screen.queryByTestId('sidebar-draft-tree')).toBeNull();
    expect(screen.queryByTestId('persona-customize-save')).toBeNull();
  });

  it('creates the layout of a persona that has none', async () => {
    (getDocumentByFQN as jest.Mock).mockRejectedValue(NOT_FOUND);
    (createDocument as jest.Mock).mockImplementation((document) =>
      Promise.resolve({ ...document, id: 'new' })
    );
    await renderApp('edit/govern.domains/Domain');
    act(() => mockEditPage(PageType.Domain));
    fireEvent.click(screen.getByTestId('persona-customize-save'));
    await flush();

    expect(createDocument).toHaveBeenCalledWith(
      expect.objectContaining({ fullyQualifiedName: 'persona.steward' })
    );
    expect(updateDocument).not.toHaveBeenCalled();
  });

  it('offers a retry when the layout cannot be read, and keeps unsaved edits on close', async () => {
    usePersonaCustomizeStore.getState().start(persona, layoutDocument, true);
    mockEditPage(PageType.Domain);
    const { draftDocument } = usePersonaCustomizeStore.getState();
    (getDocumentByFQN as jest.Mock).mockRejectedValue({
      response: { status: 500 },
    });
    await renderApp('edit/home');

    expect(screen.queryByTestId('persona-customize-app')).toBeNull();
    expect(createDocument).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: /reload/i })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /close/i }));
    await flush();

    expect(window.location.hash).toBe('#personas/steward');
    expect(usePersonaCustomizeStore.getState().draftDocument).toBe(
      draftDocument
    );
  });
});
