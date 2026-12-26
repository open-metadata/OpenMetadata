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

import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { ServiceCategory } from '../../../../../enums/service.enum';
import { PipelineType } from '../../../../../generated/api/services/ingestionPipelines/createIngestionPipeline';
import { DatabaseServiceType } from '../../../../../generated/entity/services/databaseService';
import {
  IngestionWorkflowData,
  IngestionWorkflowFormProps,
} from '../../../../../interface/service.interface';
import profilerConfigurationClassBase from '../../../../../pages/ProfilerConfigurationPage/ProfilerConfigurationClassBase';
import IngestionWorkflowForm from './IngestionWorkflowForm';

beforeEach(() => {
  globalThis.HTMLElement.prototype.scrollIntoView = jest.fn();
});

const DBT_WORKFLOW_DATA = {
  name: 'dbt_agent',
  type: 'DBT',
  dbtConfigSource: {
    dbtConfigType: 'local',
    dbtManifestFilePath: '/dbt/manifest.json',
  },
  catalogMapping: { bq_catalog: 'my-gcp-project' },
} as unknown as IngestionWorkflowData;

const renderDbtForm = (
  onChange = jest.fn(),
  onSubmit = jest.fn(),
  workflowData = DBT_WORKFLOW_DATA
) =>
  render(
    <IngestionWorkflowForm
      okText="Submit"
      pipeLineType={PipelineType.Dbt}
      serviceCategory={ServiceCategory.DATABASE_SERVICES}
      workflowData={workflowData}
      onCancel={jest.fn()}
      onChange={onChange}
      onFocus={jest.fn()}
      onSubmit={onSubmit}
    />
  );

