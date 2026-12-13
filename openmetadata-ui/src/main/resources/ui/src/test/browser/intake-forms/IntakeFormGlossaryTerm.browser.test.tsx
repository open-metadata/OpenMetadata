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
 * An enabled glossary term intake form on the Add / Edit Glossary Term
 * drawers (playwright/e2e/Pages/IntakeForm.spec.ts): its fields block the
 * create until valid, are sent with it, and stay off the edit form. That the
 * server enforces them is IntakeFormResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TargetEntityType } from '../../../generated/governance/intakeForm';
import { customProperty } from '../fixtures/customProperties';
import {
  fillDescription,
  fillName,
  glossaryOf,
  openDrawer,
  sent,
  serveGlossaryPage,
  termsTable,
  waitForTerms,
} from '../glossary/glossaryPage';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import { customField, intakeForm, serveIntakeForms } from './intakeForms';

const GLOSSARY = glossaryOf('PW_Intake_Glossary', 41);
const STRING = customProperty('string', 'pwTermString');
const LINK = customProperty('hyperlink-cp', 'pwTermLink');
const STRING_LABEL = 'Term Intake String';

const form = () => page.getByTestId('add-glossary-term-form');
const field = (testId: string) =>
  form()
    .getByCSS(`[data-testid="${testId}"] input, input[data-testid="${testId}"]`)
    .first();
const save = () => userEvent.click(page.getByTestId('save-glossary-term'));

describe('Glossary terms under an intake form', suiteTimeout(180_000), () => {
  test('required intake fields are submitted on create and left off the edit form', async () => {
    const requests = serveGlossaryPage([
      { glossary: GLOSSARY, terms: [{ name: 'PW_Existing' }] },
    ]);
    serveIntakeForms(
      [
        intakeForm(TargetEntityType.GlossaryTerm, [
          { ...customField(STRING.name, true), fieldLabel: STRING_LABEL },
          { ...customField(LINK.name, true), fieldLabel: 'Term Intake Link' },
        ]),
      ],
      { [TargetEntityType.GlossaryTerm]: [STRING, LINK] }
    );
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await waitForTerms('PW_Existing');
    await openDrawer(
      page.getByTestId('add-new-tag-button-header'),
      'Add Glossary Term'
    );
    const section = form().getByTestId('custom-properties-section');

    for (const badge of ['STRING', 'HYPERLINK']) {
      await expect
        .element(
          section
            .getByTestId('custom-property-type-badge')
            .filter({ hasText: new RegExp(`^${badge}$`) })
        )
        .toBeVisible();
    }

    await fillName(form(), 'PW_Intake_Term');
    await fillDescription(form(), 'Glossary Term intake-form regression');
    await save();

    await expect
      .element(form().getByText(`${STRING_LABEL} is required`, { exact: true }))
      .toBeVisible();

    await userEvent.fill(field(`extension-${STRING.name}`), 'governed term');
    await userEvent.fill(
      field(`extension-${LINK.name}-displayText`),
      'Glossary term documentation'
    );
    await userEvent.fill(
      field(`extension-${LINK.name}-url`),
      'ftp://example.com/glossary-term'
    );
    await save();

    await expect
      .element(form().getByText('URL must use http or https protocol'))
      .toBeVisible();

    await networkIdle();

    expect(sent(requests, 'create')).toEqual([]);

    await userEvent.fill(
      field(`extension-${LINK.name}-url`),
      'https://example.com/glossary-term'
    );
    await save();

    await expect.element(form()).not.toBeInTheDocument();

    expect(sent(requests, 'create').map((r) => r.body)).toEqual([
      expect.objectContaining({
        name: 'PW_Intake_Term',
        extension: {
          [STRING.name]: 'governed term',
          [LINK.name]: {
            displayText: 'Glossary term documentation',
            url: 'https://example.com/glossary-term',
          },
        },
      }),
    ]);

    const row = termsTable().getByCSS(
      `[data-row-key="${GLOSSARY.fullyQualifiedName}.PW_Intake_Term"]`
    );
    await userEvent.hover(row);
    await openDrawer(row.getByTestId('edit-button'), 'Edit Glossary Term');

    await expect
      .element(form().getByCSS('[id="root/name"]'))
      .toHaveValue('PW_Intake_Term');
    await expect
      .element(form().getByTestId(`extension-${STRING.name}`))
      .not.toBeInTheDocument();
    await expect
      .element(form().getByTestId(`extension-${LINK.name}-url`))
      .not.toBeInTheDocument();
  });
});
