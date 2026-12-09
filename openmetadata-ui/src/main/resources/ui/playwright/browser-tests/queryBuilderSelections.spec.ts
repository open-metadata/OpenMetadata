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
import { expect, test } from '@playwright/test';
import { buildSync } from 'esbuild';
import { resolve } from 'path';
import { selectOption } from '../utils/advancedSearch';

const bundle = buildSync({
  stdin: {
    contents: `import React, { useState } from 'react';
      import { createRoot } from 'react-dom/client';
      import ConfirmationModal from './src/components/Modals/ConfirmationModal/ConfirmationModal';
      import OMFieldSelect from './src/utils/queryBuilderWidgets/OMFieldSelect';
      import OMSelectWidget from './src/utils/queryBuilderWidgets/OMSelectWidget';
      function App() {
        const [open, setOpen] = useState(true);
        const [group, setGroup] = useState(true);
        const [field, setField] = useState();
        const [status, setStatus] = useState();
        const [entity, setEntity] = useState();
        return <ConfirmationModal visible={open} header="Advanced Search"
          cancelText="Cancel" confirmText="Apply"
          onCancel={() => setOpen(false)} onConfirm={() => setOpen(false)} bodyText={<>
          <div data-testid="rule" className={group ? 'group--field' : 'rule--field'}>
          <OMFieldSelect key={String(group)}
            items={group ? [{key:'extension', label:'Custom Properties'}] : [{key:'extension.container', label:'Container'}, {key:'extension.count', label:'Count'}]}
            selectedKey={field} setField={key => group ? setGroup(false) : setField(key)} />
          </div><output data-testid="selected-field">{field}</output>
          <div data-testid="status-widget"><OMSelectWidget listValues={{incomplete:'Incomplete',complete:'Complete'}}
            value={status} setValue={setStatus} /></div>
          <output data-testid="selected-status">{status}</output>
          <div data-testid="entity-widget"><OMSelectWidget showSearch
            listValues={[{value:'table',title:'Table'},{value:'testCase',title:'Test Case'}]}
            value={entity} setValue={setEntity} /></div>
          <output data-testid="selected-entity">{entity}</output>
        </>} />;
      }
      createRoot(document.getElementById('root')).render(<App />);`,
    loader: 'tsx',
    resolveDir: process.cwd(),
  },
  bundle: true,
  write: false,
  jsx: 'automatic',
  alias: Object.fromEntries(
    [
      'react',
      'react-dom',
      'react-aria',
      'react-aria-components',
      'react-stately',
      '@internationalized/date',
      '@react-aria/utils',
      '@react-stately/utils',
      '@react-types/shared',
    ].map((name) => [name, resolve('node_modules', name)])
  ),
  define: { 'process.env.NODE_ENV': '"production"' },
}).outputFiles[0].text;

test('query builder selection can replace a group control with its child field', async ({
  page,
}) => {
  await page.setContent('<div id="root"></div>');
  await page.addStyleTag({
    path: 'node_modules/@openmetadata/ui-core-components/dist/ui-core-components.css',
  });
  await page.addScriptTag({ content: bundle });
  await selectOption(page, page.getByTestId('rule'), 'Custom Properties', true);
  await expect(page.getByTestId('selected-field')).toBeEmpty();
  await selectOption(page, page.getByTestId('rule'), 'Count', true);
  await expect(page.getByTestId('selected-field')).toHaveText(
    'extension.count'
  );
});

test('selecting a static query value leaves the enclosing dialog open', async ({
  page,
}) => {
  await page.setContent('<div id="root"></div>');
  await page.addStyleTag({
    path: 'node_modules/@openmetadata/ui-core-components/dist/ui-core-components.css',
  });
  await page.addScriptTag({ content: bundle });
  await selectOption(page, page.getByTestId('status-widget'), 'Incomplete');
  await expect(
    page.getByRole('dialog', { name: 'Advanced Search' })
  ).toBeVisible();
  await expect(page.getByTestId('selected-status')).toHaveText('incomplete');
});

test('static entity options can be searched and selected inside the filter dialog', async ({
  page,
}) => {
  await page.setContent('<div id="root"></div>');
  await page.addStyleTag({
    path: 'node_modules/@openmetadata/ui-core-components/dist/ui-core-components.css',
  });
  await page.addScriptTag({ content: bundle });
  const input = page.getByTestId('entity-widget').getByRole('combobox');
  await input.fill('tEsT');
  await expect(
    page.getByRole('option', { name: 'Test Case', exact: true })
  ).toBeVisible();
  await expect(
    page.getByRole('option', { name: 'Table', exact: true })
  ).toHaveCount(0);
  await input.fill('');
  await expect(
    page.getByRole('option', { name: 'Table', exact: true })
  ).toBeVisible();
  await input.fill('case');
  await page.getByRole('option', { name: 'Test Case', exact: true }).click();
  await expect(page.getByTestId('selected-entity')).toHaveText('testCase');
  await expect(
    page.getByRole('dialog', { name: 'Advanced Search' })
  ).toBeVisible();
  await page
    .getByTestId('entity-widget')
    .getByRole('button', { name: 'Show options' })
    .click();
  await expect(
    page.getByRole('option', { name: 'Table', exact: true })
  ).toBeVisible();
});

for (const closeAction of ['selection', 'Escape'] as const) {
  test(`static options filter on the first character after ${closeAction}`, async ({
    page,
  }) => {
    await page.setContent('<div id="root"></div>');
    await page.addStyleTag({
      path: 'node_modules/@openmetadata/ui-core-components/dist/ui-core-components.css',
    });
    await page.addScriptTag({ content: bundle });
    const input = page.getByTestId('entity-widget').getByRole('combobox');
    await input.fill('test');
    await expect(
      page.getByRole('option', { name: 'Test Case', exact: true })
    ).toBeVisible();
    if (closeAction === 'selection') {
      await page
        .getByRole('option', { name: 'Test Case', exact: true })
        .click();
      await expect(page.getByTestId('selected-entity')).toHaveText('testCase');
    } else {
      await input.press('Escape');
    }
    await expect(input).toHaveAttribute('aria-expanded', 'false');
    await input.press('ControlOrMeta+a');
    await input.press('b');
    await expect(input).toHaveValue('b');
    await expect(
      page.getByRole('option', { name: 'Table', exact: true })
    ).toBeVisible();
    await expect(
      page.getByRole('option', { name: 'Test Case', exact: true })
    ).toHaveCount(0);
    await page.getByRole('option', { name: 'Table', exact: true }).click();
    await expect(page.getByTestId('selected-entity')).toHaveText('table');
  });
}

test('clicking the input after a filtered selection restores all static options', async ({
  page,
}) => {
  await page.setContent('<div id="root"></div>');
  await page.addStyleTag({
    path: 'node_modules/@openmetadata/ui-core-components/dist/ui-core-components.css',
  });
  await page.addScriptTag({ content: bundle });
  const input = page.getByTestId('entity-widget').getByRole('combobox');
  await input.fill('case');
  await page.getByRole('option', { name: 'Test Case', exact: true }).click();
  await expect(page.getByTestId('selected-entity')).toHaveText('testCase');
  await expect(input).toHaveAttribute('aria-expanded', 'false');
  await input.click();
  await expect(
    page.getByRole('option', { name: 'Table', exact: true })
  ).toBeVisible();
  await expect(
    page.getByRole('option', { name: 'Test Case', exact: true })
  ).toBeVisible();
});