describe('IngestionWorkflowForm processing-engine extension', () => {
  beforeEach(() => {
    jest
      .spyOn(profilerConfigurationClassBase, 'getSparkAgentField')
      .mockImplementation((serviceType) =>
        serviceType === DatabaseServiceType.Mysql
          ? ({ formData }) => (
              <div data-testid="processing-engine-selector">
                {formData?.id ?? 'Native'}
              </div>
            )
          : undefined
      );
  });

  afterEach(() => {
    jest.restoreAllMocks();
  });

  const renderProfilerForm = (
    serviceType: DatabaseServiceType,
    workflowData: IngestionWorkflowData,
    onSubmit = jest.fn()
  ) =>
    render(
      <IngestionWorkflowForm
        pipeLineType={PipelineType.Profiler}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        serviceData={{ name: 'my_service', serviceType }}
        workflowData={workflowData}
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

  it.each([
    DatabaseServiceType.BigQuery,
    DatabaseServiceType.Snowflake,
    DatabaseServiceType.Databricks,
    DatabaseServiceType.UnityCatalog,
    DatabaseServiceType.Redshift,
    DatabaseServiceType.Exasol,
  ])('saves system history scope for %s', async (serviceType) => {
    const onSubmit = jest.fn();
    const isBigQuery = serviceType === DatabaseServiceType.BigQuery;
    const { container } = renderProfilerForm(
      serviceType,
      {
        name: 'history',
        type: 'Profiler',
        metrics: ['rowCount'],
        systemMetricsJobProjectIds: ['project-b'],
      } as IngestionWorkflowData,
      onSubmit
    );
    fireEvent.click(
      await screen.findByRole('button', { name: /label.scope-and-behaviour/ })
    );
    const days = container.querySelector<HTMLInputElement>(
      '[id="root/systemMetricsLookbackDays"]'
    );

    expect(screen.getByTestId('ingestion-section-scope')).toContainElement(
      days
    );
    expect(days).toBeEnabled();
    expect(days).toHaveValue(2);

    fireEvent.change(days as HTMLInputElement, { target: { value: '14' } });
    if (isBigQuery) {
      expect(await screen.findByText('project-b')).toBeInTheDocument();
      expect(
        within(
          screen.getByTestId(
            'workflow-array-field-root/systemMetricsJobProjectIds'
          )
        ).getByRole('combobox')
      ).toBeEnabled();
    } else {
      expect(
        container.querySelector(
          '[data-field-name="systemMetricsJobProjectIds"]'
        )
      ).toBeNull();
    }
    fireEvent.click(screen.getByTestId('submit-btn'));
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    expect(onSubmit.mock.lastCall[0].metrics).toEqual(['rowCount']);
    expect(onSubmit.mock.lastCall[0].systemMetricsLookbackDays).toBe(14);

    if (isBigQuery) {
      expect(onSubmit.mock.lastCall[0].systemMetricsJobProjectIds).toEqual([
        'project-b',
      ]);
    } else {
      expect(onSubmit.mock.lastCall[0]).not.toHaveProperty(
        'systemMetricsJobProjectIds'
      );
    }
  });

  it('omits history settings on unsupported databases', async () => {
    const serviceType = DatabaseServiceType.Postgres;
    const onSubmit = jest.fn();
    const { container } = renderProfilerForm(
      serviceType,
      {
        name: 'history',
        type: 'Profiler',
        metrics: ['system'],
        systemMetricsLookbackDays: 7,
        systemMetricsJobProjectIds: ['project-b'],
      } as IngestionWorkflowData,
      onSubmit
    );
    fireEvent.click(
      await screen.findByRole('button', { name: /label.scope-and-behaviour/ })
    );

    expect(
      container.querySelector('[id="root/systemMetricsLookbackDays"]')
    ).toBeNull();
    expect(
      container.querySelector('[data-field-name="systemMetricsJobProjectIds"]')
    ).toBeNull();

    fireEvent.click(screen.getByTestId('submit-btn'));
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    expect(onSubmit.mock.lastCall[0]).not.toHaveProperty(
      'systemMetricsLookbackDays'
    );
    expect(onSubmit.mock.lastCall[0]).not.toHaveProperty(
      'systemMetricsJobProjectIds'
    );
  });

  it('retains the history settings when system is removed', async () => {
    const onSubmit = jest.fn();
    renderProfilerForm(
      DatabaseServiceType.BigQuery,
      {
        name: 'history',
        type: 'Profiler',
        metrics: ['rowCount', 'system'],
        systemMetricsLookbackDays: 7,
        systemMetricsJobProjectIds: ['project-b'],
      } as IngestionWorkflowData,
      onSubmit
    );
    const metrics = await screen.findByTestId(
      'workflow-array-field-root/metrics'
    );

    expect(await screen.findByText('project-b')).toBeInTheDocument();

    const systemChip = within(metrics)
      .getByText('system')
      .closest<HTMLElement>('[data-testid="autocomplete-selected-item"]');

    expect(systemChip).toBeInTheDocument();

    fireEvent.click(
      within(systemChip as HTMLElement).getByRole('button', { name: /remove/i })
    );
    await waitFor(() =>
      expect(within(metrics).queryByText('system')).toBeNull()
    );

    expect(screen.getByText('project-b')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('submit-btn'));
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    expect(onSubmit.mock.lastCall[0]).toMatchObject({
      metrics: ['rowCount'],
      systemMetricsLookbackDays: 7,
      systemMetricsJobProjectIds: ['project-b'],
    });
  });

  it.each([DatabaseServiceType.BigQuery, DatabaseServiceType.Redshift])(
    'submits Native profiling with no engine panel for %s',
    async (serviceType) => {
      const onSubmit = jest.fn();
      renderProfilerForm(
        serviceType,
        {
          name: 'my_profiler',
          type: 'Profiler',
          processingEngine: { type: 'Native' },
          rootProcessingEngine: undefined,
        } as IngestionWorkflowData,
        onSubmit
      );

      const submit = await screen.findByTestId('submit-btn');

      expect(
        screen.queryByTestId('processing-engine-selector')
      ).not.toBeInTheDocument();
      expect(screen.queryByText('Processing Engine')).not.toBeInTheDocument();

      await act(async () => {
        fireEvent.click(submit);
      });

      await waitFor(() => expect(onSubmit).toHaveBeenCalled());

      expect(onSubmit.mock.lastCall[0]).toEqual(
        expect.objectContaining({ processingEngine: { type: 'Native' } })
      );
      expect(onSubmit.mock.lastCall[0].rootProcessingEngine).toBeUndefined();
    }
  );

  it('renders and submits a saved supported engine reference', async () => {
    const onSubmit = jest.fn();
    const engine = { type: 'ingestionRunner', id: 'engine-1' };
    renderProfilerForm(
      DatabaseServiceType.Mysql,
      {
        name: 'my_profiler',
        type: 'Profiler',
        rootProcessingEngine: engine,
      } as IngestionWorkflowData,
      onSubmit
    );

    expect(
      await screen.findByTestId('processing-engine-selector')
    ).toHaveTextContent('engine-1');

    await act(async () => {
      fireEvent.click(screen.getByTestId('submit-btn'));
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    expect(onSubmit.mock.lastCall[0].rootProcessingEngine).toEqual(engine);
  });

  it('updates both the schema and field when the connector changes', async () => {
    const formFor = (serviceType: DatabaseServiceType) => (
      <IngestionWorkflowForm
        pipeLineType={PipelineType.Profiler}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        serviceData={{ name: 'my_service', serviceType }}
        workflowData={{ name: 'my_profiler' }}
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={jest.fn()}
      />
    );
    const { rerender } = render(formFor(DatabaseServiceType.BigQuery));
    await screen.findByTestId('submit-btn');

    expect(
      screen.queryByTestId('processing-engine-selector')
    ).not.toBeInTheDocument();

    rerender(formFor(DatabaseServiceType.Mysql));

    expect(
      await screen.findByTestId('processing-engine-selector')
    ).toBeInTheDocument();

    rerender(formFor(DatabaseServiceType.BigQuery));

    await waitFor(() =>
      expect(
        screen.queryByTestId('processing-engine-selector')
      ).not.toBeInTheDocument()
    );

    expect(screen.queryByText('Processing Engine')).not.toBeInTheDocument();
  });
});

describe('IngestionWorkflowForm dbt schema metadata', () => {
  it('defaults to off and preserves the enabled option when reopened', async () => {
    const onSubmit = jest.fn();
    const { container, unmount } = renderDbtForm(jest.fn(), onSubmit);
    const toggleName = 'Include dbt Source Schema Metadata';
    const toggle = await screen.findByRole('switch', { name: toggleName });

    expect(toggle).not.toBeChecked();

    await act(async () => {
      fireEvent.click(toggle);
    });
    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));

    const [savedWorkflow] = onSubmit.mock.calls[0];

    expect(savedWorkflow).toMatchObject({
      catalogMapping: DBT_WORKFLOW_DATA.catalogMapping,
      dbtConfigSource: DBT_WORKFLOW_DATA.dbtConfigSource,
      includeSchemaMetadata: true,
    });

    unmount();
    renderDbtForm(jest.fn(), jest.fn(), savedWorkflow);

    expect(
      await screen.findByRole('switch', { name: toggleName })
    ).toBeChecked();
    expect(screen.getByDisplayValue('my-gcp-project')).toBeInTheDocument();
  });
});

describe('IngestionWorkflowForm dbt catalogMapping', () => {
  it('renders the catalog mapping under its own title with the saved entries', async () => {
    renderDbtForm();

    expect(await screen.findByText('Catalog Mapping')).toBeInTheDocument();
    expect(screen.getByDisplayValue('bq_catalog')).toBeInTheDocument();
    expect(screen.getByDisplayValue('my-gcp-project')).toBeInTheDocument();
    // the key is the editable input beside the value, not a label above it
    expect(screen.queryByText('bq_catalog')).not.toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'bq_catalog' })).toHaveValue(
      'my-gcp-project'
    );
    expect(screen.getByRole('textbox', { name: 'label.key' })).toHaveValue(
      'bq_catalog'
    );
  });

  it('adds a catalog entry to the workflow data', async () => {
    const onChange = jest.fn();
    renderDbtForm(onChange);
    await screen.findByText('Catalog Mapping');

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.add-entity' }));
    });

    await waitFor(() => expect(onChange).toHaveBeenCalled());
    const { catalogMapping } = onChange.mock.calls.at(-1)[0];

    expect(catalogMapping).toEqual(
      expect.objectContaining({ bq_catalog: 'my-gcp-project' })
    );
    expect(Object.keys(catalogMapping)).toHaveLength(2);
    // RJSF's visible default, so an untouched row is noticed before it is saved
    expect(catalogMapping.newKey).toBe('New Value');
  });

  it('saves the catalog mapping without a row that was added but never filled in', async () => {
    const onSubmit = jest.fn();
    const { container } = renderDbtForm(jest.fn(), onSubmit);
    await screen.findByText('Catalog Mapping');

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.add-entity' }));
    });
    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    expect(onSubmit.mock.calls[0][0].catalogMapping).toEqual({
      bq_catalog: 'my-gcp-project',
    });
  });
});

