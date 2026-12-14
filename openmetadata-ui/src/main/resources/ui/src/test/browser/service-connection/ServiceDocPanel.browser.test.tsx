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
 * The add-service doc panel: it renders the connector's markdown (the real
 * files under public/locales, served as the app serves them), and follows the
 * focused form field to that field's section of the docs.
 */
import { describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { scaled, suiteTimeout } from '../timeouts';
import {
  field,
  openAddDatabaseService,
  serveNoServiceNamed,
} from './serviceConnection';

const panel = () => page.getByTestId('service-requirements');
const heading = (name: string, level?: number) =>
  panel().getByRole('heading', { name, level, exact: true });
const serviceName = () => page.getByCSS('#service-name');

const IDENTITY = 'Name it once, find it forever';
const CONNECTION = 'Reach your warehouse';

/** Opens the connector's form and waits for its docs to load. */
const open = async (connector: string) => {
  serveNoServiceNamed();
  await openAddDatabaseService(connector);

  await expect
    .element(heading(IDENTITY, 1), { timeout: scaled(30_000) })
    .toBeVisible();
};

/** Mysql, with focus moved off the name field: the general docs show. */
const openMysqlDocs = async () => {
  await open('Mysql');
  (document.activeElement as HTMLElement | null)?.blur();

  await expect.element(heading('Requirements', 1)).toBeVisible();
};

const focus = async (id: string) => {
  const input = field(id).element() as HTMLElement;
  input.focus();

  await expect.poll(() => document.activeElement).toBe(input);
};

describe('Service doc panel: content', suiteTimeout(120_000), () => {
  test('renders the markdown: headings, notes and code blocks, no raw syntax', async () => {
    await openMysqlDocs();

    await expect
      .element(panel().getByCSS('.admonition-note').first())
      .toBeVisible();
    await expect.element(panel().getByCSS('pre code').first()).toBeVisible();

    const text = panel().element().textContent ?? '';

    expect(text).not.toContain('## Requirements');
    expect(text).not.toContain('$$note');
    expect(text).not.toContain('```');
  });

  test('loads the selected connector’s own docs', async () => {
    await openMysqlDocs();

    await expect.element(panel()).toHaveTextContent(/INFORMATION_SCHEMA/);
  });

  test('links open in a new tab', async () => {
    await openMysqlDocs();
    const link = panel().getByCSS('a[target="_blank"]').first();

    await expect.element(link).toBeVisible();
    await expect
      .element(link)
      .toHaveAttribute('href', expect.stringMatching(/^https?:\/\//));
  });

  test('images load (Mssql)', async () => {
    await open('Mssql');
    (document.activeElement as HTMLElement | null)?.blur();
    const attachment = panel().getByCSS('[data-url$="remote-connection.png"]');

    await expect.element(attachment).toBeInTheDocument();

    // Doc images load only near the viewport
    // (ADR:2026-10-28-block-editor-media-attachments-load-within-200px-of-the-viewport).
    attachment.element().scrollIntoView();
    const image = attachment.getByCSS('img');

    await expect.element(image).toBeInTheDocument();
    await expect
      .poll(() => (image.element() as HTMLImageElement).naturalWidth)
      .toBeGreaterThan(0);
  });

  test('the code block copy button copies the code', async () => {
    const writeText = vi
      .spyOn(navigator.clipboard, 'writeText')
      .mockResolvedValue(undefined);
    await openMysqlDocs();
    const code = panel().getByCSS('pre').first();
    await userEvent.hover(code);
    await userEvent.click(panel().getByTestId('code-block-copy-icon').first());

    await expect.poll(() => writeText.mock.calls.length).toBe(1);

    expect(writeText.mock.calls[0][0].length).toBeGreaterThan(0);
    expect(code.element().textContent).toContain(
      writeText.mock.calls[0][0].trim().split('\n')[0]
    );

    writeText.mockRestore();
  });
});

describe('Service doc panel: focused field', suiteTimeout(120_000), () => {
  test('the service name is focused on entry and shows its own docs', async () => {
    await open('Mysql');

    await expect.element(serviceName()).toHaveFocus();
    await expect.element(heading(IDENTITY, 1)).toBeVisible();
    await expect.element(heading('Requirements', 1)).not.toBeInTheDocument();
  });

  test('a focused field shows its section; the next one replaces it', async () => {
    await open('Mysql');
    await focus('root/username');

    await expect.element(heading(CONNECTION, 1)).toBeVisible();
    await expect.element(heading('Username', 3)).toBeVisible();

    await focus('root/hostPort');

    await expect.element(heading('Host Port', 3)).toBeVisible();
    await expect.element(heading('Username', 3)).not.toBeInTheDocument();
  });

  test('back on the service name, its docs return without the requirements', async () => {
    await open('Mysql');
    await focus('root/username');

    await expect.element(heading('Username', 3)).toBeVisible();

    await focus('service-name');

    await expect.element(heading(IDENTITY, 1)).toBeVisible();
    await expect.element(heading('Requirements', 1)).not.toBeInTheDocument();
  });

  test('focus off the form (the docs link) shows the general docs', async () => {
    await open('Mysql');
    await focus('root/username');

    await expect.element(heading('Username', 3)).toBeVisible();

    (
      panel()
        .getByRole('link', { name: /View.*docs/i })
        .element() as HTMLElement
    ).focus();

    await expect.element(heading('Setup Guide', 1)).toBeVisible();
    await expect.element(heading('Requirements', 1)).toBeVisible();
  });

  test('a oneOf select shows its section (BigQuery credentials)', async () => {
    await open('BigQuery');
    const trigger = page
      .getByTestId('select-widget-root/credentials/gcpConfig__oneof_select')
      .getByRole('button')
      .first()
      .element() as HTMLElement;
    trigger.focus();

    await expect.element(heading(CONNECTION, 1)).toBeVisible();
    await expect
      .element(heading('GCP Credentials Configuration', 3))
      .toBeVisible();
  });

  test('a field with no docs shows its step’s docs, no field fallback (Snowflake)', async () => {
    await open('Snowflake');
    await userEvent.click(
      page.getByRole('button', { name: '3 Scope & Options Optional' })
    );
    await focus('root/accountUsageSchema');

    await expect.element(heading('Tune what gets ingested', 1)).toBeVisible();
    await expect
      .element(heading('Account Usage Schema Name'))
      .not.toBeInTheDocument();
    await expect.element(heading('Requirements', 1)).not.toBeInTheDocument();
  });
});
