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
 * The Overview card on a persona's customize page is sized to its widgets.
 * Moving and resizing widgets by pointer stays in the
 * PersonaOverviewCardWidgets Playwright spec.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import '../entity-matrix/entityMatrix';
import { renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { PERSONA, serveDocStore } from './customizePage';

const byId = (id: string) => page.getByCSS(`[id="${id}"]`);

describe('Persona Overview card', suiteTimeout(180_000), () => {
  test('keeps the Overview card widgets inside the card, above the add-widget slot', async () => {
    serveDocStore(PERSONA);
    await renderWithToasts(
      `/customize-page/${PERSONA.fullyQualifiedName}/GlossaryTerm`
    );
    const card = byId('KnowledgePanel.LeftPanel');
    const relatedTerms = card.getByCSS('[id="KnowledgePanel.RelatedTerms"]');
    const slot = page.getByTestId('ExtraWidget.EmptyWidgetPlaceholder');

    await expect
      .element(relatedTerms, { timeout: scaled(60_000) })
      .toBeVisible();
    await expect.element(slot).toBeVisible();

    // Related Terms is the card's last widget; before the card was sized to
    // its widgets it spilled past the card and under the add-widget slot.
    await expect
      .poll(() => {
        const cardBox = card.element().getBoundingClientRect();
        const bottom = relatedTerms.element().getBoundingClientRect().bottom;

        return (
          bottom <= cardBox.bottom &&
          bottom <= slot.element().getBoundingClientRect().top
        );
      })
      .toBe(true);
  });
});