// Pre-seeding `database` with a real object value selects the object branch of
// the field's anyOf (string | object) so the map's Add button renders, without
// having to drive the anyOf Select dropdown. RJSF selects the string branch for
// an empty `{}`, so a non-empty value is required to reach the map branch.
const METADATA_WORKFLOW_DATA = {
  name: 'metadata-agent',
  type: 'DatabaseMetadata',
  ownerConfig: {
    enableInheritance: true,
    database: { existing_db: 'some-team' },
  },
} as unknown as IngestionWorkflowData;

const renderMetadataForm = (onChange = jest.fn(), onSubmit = jest.fn()) =>
  render(
    <IngestionWorkflowForm
      okText="Submit"
      pipeLineType={PipelineType.Metadata}
      serviceCategory={ServiceCategory.DATABASE_SERVICES}
      workflowData={METADATA_WORKFLOW_DATA}
      onCancel={jest.fn()}
      onChange={onChange}
      onFocus={jest.fn()}
      onSubmit={onSubmit}
    />
  );

describe('IngestionWorkflowForm ownerConfig map', () => {
  it('drops an untouched ownerConfig.database row that RJSF seeded with {}', async () => {
    const onChange = jest.fn();
    const onSubmit = jest.fn();
    const { container } = renderMetadataForm(onChange, onSubmit);

    const addBtn = await screen.findByRole('button', {
      name: 'label.add-entity',
    });
    await act(async () => {
      fireEvent.click(addBtn);
    });

    await waitFor(() => expect(onChange).toHaveBeenCalled());
    const { ownerConfig } = onChange.mock.calls.at(-1)[0];

    // RJSF seeds the untouched row as { newKey: {} } — the type-less anyOf default
    expect(ownerConfig.database).toEqual(
      expect.objectContaining({ newKey: {} })
    );

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    // formatAdditionalProperties drops the untouched {} row before submit, while
    // keeping the pre-existing filled row.
    expect(onSubmit.mock.calls[0][0].ownerConfig.database).toEqual({
      existing_db: 'some-team',
    });
    // and no validation alert surfaces for the dropped row
    expect(container.querySelector('[role="alert"]')).not.toBeInTheDocument();
  });

  it('keeps a filled ownerConfig.database row through submit', async () => {
    const onChange = jest.fn();
    const onSubmit = jest.fn();
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.Metadata}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'metadata-agent',
            type: 'DatabaseMetadata',
            ownerConfig: {
              enableInheritance: true,
              database: { sales_db: 'sales-team' },
            },
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onChange={onChange}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

    // object branch is active for a non-empty database map
    await screen.findByRole('button', { name: 'label.add-entity' });

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    expect(onSubmit.mock.calls[0][0].ownerConfig.database).toEqual({
      sales_db: 'sales-team',
    });
  });

  it('blocks submit when a named ownerConfig.database row has no owner', async () => {
    const onSubmit = jest.fn();
    const { container } = renderMetadataForm(jest.fn(), onSubmit);

    const addBtn = await screen.findByRole('button', {
      name: 'label.add-entity',
    });
    await act(async () => {
      fireEvent.click(addBtn);
    });

    // Name the added row but leave its owner untouched (RJSF keeps the {} default)
    const keyInput = await screen.findByDisplayValue('newKey');
    await act(async () => {
      fireEvent.change(keyInput, { target: { value: 'sales_db' } });
      fireEvent.blur(keyInput);
    });

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    expect(
      await screen.findAllByText('message.field-text-is-required')
    ).not.toHaveLength(0);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('shows an error when a saved pipeline already holds a row with no owner', async () => {
    const onSubmit = jest.fn();
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.Metadata}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'metadata-agent',
            type: 'DatabaseMetadata',
            ownerConfig: {
              enableInheritance: true,
              database: { existing_db: 'some-team', sales_db: {} },
            },
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

    await screen.findByTestId('submit-btn');
    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    expect(
      await screen.findAllByText('message.field-text-is-required')
    ).not.toHaveLength(0);
    expect(onSubmit).not.toHaveBeenCalled();
  });
});

