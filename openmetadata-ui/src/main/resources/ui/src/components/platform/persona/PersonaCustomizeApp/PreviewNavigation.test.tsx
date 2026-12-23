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

import { act, fireEvent, render, screen } from '@testing-library/react';
import { BrowserRouter, Link, useNavigate } from 'react-router-dom';
import { resetSettingsHashForTests } from '../../../../hooks/useSettingsHash';
import PreviewNavigation from './PreviewNavigation';

jest.mock(
  '../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider',
  () => ({ useApplicationsProvider: () => ({ plugins: [] }) })
);

const Page = () => {
  const navigate = useNavigate();

  return (
    <>
      <Link to="/domain">Domains</Link>
      <Link to="/domain/Finance?tab=x">Finance</Link>
      <Link to="/settings/services">Settings</Link>
      <button onClick={() => navigate({ pathname: '/dataProduct' })}>
        Products
      </button>
      <button onClick={() => navigate('?filter=x', { replace: true })}>
        Filter
      </button>
    </>
  );
};

describe('PreviewNavigation', () => {
  beforeEach(() => {
    window.history.replaceState(null, '', '/#personas/steward/app/edit/home');
    render(
      <BrowserRouter>
        <PreviewNavigation>
          <Page />
        </PreviewNavigation>
      </BrowserRouter>
    );
  });

  afterEach(() => {
    window.history.replaceState(null, '', '/');
    resetSettingsHashForTests();
  });

  const follow = async (name: string) => {
    fireEvent.click(screen.getByText(name));
    await act(async () => undefined);

    return (
      window.location.pathname + window.location.search + window.location.hash
    );
  };

  it('opens pages of the mode in place of the real ones', async () => {
    expect(await follow('Domains')).toMatch(
      /^\/#personas\/steward\/app\/edit\/[\w.-]*domains$/
    );
    expect(await follow('Finance')).toMatch(
      /^\/#personas\/steward\/app\/edit\/[\w.-]*domains\/Domain$/
    );
    expect(await follow('Products')).toMatch(/data-products$/);
  });

  it.each(['Settings', 'Filter'])('stays where it is for %s', async (name) => {
    expect(await follow(name)).toBe('/#personas/steward/app/edit/home');
  });
});
