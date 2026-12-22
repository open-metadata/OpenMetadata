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
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, it } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
// Registers the `getByCSS` locator.
import '../../../../../test/browser/entity-matrix/entityMatrix';
import { makeStorageService } from '../../../../../test/browser/fixtures/services';
import { worker } from '../../../../../test/browser/msw';
import { networkIdle } from '../../../../../test/browser/network';
import { renderApp } from '../../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../../test/browser/timeouts';

const service = makeStorageService();
const SERVICE_FQN = service.fullyQualifiedName as string;
const PIPELINE_NAME = 'pw_storage_metadata';
const PIPELINE_FQN = `${SERVICE_FQN}.${PIPELINE_NAME}`;
const INITIAL_MANIFEST =
  '{"entries":[{"containerName":"pw-initial","dataPath":"data/*.parquet","structureFormat":"parquet"}]}';

const pipeline: IngestionPipeline = {
  id: '9a7c4b2e-0000-4000-8000-000000000008',
  name: PIPELINE_NAME,
  fullyQualifiedName: PIPELINE_FQN,
  pipelineType: PipelineType.Metadata,
  service: {
    id: service.id,
    type: 'storageService',
    name: service.name,
    fullyQualifiedName: SERVICE_FQN,
  },
  sourceConfig: {
    config: { type: 'StorageMetadata', defaultManifest: INITIAL_MANIFEST },
  },
  airflowConfig: { scheduleInterval: '0 0 * * *' },
  loggerLevel: 'INFO',
  deployed: true,
  enabled: true,
} as IngestionPipeline;

const writes: string[] = [];

const serveStorage = () => {
  writes.length = 0;
  worker.use(
    http.get(`/api/v1/services/storageServices/name/${SERVICE_FQN}`, () =>
      HttpResponse.json(service)
    ),
    http.get('/api/v1/services/ingestionPipelines/name/:fqn', () =>
      HttpResponse.json(pipeline)
    ),
    http.post('/api/v1/services/ingestionPipelines', ({ request }) => {
      writes.push(`${request.method} ${request.url}`);

      return HttpResponse.json(pipeline, { status: 201 });
    }),
    http.patch('/api/v1/services/ingestionPipelines/:id', ({ request }) => {
      writes.push(`${request.method} ${request.url}`);

      return HttpResponse.json(pipeline);
    })
  );
};

const manifestWidget = () => page.getByCSS('.manifest-json-widget');
const editorContent = () => page.getByCSS('.manifest-json-widget .cm-content');
const nextButton = () => page.getByTestId('next-button');
const schedule = () => page.getByTestId('schedular-schedule');

const openMetadataEditForm = async () => {
  serveStorage();
  await renderApp(
    `/service/storageServices/${SERVICE_FQN}/edit-ingestion/${encodeURIComponent(
      PIPELINE_FQN
    )}/metadata`
  );

  await expect
    .element(manifestWidget(), { timeout: scaled(60_000) })
    .toHaveTextContent('pw-initial');
};

const openAutoClassificationForm = async () => {
  serveStorage();
  await renderApp(
    `/service/storageServices/${SERVICE_FQN}/add-ingestion/autoClassification`
  );

  await expect
    .element(page.getByTestId('ingestion-section-advanced-toggle'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await userEvent.click(page.getByTestId('ingestion-section-advanced-toggle'));
};

const expectBlockedThenAdvances = async (
  id: string,
  invalid: string,
  errorText: string,
  valid: string
) => {
  const field = page.getByCSS(`[id="root/${id}"]`);

  await userEvent.fill(field, invalid);
  await userEvent.click(nextButton());

  await expect.element(page.getByText(errorText)).toBeVisible();
  await expect
    .element(page.getByTestId('add-ingestion-container'))
    .toBeVisible();
  await expect.element(schedule()).not.toBeInTheDocument();

  await networkIdle();

  expect(writes).toEqual([]);

  await userEvent.fill(field, valid);

  await expect.element(page.getByText(errorText)).not.toBeInTheDocument();

  await userEvent.click(nextButton());

  await expect.element(schedule()).toBeVisible();

  await networkIdle();

  expect(writes).toEqual([]);
};

describe('Storage metadata agent form', suiteTimeout(150_000), () => {
  afterEach(() => cleanup());

  it('manifest editor is full width, clears cleanly and keeps caret stable', async () => {
    await openMetadataEditForm();

    const widgetBox = manifestWidget().element().getBoundingClientRect();
    const containerBox = page
      .getByTestId('add-ingestion-container')
      .element()
      .getBoundingClientRect();

    // A half-width grid cell sits near ~0.5; a full-row field is well above.
    expect(widgetBox.width / containerBox.width).toBeGreaterThan(0.7);

    await userEvent.fill(editorContent(), '');

    // CodeMirror renders the placeholder only while the document is empty, so
    // its presence proves the value cleared instead of reverting to the sample.
    const placeholder = page.getByCSS('.manifest-json-widget .cm-placeholder');

    await expect.element(placeholder).toBeInTheDocument();

    const style = getComputedStyle(placeholder.element());

    expect(style.whiteSpace).toBe('pre-wrap');
    expect(style.color).toBe('rgb(113, 118, 128)');

    const placeholderText = placeholder.element().textContent ?? '';

    expect(placeholderText).toContain('containerName');
    expect(placeholderText.split('\n').length).toBeGreaterThan(5);

    // The empty editor keeps its height so the multi-line sample stays visible.
    expect(
      page
        .getByCSS('.manifest-json-widget .cm-editor')
        .element()
        .getBoundingClientRect().height
    ).toBeGreaterThan(150);

    // fill inserts text without keydown, so autoCloseBrackets does not add a pair.
    await userEvent.fill(editorContent(), '{"x":1,"y":2}');

    // Live auto-format would re-indent this to 4 lines on every keystroke.
    await expect
      .poll(() => page.getByCSS('.manifest-json-widget .cm-line').all().length)
      .toBe(1);
    await expect.element(editorContent()).toHaveTextContent('{"x":1,"y":2}');
  });

  it('auto-close keeps the caret between the inserted pair', async () => {
    await openMetadataEditForm();

    await userEvent.fill(editorContent(), '');

    await expect
      .element(page.getByCSS('.manifest-json-widget .cm-placeholder'))
      .toBeInTheDocument();

    // `{` auto-inserts `}` with the caret between them; before the fix the
    // caret jumped to the end and the next character landed outside (`{}x`).
    await userEvent.keyboard('{{');
    await userEvent.keyboard('x');

    await expect.poll(() => editorContent().element().textContent).toBe('{x}');
  });

  it('confidence field rejects values outside 0-100 and blocks next step', async () => {
    await openAutoClassificationForm();
    await expectBlockedThenAdvances(
      'confidence',
      '1000',
      'Confidence must be less than or equal to 100',
      '80'
    );
  });

  it('sampleDataCount rejects non-positive values and blocks next step', async () => {
    await openAutoClassificationForm();
    await expectBlockedThenAdvances(
      'sampleDataCount',
      '-1',
      'Sample Data Count must be greater than 1',
      '50'
    );
  });
});