type ServiceData = IngestionWorkflowFormProps['serviceData'];

const renderProfilerForm = (serviceData: ServiceData) =>
  render(
    <IngestionWorkflowForm
      hideFooter
      pipeLineType={PipelineType.Profiler}
      serviceCategory={ServiceCategory.DATABASE_SERVICES}
      serviceData={serviceData}
      workflowData={{} as IngestionWorkflowData}
      onCancel={jest.fn()}
      onFocus={jest.fn()}
      onSubmit={jest.fn()}
    />
  );

const getAutoPartitionField = async () => {
  fireEvent.click(
    await screen.findByTestId('ingestion-section-advanced-toggle')
  );

  return (await screen.findByText('Enable Auto Partition Detection')).closest(
    '[data-field-name="enableAutoPartitionDetection"]'
  );
};

describe('IngestionWorkflowForm auto partition detection', () => {
  it('shows the setting for services that support auto partition detection', async () => {
    renderProfilerForm({
      connection: { config: { supportsAutoPartitionDetection: true } },
    } as ServiceData);

    expect(await getAutoPartitionField()).not.toHaveClass('tw:hidden');
  });

  it('hides the setting for services that do not support auto partition detection', async () => {
    renderProfilerForm({
      connection: { config: {} },
    } as ServiceData);

    expect(await getAutoPartitionField()).toHaveClass('tw:hidden');
  });
});

