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
 * An enabled intake form shaping the Add Data Product form
 * (playwright/e2e/Pages/IntakeForm.spec.ts): its required fields are marked
 * and block the save, and each custom-property type reaches the create
 * request in the shape the server takes. That the server enforces the same
 * rules is IntakeFormResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { CreateDataProduct } from '../../../generated/api/domains/createDataProduct';
import {
  IntakeFormField,
  TargetEntityType,
} from '../../../generated/governance/intakeForm';
import { CustomProperty } from '../../../generated/type/customProperty';
import { servePickers, USERS } from '../entity-matrix/entityMatrix';
import { customProperty } from '../fixtures/customProperties';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  customField,
  intakeForm,
  nativeField,
  serveIntakeForms,
} from './intakeForms';

const form = () => page.getByTestId('add-domain-form');

/** The glossary term the reference properties point at, as search returns it. */
const TERM = { ...GLOSSARY_TERMS[0], entityType: 'glossaryTerm' };

/** The input of a text-like extension field; some fields tag the input itself. */
const textField = (testId: string) =>
  form()
    .getByCSS(`[data-testid="${testId}"] input, input[data-testid="${testId}"]`)
    .first();

/**
 * Opens the Add Data Product drawer on the Data Products page with an enabled
 * intake form of `fields` over `properties`. Returns the creates it sent.
 */
const openAddDataProduct = async (
  fields: IntakeFormField[],
  properties: CustomProperty[] = []
) => {
  servePickers({ glossaryTerm: [TERM] });
  serveIntakeForms([intakeForm(TargetEntityType.DataProduct, fields)], {
    [TargetEntityType.DataProduct]: properties,
  });
  const creates: CreateDataProduct[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) =>
      /data_?product/i.test(
        new URL(request.url).searchParams.get('index') ?? ''
      )
        ? HttpResponse.json({
            hits: { total: { value: 0 }, hits: [] },
            aggregations: {},
          })
        : undefined
    ),
    http.post('/api/v1/dataProducts', async ({ request }) => {
      const body = (await request.json()) as CreateDataProduct;
      creates.push(body);

      return HttpResponse.json(
        { ...DATA_PRODUCTS[0], ...body, id: DATA_PRODUCTS[0].id },
        { status: 201 }
      );
    })
  );
  await renderApp('/dataProduct');
  const add = page.getByTestId('add-entity-button');

  await expect.element(add, { timeout: scaled(60_000) }).toBeVisible();

  await networkIdle();
  await userEvent.click(add);

  await expect
    .element(page.getByTestId('form-heading'))
    .toHaveTextContent('Add Data Product');
  // A press while the drawer slides in lands on a moving field and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);

  await networkIdle();

  return creates;
};

/** Fills what every data product needs: name, description and domain. */
const fillBasics = async (name: string) => {
  await userEvent.fill(form().getByCSS('[id="root/name"]'), name);
  const description = form().getByCSS(
    '.om-block-editor[contenteditable="true"]'
  );
  await userEvent.click(description);
  await userEvent.keyboard('Intake form data product');
  const domainInput = page.getByTestId('domain-select').getByRole('combobox');
  await userEvent.click(domainInput);
  await userEvent.fill(domainInput, DOMAINS[0].displayName ?? '');
  await userEvent.click(
    page.getByRole('option', { name: DOMAINS[0].displayName })
  );
  await userEvent.keyboard('{Escape}');
};

const save = () => userEvent.click(page.getByTestId('save-btn'));

/** Searches the reference picker of `property` for the term and picks it. */
const pickTerm = async (property: string) => {
  const picker = form()
    .getByTestId(`extension-${property}`)
    .getByRole('combobox');
  await userEvent.click(picker);
  await userEvent.fill(picker, TERM.name);
  // The picker searches after a debounce and replaces its options.
  const option = page
    .getByRole('option')
    .filter({ hasText: TERM.displayName ?? TERM.name });

  await expect.element(option).toBeVisible();

  await userEvent.click(option);
};

/** Picks today in the date picker of `field` and applies it. */
const pickToday = async (field: Locator) => {
  await userEvent.click(field.getByRole('button').first());
  await userEvent.click(
    page.getByRole('button', { name: 'Today', exact: true })
  );
  await userEvent.click(
    page.getByRole('button', { name: 'Apply', exact: true })
  );

  await expect
    .element(page.getByRole('button', { name: 'Apply', exact: true }))
    .not.toBeInTheDocument();
};

/** Types `keys` into the first time segment of `field`. */
const typeTime = async (field: Locator, keys: string) => {
  await userEvent.click(field.getByRole('spinbutton').first());
  await userEvent.keyboard(keys);
};

