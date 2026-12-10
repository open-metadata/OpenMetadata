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
 * A data product's ODPS export and import, and its metadata modal:
 * playwright/e2e/Pages/DataProductODPS.spec.ts's UI group. The page checks a
 * YAML's productID against the product it is on before sending it. What the
 * server does with the YAML is DataProductOdpsContractIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { DATA_PRODUCTS } from '../fixtures/domains';
import { serveEntity } from '../fixtures/entityPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const PRODUCT: DataProduct = DATA_PRODUCTS[0];

const odpsYaml = (productId?: string, name = PRODUCT.name) =>
  [
    'version: "4.1"',
    'product:',
    '  details:',
    '    en:',
    `      name: "${name}"`,
    ...(productId ? [`      productID: "${productId}"`] : []),
    '      type: "dataset"',
  ].join('\n');

interface Sent {
  method: string;
  path: string;
  search: string;
  body: string;
}

const open = async () => {
  const server = serveEntity('dataProducts', PRODUCT);
  const sent: Sent[] = [];
  const record = async (request: Request) => {
    const url = new URL(request.url);
    sent.push({
      method: request.method,
      path: url.pathname,
      search: url.search,
      body: await request.text(),
    });
  };
  worker.use(
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    ),
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: PRODUCT.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    ),
    http.get('/api/v1/dataProducts/:id/odps/yaml', async ({ request }) => {
      await record(request);

      return new HttpResponse(odpsYaml(PRODUCT.fullyQualifiedName), {
        headers: { 'Content-Type': 'application/yaml' },
      });
    }),
    http.post(
      '/api/v1/dataProducts/odps/validate/yaml',
      async ({ request }) => {
        await record(request);

        return HttpResponse.json({ valid: true, version: '4.1' });
      }
    ),
    http.put('/api/v1/dataProducts/odps/yaml', async ({ request }) => {
      await record(request);

      return HttpResponse.json(server.current());
    })
  );
  await renderWithToasts(`/dataProduct/${PRODUCT.fullyQualifiedName}`);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(PRODUCT.name);

  await networkIdle();

  return { server, sent };
};

const openManageItem = async (item: string) => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId(item));
};

const openImport = async (yaml: string) => {
  await openManageItem('import-odps-button');
  const modal = page.getByTestId('odps-import-modal');

  await expect.element(modal).toBeVisible();

  await userEvent.fill(
    page.getByTestId('odps-yaml-content').getByRole('textbox'),
    yaml
  );

  return modal;
};

const odpsWrites = (sent: Sent[]) =>
  sent.filter((s) => s.method === 'PUT' && s.path.endsWith('/odps/yaml'));

describe('Data product ODPS and metadata', suiteTimeout(150_000), () => {
  closeToastsAfterEach();

  test('Export ODPS downloads the product’s YAML', async () => {
    const { sent } = await open();

    await openManageItem('export-odps-button');

    await expect
      .poll(() => sent.map((s) => `${s.method} ${s.path}`))
      .toContain(`GET /api/v1/dataProducts/${PRODUCT.id}/odps/yaml`);
  });

  test('an export is validated, then merged onto this product', async () => {
    const { sent } = await open();
    const yaml = odpsYaml(PRODUCT.fullyQualifiedName);
    const modal = await openImport(yaml);

    await userEvent.click(page.getByTestId('odps-validate-button'));

    await expect
      .element(page.getByText('Valid', { exact: true }))
      .toBeVisible();

    await userEvent.click(page.getByTestId('odps-import-submit'));

    await expect.element(modal).not.toBeInTheDocument();

    expect(sent.find((s) => s.path.endsWith('/odps/validate/yaml'))?.body).toBe(
      yaml
    );
    expect(odpsWrites(sent)).toEqual([
      expect.objectContaining({
        body: yaml,
        search: expect.stringContaining('strategy=merge'),
      }),
    ]);
  });

  test('a YAML with a new display name is sent as written', async () => {
    const { sent } = await open();
    const yaml = odpsYaml(PRODUCT.fullyQualifiedName, 'Relabelled product');
    const modal = await openImport(yaml);

    await userEvent.click(page.getByTestId('odps-import-submit'));

    await expect.element(modal).not.toBeInTheDocument();

    expect(odpsWrites(sent).map((s) => s.body)).toEqual([yaml]);
  });

  test.each([
    [
      'a productID naming another product',
      odpsYaml('a-different-product'),
      /doesn't match the current data product/,
    ],
    [
      'no productID',
      odpsYaml(undefined),
      /Could not read a productID from the YAML/,
    ],
  ])('%s is refused before anything is sent', async (_, yaml, message) => {
    const { sent } = await open();
    const modal = await openImport(yaml);

    await userEvent.click(page.getByTestId('odps-import-submit'));

    await expect.element(page.getByText(message)).toBeVisible();
    await expect.element(modal).toBeVisible();

    await networkIdle();

    expect(odpsWrites(sent)).toEqual([]);
  });

  test('the metadata modal patches type, visibility and priority', async () => {
    const { server } = await open();

    await openManageItem('edit-metadata-button');
    for (const [select, option] of [
      ['type-select', 'Dataset'],
      ['visibility-select', 'Public'],
      ['priority-select', 'Critical'],
    ]) {
      await userEvent.click(page.getByTestId(select));
      const listbox = page.getByRole('listbox');
      await userEvent.click(
        listbox.getByRole('option', { name: option, exact: true })
      );

      await expect.element(listbox).not.toBeInTheDocument();
    }
    await userEvent.click(page.getByTestId('metadata-modal-save'));

    await expect
      .poll(() => {
        const { dataProductType, visibility, portfolioPriority } =
          server.current() as DataProduct & {
            visibility?: string;
            portfolioPriority?: string;
          };

        return { dataProductType, visibility, portfolioPriority };
      })
      .toEqual({
        dataProductType: 'DATASET',
        visibility: 'PUBLIC',
        portfolioPriority: 'CRITICAL',
      });
  });
});