describe('BigQuery metadata sharding configuration', () => {
  it('renders and submits only the grouping toggle in the metadata form', async () => {
    const onSubmit = jest.fn();
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.Metadata}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        serviceData={{ name: 'demo_bigquery', serviceType: 'BigQuery' }}
        workflowData={
          {
            name: 'metadata-agent',
            type: 'DatabaseMetadata',
            shardedTables: { enabled: true },
          } as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );
    await act(async () => {
      fireEvent.click(
        await screen.findByRole('button', { name: /label.scope-and-behaviour/ })
      );
    });
    const toggle = await screen.findByRole('switch', {
      name: 'Group Sharded Tables',
    });

    expect(toggle).toBeChecked();
    expect(
      screen.queryByRole('combobox', { name: 'Exclude Patterns' })
    ).not.toBeInTheDocument();

    await act(async () => {
      fireEvent.click(toggle);
    });
    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });
    await waitFor(() => expect(onSubmit).toHaveBeenCalled());

    expect(onSubmit.mock.calls[0][0].shardedTables).toEqual({
      enabled: false,
    });
  });
});

describe('metadata sharding visibility and omitted defaults', () => {
  it.each(['BigQuery', 'Mysql'])(
    'preserves omitted settings for %s',
    async (serviceType) => {
      const onSubmit = jest.fn();
      const { container } = render(
        <IngestionWorkflowForm
          pipeLineType={PipelineType.Metadata}
          serviceCategory={ServiceCategory.DATABASE_SERVICES}
          serviceData={{ name: 'demo_service', serviceType }}
          workflowData={
            {
              name: 'metadata-agent',
              type: 'DatabaseMetadata',
            } as IngestionWorkflowData
          }
          onCancel={jest.fn()}
          onFocus={jest.fn()}
          onSubmit={onSubmit}
        />
      );
      await act(async () => {
        fireEvent.click(
          await screen.findByRole('button', {
            name: /label.scope-and-behaviour/,
          })
        );
      });
      if (serviceType === 'BigQuery') {
        expect(
          await screen.findByRole('switch', { name: 'Group Sharded Tables' })
        ).not.toBeChecked();
      } else {
        expect(
          screen.queryByRole('switch', { name: 'Group Sharded Tables' })
        ).not.toBeInTheDocument();
      }
      await act(async () => {
        fireEvent.submit(container.querySelector('form') as HTMLFormElement);
      });
      await waitFor(() => expect(onSubmit).toHaveBeenCalled());
      if (serviceType === 'BigQuery') {
        expect(onSubmit.mock.calls[0][0].shardedTables?.enabled ?? false).toBe(
          false
        );
      } else {
        expect(onSubmit.mock.calls[0][0]).not.toHaveProperty('shardedTables');
      }
    }
  );
});