describe('Add Data Product under an intake form', suiteTimeout(180_000), () => {
  test('a required native field is marked and blocks the save while empty', async () => {
    const creates = await openAddDataProduct([
      nativeField('dataProductType', 'Data Product Type'),
    ]);
    const typeField = form().getByTestId('dataProductType');

    await expect.element(typeField).toBeVisible();
    // FormItemLabel puts the required marker right after the label text.
    await expect
      .poll(() =>
        [
          ...document.querySelectorAll(
            '[data-testid="add-domain-form"] [data-testid="form-item-label"]'
          ),
        ]
          .filter((label) => label.textContent === 'Type')
          .map((label) => label.nextElementSibling?.textContent)
      )
      .toEqual(['*']);

    await fillBasics('pw_intake_missing_type');
    await save();

    await expect
      .element(page.getByText('Data Product Type is required', { exact: true }))
      .toBeVisible();

    await networkIdle();

    expect(creates).toEqual([]);
  });

  test('a required custom property is rendered in the form', async () => {
    const steward = customProperty('string', 'pwStewardString');
    await openAddDataProduct([customField(steward.name, true)], [steward]);

    await expect
      .element(form().getByTestId(`extension-${steward.name}`))
      .toBeVisible();
  });

  test('a user picked for an entity-reference property is sent as one reference', async () => {
    const steward = customProperty('entityReference', 'pwStewardRef', ['user']);
    const creates = await openAddDataProduct(
      [{ ...customField(steward.name, true), fieldLabel: 'Steward' }],
      [steward]
    );
    const [user] = USERS;

    await fillBasics('pw_intake_steward');
    const picker = page.getByRole('combobox', { name: 'Steward' });
    await userEvent.click(picker);
    await userEvent.fill(picker, user.name);
    await userEvent.click(
      page
        .getByRole('option')
        .filter({ hasText: user.displayName ?? user.name })
    );
    await userEvent.keyboard('{Escape}');
    await save();

    await expect.poll(() => creates.length).toBe(1);

    expect(creates[0].extension?.[steward.name]).toEqual(
      expect.objectContaining({ id: user.id, type: 'user' })
    );
  });

  test('each custom-property type is sent in the shape the create API takes', async () => {
    const names = {
      reference: 'pwDpTermRef',
      hyperlink: 'pwDpLink',
      integer: 'pwDpInteger',
      number: 'pwDpNumber',
      date: 'pwDpDate',
      dateTime: 'pwDpDateTime',
      time: 'pwDpTime',
      timestamp: 'pwDpTimestamp',
      referenceList: 'pwDpTermRefList',
    };
    const properties = [
      customProperty('entityReference', names.reference, ['glossaryTerm']),
      customProperty('hyperlink-cp', names.hyperlink),
      customProperty('integer', names.integer),
      customProperty('number', names.number),
      customProperty('date-cp', names.date, 'yyyy-MM-dd'),
      customProperty('dateTime-cp', names.dateTime, 'yyyy-MM-dd HH:mm:ss'),
      customProperty('time-cp', names.time, 'HH:mm:ss'),
      customProperty('timestamp', names.timestamp),
      customProperty('entityReferenceList', names.referenceList, [
        'glossaryTerm',
      ]),
    ];
    const creates = await openAddDataProduct(
      properties.map(({ name }) => customField(name, true)),
      properties
    );
    const section = form().getByTestId('custom-properties-section');

    for (const badge of ['ENTITYREFERENCE', 'HYPERLINK']) {
      await expect
        .element(
          section
            .getByTestId('custom-property-type-badge')
            .filter({ hasText: new RegExp(`^${badge}$`) })
        )
        .toBeVisible();
    }

    await fillBasics('pw_intake_types');
    await pickTerm(names.reference);
    await userEvent.fill(
      textField(`extension-${names.hyperlink}-url`),
      'ftp://example.com/product'
    );
    await userEvent.fill(
      textField(`extension-${names.hyperlink}-displayText`),
      'Product documentation'
    );
    await userEvent.fill(textField(`extension-${names.integer}`), '42');
    await userEvent.fill(textField(`extension-${names.number}`), '42.5');
    await pickToday(form().getByTestId(`extension-${names.date}`));
    await pickToday(form().getByTestId(`extension-${names.dateTime}`));
    await typeTime(form().getByTestId(`extension-${names.dateTime}`), '0930AM');
    await typeTime(form().getByTestId(`extension-${names.time}`), '0845AM');
    await userEvent.fill(
      textField(`extension-${names.timestamp}`),
      '1706000000000'
    );
    await pickTerm(names.referenceList);
    await userEvent.keyboard('{Escape}');
    await save();

    await expect
      .element(page.getByText('URL must use http or https protocol'))
      .toBeVisible();

    await networkIdle();

    expect(creates).toEqual([]);

    await userEvent.fill(
      textField(`extension-${names.hyperlink}-url`),
      'https://example.com/product'
    );
    await save();

    await expect.poll(() => creates.length).toBe(1);

    const [payload] = creates;

    expect(payload).not.toHaveProperty('extensionDefinitions');
    expect(payload.extension).toEqual({
      [names.reference]: expect.objectContaining({
        id: TERM.id,
        type: 'glossaryTerm',
      }),
      [names.hyperlink]: {
        displayText: 'Product documentation',
        url: 'https://example.com/product',
      },
      [names.integer]: 42,
      [names.number]: 42.5,
      [names.date]: expect.stringMatching(/^\d{4}-\d{2}-\d{2}$/),
      [names.dateTime]: expect.stringMatching(/^\d{4}-\d{2}-\d{2} 09:30:00$/),
      [names.time]: '08:45:00',
      [names.timestamp]: 1706000000000,
      [names.referenceList]: [
        expect.objectContaining({ id: TERM.id, type: 'glossaryTerm' }),
      ],
    });
  });
});
