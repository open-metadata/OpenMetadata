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
 * The profiler agent's create form (`/service/databaseServices/<name>/add-ingestion/profiler`):
 * what the profile sample config and the partition detection switch send in
 * the create body.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateIngestionPipeline } from '../../../../generated/api/services/ingestionPipelines/createIngestionPipeline';
import {
  ConfigType,
  DatabaseService,
  DatabaseServiceType,
} from '../../../../generated/entity/services/databaseService';
import { makeDatabaseService } from '../../fixtures/services';
import { worker } from '../../msw';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const MYSQL: DatabaseService = {
  ...makeDatabaseService(),
  connection: {
    config: {
      type: ConfigType.Mysql,
      hostPort: 'localhost:3306',
      username: 'user',
    },
  },
};

/** The server fills in `supportsAutoPartitionDetection` from the Postgres connection schema. */
const POSTGRES: DatabaseService = {
  ...makeDatabaseService(),
  name: 'pw_postgres_service',
  fullyQualifiedName: 'pw_postgres_service',
  serviceType: DatabaseServiceType.Postgres,
  connection: {
    config: {
      type: ConfigType.Postgres,
      hostPort: 'localhost:5432',
      username: 'user',
      supportsAutoPartitionDetection: true,
    },
  },
};

type SampleConfig = {
  sampleConfigType?: string;
  config?: Record<string, unknown>;
};

/**
 * Serves the service the form is for and records each create body; the
 * created pipeline is then deployed.
 */
const serveForm = (service: DatabaseService) => {
  const created: CreateIngestionPipeline[] = [];
  worker.use(
    http.get('/api/v1/services/databaseServices/name/:fqn', () =>
      HttpResponse.json(service)
    ),
    http.post('/api/v1/services/ingestionPipelines', async ({ request }) => {
      const body = (await request.json()) as CreateIngestionPipeline;
      created.push(body);

      return HttpResponse.json({
        ...body,
        id: '3d4b5c6e-0000-4000-8000-0000000000a1',
        fullyQualifiedName: `${service.name}.${body.name}`,
      });
    }),
    http.post('/api/v1/services/ingestionPipelines/deploy/:id', () =>
      HttpResponse.json({ code: 200 })
    )
  );

  return created;
};

const byTestId = (id: string) => page.getByTestId(id);