describe('IngestionWorkflowForm collapsed section validation', () => {
  const renderAutoClassificationForm = (onSubmit = jest.fn()) =>
    render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.AutoClassification}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'classification-agent',
            type: 'AutoClassification',
            confidence: 150,
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

  it('blocks submit and opens the section when a collapsed field is out of range', async () => {
    const onSubmit = jest.fn();
    const { container } = renderAutoClassificationForm(onSubmit);

    await screen.findByTestId('submit-btn');

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    const error = await screen.findByText(
      'message.value-must-be-less-than-or-equal'
    );

    expect(error.closest('.tw\\:hidden')).toBeNull();
    expect(
      container
        .querySelector('[data-field-name="databaseFilterPattern"]')
        ?.closest('.tw\\:hidden')
    ).not.toBeNull();
    expect(document.activeElement?.id).toBe('root/confidence');
    expect(
      jest.mocked(HTMLElement.prototype.scrollIntoView).mock.contexts[0]
    ).toBe(document.activeElement);
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('reopens the section on a later submit after the user collapses it again', async () => {
    const onSubmit = jest.fn();
    const { container } = renderAutoClassificationForm(onSubmit);
    const form = container.querySelector('form') as HTMLFormElement;

    await screen.findByTestId('submit-btn');
    await act(async () => {
      fireEvent.submit(form);
    });
    const error = await screen.findByText(
      'message.value-must-be-less-than-or-equal'
    );

    fireEvent.click(screen.getByTestId('ingestion-section-advanced-toggle'));

    expect(error.closest('.tw\\:hidden')).not.toBeNull();

    await act(async () => {
      fireEvent.submit(form);
    });

    expect(
      screen
        .getByText('message.value-must-be-less-than-or-equal')
        .closest('.tw\\:hidden')
    ).toBeNull();
    expect(onSubmit).not.toHaveBeenCalled();
  });
});

describe('IngestionWorkflowForm field layout', () => {
  it('renders a field that is alone in its row at full width', async () => {
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.Metadata}
        serviceCategory={ServiceCategory.SEARCH_SERVICES}
        workflowData={
          {
            name: 'search-metadata-agent',
            type: 'SearchMetadata',
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={jest.fn()}
      />
    );

    await screen.findByTestId('submit-btn');

    const field = container.querySelector('[data-field-name="sampleSize"]');

    expect(field).toHaveClass('tw:w-full');
    expect(field?.parentElement).not.toHaveClass('tw:grid');
  });
});

describe('IngestionWorkflowForm auto-classification spaCy model', () => {
  it.each([
    ServiceCategory.DATABASE_SERVICES,
    ServiceCategory.STORAGE_SERVICES,
    ServiceCategory.MESSAGING_SERVICES,
  ])(
    'renders spacyModel alongside classificationLanguage for %s',
    async (serviceCategory) => {
      const { container } = render(
        <IngestionWorkflowForm
          okText="Submit"
          pipeLineType={PipelineType.AutoClassification}
          serviceCategory={serviceCategory}
          workflowData={
            {
              name: 'classification-agent',
              type: 'AutoClassification',
            } as unknown as IngestionWorkflowData
          }
          onCancel={jest.fn()}
          onFocus={jest.fn()}
          onSubmit={jest.fn()}
        />
      );

      await screen.findByTestId('submit-btn');

      const languageField = container.querySelector(
        '[data-field-name="classificationLanguage"]'
      );
      const spacyModelField = container.querySelector(
        '[data-field-name="spacyModel"]'
      );

      expect(languageField).toBeInTheDocument();
      expect(spacyModelField).toBeInTheDocument();
      expect(languageField?.parentElement).toBe(spacyModelField?.parentElement);
      expect(languageField?.parentElement).toHaveClass('tw:grid');
    }
  );

  it('submits a valid spaCy model override and omits it when cleared', async () => {
    const onSubmit = jest.fn();
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.AutoClassification}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'classification-agent',
            type: 'AutoClassification',
            classificationLanguage: 'fr',
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

    await screen.findByTestId('submit-btn');

    const spacyModelInput = container.querySelector(
      'input[id="root/spacyModel"]'
    ) as HTMLInputElement;

    expect(spacyModelInput).toBeInTheDocument();

    await act(async () => {
      fireEvent.change(spacyModelInput, {
        target: { value: 'en_core_web_trf' },
      });
    });

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));

    expect(onSubmit.mock.calls[0][0]).toEqual(
      expect.objectContaining({
        classificationLanguage: 'fr',
        spacyModel: 'en_core_web_trf',
      })
    );

    await act(async () => {
      fireEvent.change(spacyModelInput, { target: { value: '' } });
    });

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(2));

    expect(onSubmit.mock.calls[1][0].spacyModel).toBeUndefined();
  });

  it('blocks submit with an inline error when spacyModel is not a valid package name', async () => {
    const onSubmit = jest.fn();
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.AutoClassification}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'classification-agent',
            type: 'AutoClassification',
            classificationLanguage: 'fr',
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

    await screen.findByTestId('submit-btn');

    const spacyModelInput = container.querySelector(
      'input[id="root/spacyModel"]'
    ) as HTMLInputElement;

    await act(async () => {
      fireEvent.change(spacyModelInput, {
        target: { value: '../etc/passwd' },
      });
    });

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    expect(
      await screen.findByText('message.field-text-is-invalid')
    ).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('keeps spacyModel visible but disabled with helper text when classificationLanguage is any', async () => {
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.AutoClassification}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'classification-agent',
            type: 'AutoClassification',
            classificationLanguage: 'any',
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={jest.fn()}
      />
    );

    await screen.findByTestId('submit-btn');

    const spacyModelInput = container.querySelector(
      'input[id="root/spacyModel"]'
    ) as HTMLInputElement;

    expect(spacyModelInput).toBeInTheDocument();
    expect(spacyModelInput).toBeDisabled();
    expect(
      screen.getByText('message.spacy-model-disabled-for-any-language')
    ).toBeInTheDocument();
  });

  it('warns that saving clears an existing override when switching to any and preserves draft state on revert or Next', async () => {
    const onSubmit = jest.fn();
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.AutoClassification}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'classification-agent',
            type: 'AutoClassification',
            classificationLanguage: 'fr',
            spacyModel: 'en_core_web_trf',
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

    await screen.findByTestId('submit-btn');

    const selectLanguage = async (lang: string) => {
      const trigger = document.getElementById(
        'root/classificationLanguage'
      ) as HTMLElement;

      await act(async () => {
        fireEvent.click(trigger);
      });

      const option = await screen.findByTestId(`select-option-${lang}`);

      await act(async () => {
        fireEvent.click(option);
      });
    };

    const spacyModelInput = container.querySelector(
      'input[id="root/spacyModel"]'
    ) as HTMLInputElement;

    expect(spacyModelInput).toBeEnabled();
    expect(spacyModelInput.value).toBe('en_core_web_trf');

    await selectLanguage('any');

    expect(spacyModelInput).toBeDisabled();
    expect(spacyModelInput.value).toBe('en_core_web_trf');
    expect(
      screen.getByText('message.spacy-model-disabled-will-clear-on-save')
    ).toBeInTheDocument();

    await selectLanguage('fr');

    expect(spacyModelInput).toBeEnabled();
    expect(spacyModelInput.value).toBe('en_core_web_trf');
    expect(
      screen.queryByText('message.spacy-model-disabled-will-clear-on-save')
    ).not.toBeInTheDocument();

    await selectLanguage('any');

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));

    expect(onSubmit.mock.calls[0][0].classificationLanguage).toBe('any');
    expect(onSubmit.mock.calls[0][0].spacyModel).toBe('en_core_web_trf');
  });

  it('allows switching to any after an invalid spacyModel submit error and advances Next with the draft intact', async () => {
    const onSubmit = jest.fn();
    const { container } = render(
      <IngestionWorkflowForm
        okText="Submit"
        pipeLineType={PipelineType.AutoClassification}
        serviceCategory={ServiceCategory.DATABASE_SERVICES}
        workflowData={
          {
            name: 'classification-agent',
            type: 'AutoClassification',
            classificationLanguage: 'fr',
          } as unknown as IngestionWorkflowData
        }
        onCancel={jest.fn()}
        onFocus={jest.fn()}
        onSubmit={onSubmit}
      />
    );

    await screen.findByTestId('submit-btn');

    const spacyModelInput = container.querySelector(
      'input[id="root/spacyModel"]'
    ) as HTMLInputElement;

    await act(async () => {
      fireEvent.change(spacyModelInput, {
        target: { value: '../etc/passwd' },
      });
    });

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    expect(
      await screen.findByText('message.field-text-is-invalid')
    ).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();

    const trigger = document.getElementById(
      'root/classificationLanguage'
    ) as HTMLElement;

    await act(async () => {
      fireEvent.click(trigger);
    });

    const anyOption = await screen.findByTestId('select-option-any');

    await act(async () => {
      fireEvent.click(anyOption);
    });

    expect(spacyModelInput).toBeDisabled();
    expect(
      screen.queryByText('message.field-text-is-invalid')
    ).not.toBeInTheDocument();
    expect(
      screen.getByText('message.spacy-model-disabled-will-clear-on-save')
    ).toBeInTheDocument();

    await act(async () => {
      fireEvent.submit(container.querySelector('form') as HTMLFormElement);
    });

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));

    expect(onSubmit.mock.calls[0][0].classificationLanguage).toBe('any');
    expect(onSubmit.mock.calls[0][0].spacyModel).toBe('../etc/passwd');
  });
});
