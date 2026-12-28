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
 * playwright/e2e/Features/EntityRightCollapsablePanel.spec.ts: the table
 * page's expand button hides the right panel's widgets and brings them back.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';
import { entityConfig, mountEntityPage } from './entityMatrix';

const PANELS = [
  'KnowledgePanel.DataProducts',
  'KnowledgePanel.Tags',
  'KnowledgePanel.GlossaryTerms',
  'KnowledgePanel.TableConstraints',
];

const expectPanels = async (shown: boolean) => {
  for (const panel of PANELS) {
    const widget = page.getByTestId(panel);
    await (shown
      ? expect.element(widget).toBeVisible()
      : expect.element(widget).not.toBeInTheDocument());
  }
};

describe('Entity page right panel', suiteTimeout(60_000), () => {
  test('the expand button hides the right panel and shows it again', async () => {
    const { server } = await mountEntityPage(entityConfig('Table'), ADMIN);
    await expectPanels(true);
    await networkIdle();
    const toggle = page.getByTestId('tab-expand-button');

    await userEvent.click(toggle);

    await expectPanels(false);

    await userEvent.click(toggle);

    await expectPanels(true);

    // Hiding the panel is a view choice; nothing is written to the table.
    expect(server.patches).toHaveLength(0);
  });
});