/** Opens the form for `service` with its advanced section expanded. */
const openForm = async (service: DatabaseService) => {
  const created = serveForm(service);
  await renderApp(
    `/service/databaseServices/${service.name}/add-ingestion/profiler`
  );

  await expect
    .element(byTestId('ingestion-section-advanced'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await userEvent.click(byTestId('ingestion-section-advanced'));

  await expect.element(byTestId('sample-config-type-select')).toBeVisible();

  return created;
};

const choose = async (select: string, option: string) => {
  await userEvent.click(byTestId(select).getByRole('button'));
  await userEvent.click(
    page.getByRole('option', { name: option, exact: true })
  );
};

const selectSampleConfigType = (type: 'Static' | 'Dynamic') =>
  choose('sample-config-type-select', type);

const fillNumber = (id: string, value: string) =>
  userEvent.fill(byTestId(id).getByRole('spinbutton'), value);

const addThreshold = async (
  index: number,
  rowCountThreshold: string,
  profileSample: string
) => {
  await userEvent.click(byTestId('add-threshold-btn'));
  await fillNumber(`row-count-threshold-${index}`, rowCountThreshold);
  await fillNumber(`profile-sample-${index}`, profileSample);
};

/** Next, On Demand, Add & Deploy; returns the create body. */
const submit = async (created: CreateIngestionPipeline[]) => {
  await userEvent.click(byTestId('next-button'));

  await expect.element(byTestId('schedule-interval-container')).toBeVisible();

  await userEvent.click(byTestId('schedular-on-demand'));
  await userEvent.click(byTestId('next-button'));

  await expect.poll(() => created).toHaveLength(1);

  return created[0];
};

const sampleConfigOf = (body: CreateIngestionPipeline) =>
  (body.sourceConfig.config as { profileSampleConfig?: SampleConfig })
    .profileSampleConfig;

describe(
  'Profiler ingestion form › profile sample config',
  suiteTimeout(150_000),
  () => {
    test('STATIC sends profileSample and no DYNAMIC keys', async () => {
      const created = await openForm(MYSQL);
      await selectSampleConfigType('Static');
      await fillNumber('profile-sample-input', '10');

      const sample = sampleConfigOf(await submit(created));

      // PERCENTAGE is the sample type's default.
      expect(sample).toEqual({
        sampleConfigType: 'STATIC',
        config: { profileSample: 10, profileSampleType: 'PERCENTAGE' },
      });
    });

    test('STATIC sends all three static-only fields', async () => {
      const created = await openForm(MYSQL);
      await selectSampleConfigType('Static');
      await fillNumber('profile-sample-input', '25');
      await choose('profile-sample-type-select', 'Rows');
      await choose('sampling-method-type-select', 'SYSTEM');

      const sample = sampleConfigOf(await submit(created));

      expect(sample).toEqual({
        sampleConfigType: 'STATIC',
        config: {
          profileSample: 25,
          profileSampleType: 'ROWS',
          samplingMethodType: 'SYSTEM',
        },
      });
    });

    test('DYNAMIC with smart sampling on sends only the DYNAMIC keys', async () => {
      const created = await openForm(MYSQL);
      await selectSampleConfigType('Dynamic');

      await expect.element(byTestId('smart-sampling-toggle')).toBeVisible();

      expect(byTestId('add-threshold-btn').query()).toBeNull();

      const sample = sampleConfigOf(await submit(created));

      // RJSF 6 no longer fills an optional array that has no default, so the
      // untouched config sends no thresholds rather than an empty list.
      expect(sample).toEqual({
        sampleConfigType: 'DYNAMIC',
        config: { smartSampling: true },
      });
    });

    test('DYNAMIC with smart sampling off sends the thresholds', async () => {
      const created = await openForm(MYSQL);
      await selectSampleConfigType('Dynamic');
      await userEvent.click(byTestId('smart-sampling-toggle'));
      await addThreshold(0, '1000000', '10');
      await addThreshold(1, '500000', '25');

      const sample = sampleConfigOf(await submit(created));

      expect(sample?.sampleConfigType).toBe('DYNAMIC');
      expect(sample?.config?.smartSampling).toBe(false);
      expect(sample?.config).not.toHaveProperty('profileSample');
      expect(sample?.config?.thresholds).toEqual([
        expect.objectContaining({
          rowCountThreshold: 1000000,
          profileSample: 10,
        }),
        expect.objectContaining({
          rowCountThreshold: 500000,
          profileSample: 25,
        }),
      ]);
    });

    test('removing a threshold drops only that row', async () => {
      const created = await openForm(MYSQL);
      await selectSampleConfigType('Dynamic');
      await userEvent.click(byTestId('smart-sampling-toggle'));
      await addThreshold(0, '1000000', '10');
      await addThreshold(1, '500000', '25');
      await addThreshold(2, '100000', '50');
      await userEvent.click(byTestId('remove-threshold-1'));

      const sample = sampleConfigOf(await submit(created));

      expect(sample?.config?.thresholds).toEqual([
        expect.objectContaining({
          rowCountThreshold: 1000000,
          profileSample: 10,
        }),
        expect.objectContaining({
          rowCountThreshold: 100000,
          profileSample: 50,
        }),
      ]);
    });

    test('DYNAMIC → STATIC leaks no smart sampling or thresholds', async () => {
      const created = await openForm(MYSQL);
      await selectSampleConfigType('Dynamic');

      await expect.element(byTestId('smart-sampling-toggle')).toBeVisible();

      await selectSampleConfigType('Static');
      await fillNumber('profile-sample-input', '40');

      const sample = sampleConfigOf(await submit(created));

      expect(sample).toEqual({
        sampleConfigType: 'STATIC',
        config: { profileSample: 40, profileSampleType: 'PERCENTAGE' },
      });
    });

    test('STATIC → DYNAMIC leaks no static-only fields', async () => {
      const created = await openForm(MYSQL);
      await selectSampleConfigType('Static');
      await fillNumber('profile-sample-input', '70');
      await choose('profile-sample-type-select', 'Percentage');
      await selectSampleConfigType('Dynamic');

      await expect.element(byTestId('smart-sampling-toggle')).toBeVisible();

      const sample = sampleConfigOf(await submit(created));

      expect(sample).toEqual({
        sampleConfigType: 'DYNAMIC',
        config: { smartSampling: true, thresholds: [] },
      });
    });
  }
);

describe(
  'Profiler ingestion form › automatic partition detection',
  suiteTimeout(150_000),
  () => {
    const partitionSwitch = () =>
      page.getByRole('switch', {
        name: 'Enable Auto Partition Detection',
        exact: true,
      });

    test('is hidden for a service that does not support it', async () => {
      await openForm(MYSQL);

      expect(partitionSwitch().query()).toBeNull();
    });

    test('is on by default for a supported service, and turning it off is in the create body', async () => {
      const created = await openForm(POSTGRES);

      await expect.element(partitionSwitch()).toBeChecked();

      // The switch input is visually hidden; keyboard it as a user would.
      (partitionSwitch().element() as HTMLElement).focus();
      await userEvent.keyboard(' ');

      await expect.element(partitionSwitch()).not.toBeChecked();

      const body = await submit(created);

      expect(body.sourceConfig.config).toMatchObject({
        enableAutoPartitionDetection: false,
      });
    });
  }
);
