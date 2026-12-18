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

/**
 * The classic navbar's natural-language search toggle saves the choice, so
 * the app-start load (useAppConfigurations) restores it rather than undoing
 * it. Real search bar; only the network is mocked.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GlobalSearchBar } from '../../../components/GlobalSearchBar/GlobalSearchBar';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useSearchStore } from '../../../hooks/useSearchStore';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const savedChoice = () => {
  const name = useApplicationStore.getState().currentUser?.name ?? '';

  return usePersistentStorage.getState().preferences[name]?.isNLPActive;
};

describe(
  'The navbar natural-language search toggle',
  suiteTimeout(90_000),
  () => {
    test('saves the choice each way', async () => {
      useSearchStore.setState({ isNLPEnabled: true, isNLPActive: false });
      await renderApp('/my-data', undefined, { router: <GlobalSearchBar /> });
      const toggle = page.getByTestId('nlp-suggestions-button');

      await expect.element(toggle, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(toggle);

      await expect.poll(savedChoice).toBe(true);

      await userEvent.click(toggle);

      await expect.poll(savedChoice).toBe(false);
    });
  }
);
