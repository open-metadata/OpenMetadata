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
import type { TFunction } from 'i18next';
import { EntityType } from '../../../enums/entity.enum';
import {
  Column,
  Constraint,
  DataType,
  Table,
} from '../../../generated/entity/data/table';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
import entityUtilClassBase from '../../EntityUtilClassBase';
import {
  COLUMN_HOVER_CARD_CONFIG,
  TABLE_HOVER_CARD_CONFIG,
} from './hoverCard.configs';
import {
  getIncidentStripFact,
  getTableProfileFact,
  getTestSummaryFact,
} from './hoverCard.facts';
import type { HoverCardLiveFact, HoverCardView } from './hoverCard.types';
import {
  applyHoverCardFacts,
  getColumnHoverCardView,
  getDeletedStatus,
  getHoverCardViewFromFqn,
  getMinimalHoverCardView,
  getTableHoverCardView,
  getTierPills,
  splitTagsBySource,
} from './hoverCard.utils';

const t = ((key: string, values?: Record<string, unknown>) =>
  values ? `${key}:${JSON.stringify(values)}` : key) as unknown as TFunction;

const TABLE_FQN = 'sample_data.ecommerce_db.shopify.dim_address';

const tag = (tagFQN: string, source: TagSource): TagLabel => ({
  tagFQN,
  name: tagFQN.split('.').pop(),
  source,
  labelType: LabelType.Manual,
  state: State.Confirmed,
});

const TABLE: Table = {
  id: 'table-id',
  name: 'dim_address',
  fullyQualifiedName: TABLE_FQN,
  columns: [],
  description: 'One row per customer shipping address.',
  owners: [{ id: 'u1', type: 'user', name: 'aaron' }],
  tags: [
    tag('PII.Sensitive', TagSource.Classification),
    tag('Business.Customer', TagSource.Glossary),
  ],
  domains: [{ id: 'd1', type: 'domain', name: 'Sales' }],
};

describe('the hover-card registry', () => {
  it.each([
    [EntityType.TABLE, TABLE_HOVER_CARD_CONFIG],
    [EntityType.TABLE_COLUMN, COLUMN_HOVER_CARD_CONFIG],
  ])('loads the %s config', async (entityType, config) => {
    await expect(
      entityUtilClassBase.getHoverCardConfig(entityType)
    ).resolves.toBe(config);
  });

  it.each(['notAnEntityType', 'constructor', 'toString'])(
    'has no config for %s, so it gets the minimal card',
    async (entityType) => {
      await expect(
        entityUtilClassBase.getHoverCardConfig(entityType)
      ).resolves.toBeUndefined();
    }
  );

  it('gives an unlisted type, including an Object prototype key, the service family', () => {
    expect(entityUtilClassBase.getHoverCardFamily('constructor')).toBe(
      'service'
    );
  });
});

describe('getHoverCardFamily', () => {
  it.each([
    [EntityType.TABLE, 'data'],
    [EntityType.GLOSSARY_TERM, 'governance'],
    [EntityType.USER, 'people'],
    [EntityType.TEST_CASE, 'quality'],
    [EntityType.MLMODEL, 'data'],
    [EntityType.WORKSHEET, 'data'],
    [EntityType.BOT, 'ai'],
    [EntityType.APPLICATION, 'app'],
    [EntityType.DATABASE_SERVICE, 'service'],
  ])('gives %s the %s family', (entityType, family) => {
    expect(entityUtilClassBase.getHoverCardFamily(entityType)).toBe(family);
  });
});

describe('getHoverCardViewFromFqn', () => {
  it('takes the title and path from the FQN', () => {
    expect(getHoverCardViewFromFqn(EntityType.TABLE, TABLE_FQN)).toEqual(
      expect.objectContaining({
        entityType: EntityType.TABLE,
        title: 'dim_address',
        path: ['sample_data', 'ecommerce_db', 'shopify'],
        pills: [],
        rows: [],
      })
    );
  });

  it('names the type, not the stateId, for an incident', () => {
    expect(
      getHoverCardViewFromFqn(
        EntityType.INCIDENT,
        '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0440'
      )
    ).toEqual(expect.objectContaining({ title: 'label.incident', path: [] }));
  });

  it('keeps quoted FQN parts together', () => {
    expect(
      getHoverCardViewFromFqn(EntityType.TABLE, 'svc.db."a.b".tbl').path
    ).toEqual(['svc', 'db', 'a.b']);
  });

  it.each([EntityType.USER, EntityType.TEAM, EntityType.BOT])(
    'never splits a %s name at its dots',
    (entityType) => {
      expect(getHoverCardViewFromFqn(entityType, 'john.doe')).toEqual(
        expect.objectContaining({ title: 'john.doe', path: [] })
      );
      expect(getHoverCardViewFromFqn(entityType, '"john.doe"')).toEqual(
        expect.objectContaining({ title: 'john.doe', path: [] })
      );
    }
  );
});

describe('splitTagsBySource', () => {
  it('separates glossary terms from classification tags', () => {
    const { classification, glossary } = splitTagsBySource(TABLE.tags);

    expect(classification.map((item) => item.tagFQN)).toEqual([
      'PII.Sensitive',
    ]);
    expect(glossary.map((item) => item.tagFQN)).toEqual(['Business.Customer']);
  });
});

describe('tier', () => {
  const tags = [
    tag('Tier.Tier1', TagSource.Classification),
    tag('PII.Sensitive', TagSource.Classification),
  ];

  it('keeps the tier out of the classification tags', () => {
    const { classification, tier } = splitTagsBySource(tags);

    expect(classification.map((item) => item.tagFQN)).toEqual([
      'PII.Sensitive',
    ]);
    expect(tier?.tagFQN).toBe('Tier.Tier1');
  });

  it('shows the tier as a pill naming its tag, and no pill without one', () => {
    expect(getTierPills(tags, t)).toEqual([
      {
        id: 'tier',
        label: 'label.tier',
        value: 'Tier1',
        linksTo: { type: EntityType.TAG, fqn: 'Tier.Tier1' },
      },
    ]);
    expect(
      getTierPills([tag('PII.Sensitive', TagSource.Classification)], t)
    ).toEqual([]);
    expect(getTierPills(undefined, t)).toEqual([]);
  });

  it('puts the tier pill on the table card and the tier outside its Tags row', () => {
    const view = getTableHoverCardView(
      {
        ...TABLE,
        tags: [
          ...(TABLE.tags ?? []),
          tag('Tier.Tier2', TagSource.Classification),
        ],
      },
      TABLE_FQN,
      t,
      EntityType.TABLE
    );
    const tagsRow = view.rows.find((row) => row.id === 'tags');

    expect(view.pills[0]).toEqual({
      id: 'tier',
      label: 'label.tier',
      value: 'Tier2',
      linksTo: { type: EntityType.TAG, fqn: 'Tier.Tier2' },
    });
    expect(
      tagsRow?.kind === 'tags' && tagsRow.tags.map((item) => item.tagFQN)
    ).toEqual(['PII.Sensitive']);
  });
});

describe('getIncidentStripFact', () => {
  const incident = (
    status: TestCaseResolutionStatusTypes,
    severity?: Severities,
    timestamp = 1,
    assignee?: string
  ): TestCaseResolutionStatus => ({
    stateId: `${status}-${severity}-${timestamp}`,
    testCaseResolutionStatusType: status,
    severity,
    timestamp,
    testCaseResolutionStatusDetails: assignee
      ? {
          assignee: {
            id: assignee,
            type: 'user',
            name: assignee,
            displayName: assignee,
          },
        }
      : undefined,
  });

  it('shows the most severe open incident, ignoring resolved ones', () => {
    expect(
      getIncidentStripFact(
        [
          incident(TestCaseResolutionStatusTypes.New, Severities.Severity5),
          incident(
            TestCaseResolutionStatusTypes.Resolved,
            Severities.Severity1
          ),
          incident(
            TestCaseResolutionStatusTypes.Assigned,
            Severities.Severity3,
            1,
            'Aaron Johnson'
          ),
        ],
        t
      ).strip
    ).toEqual({
      tone: 'error',
      label:
        'label.incident · label.assigned · label.severity 3 · Aaron Johnson',
    });
  });

  it('breaks a severity tie by the most recent', () => {
    expect(
      getIncidentStripFact(
        [
          incident(TestCaseResolutionStatusTypes.New, Severities.Severity2, 1),
          incident(TestCaseResolutionStatusTypes.ACK, Severities.Severity2, 9),
        ],
        t
      ).strip?.label
    ).toBe('label.incident · label.acknowledged · label.severity 2');
  });

  it('ranks an incident without a severity last and leaves out what it lacks', () => {
    expect(
      getIncidentStripFact([incident(TestCaseResolutionStatusTypes.New)], t)
        .strip?.label
    ).toBe('label.incident · label.new');
  });

  it('shows no strip when every incident is resolved', () => {
    expect(
      getIncidentStripFact(
        [
          incident(
            TestCaseResolutionStatusTypes.Resolved,
            Severities.Severity1
          ),
        ],
        t
      ).strip
    ).toBeUndefined();
    expect(getIncidentStripFact([], t).strip).toBeUndefined();
  });
});

describe('getDeletedStatus', () => {
  it('marks a soft-deleted entity with when it was deleted', () => {
    expect(getDeletedStatus({ deleted: true, updatedAt: 42 })).toEqual({
      status: 'deleted',
      time: 42,
    });
    expect(getDeletedStatus({ deleted: false })).toBeUndefined();
  });
});

describe('getTableHoverCardView', () => {
  it('puts owners first and keeps the owner row when there are none', () => {
    const view = getTableHoverCardView(
      { ...TABLE, owners: [] },
      TABLE_FQN,
      t,
      EntityType.TABLE
    );

    expect(view.rows[0]).toEqual(
      expect.objectContaining({
        kind: 'people',
        id: 'owners',
        people: [],
        showWhenEmpty: true,
      })
    );
  });

  it('maps tags, glossary terms and domains to their own rows', () => {
    const view = getTableHoverCardView(TABLE, TABLE_FQN, t, EntityType.TABLE);

    expect(view.rows.map((row) => row.id)).toEqual([
      'owners',
      'tags',
      'glossary',
      'domains',
    ]);
    expect(view.title).toBe('dim_address');
    expect(view.description).toBe(TABLE.description);
  });

  it('prefers the display name', () => {
    expect(
      getTableHoverCardView(
        { ...TABLE, displayName: 'Customer addresses' },
        TABLE_FQN,
        t,
        EntityType.TABLE
      ).title
    ).toBe('Customer addresses');
  });
});

describe('getMinimalHoverCardView', () => {
  it('hides an empty owner row on the minimal card', () => {
    const view = getMinimalHoverCardView(
      { name: 'Tier1' },
      EntityType.TAG,
      'Tier.Tier1',
      t
    );

    expect(view.title).toBe('Tier1');
    expect(view.path).toEqual(['Tier']);
    expect(view.rows[0]).toEqual(
      expect.objectContaining({ id: 'owners', showWhenEmpty: false })
    );
  });
});

describe('getColumnHoverCardView', () => {
  const column: Column = {
    name: 'zip',
    dataType: DataType.Varchar,
    dataTypeDisplay: 'varchar(10)',
    constraint: Constraint.NotNull,
    profile: {
      name: 'zip',
      timestamp: 1,
      nullProportion: 0.004,
      distinctCount: 8214,
    },
    tags: [tag('Business.PostalCode', TagSource.Glossary)],
  };

  it('shows the data type and constraint as badges', () => {
    const view = getColumnHoverCardView(
      column,
      `${TABLE_FQN}.zip`,
      t,
      EntityType.TABLE_COLUMN
    );

    expect(view.badges).toEqual([
      { id: 'data-type', label: 'varchar(10)', color: 'blue' },
      { id: 'constraint', label: 'label.not-null', color: 'gray' },
    ]);
    expect(view.path).toEqual([
      'sample_data',
      'ecommerce_db',
      'shopify',
      'dim_address',
    ]);
  });

  it('shows the null share and distinct count from the profile', () => {
    const view = getColumnHoverCardView(
      column,
      `${TABLE_FQN}.zip`,
      t,
      EntityType.TABLE_COLUMN
    );

    expect(view.pills).toEqual([
      { id: 'null', label: 'label.null', value: '0.4%' },
      { id: 'distinct', label: 'label.distinct', value: 8214 },
    ]);
  });

  it('leaves profile values empty, so the card hides them, when there is no profile', () => {
    const view = getColumnHoverCardView(
      { ...column, profile: undefined, constraint: undefined },
      `${TABLE_FQN}.zip`,
      t,
      EntityType.TABLE_COLUMN
    );

    expect(view.pills.map((pill) => pill.value)).toEqual([
      undefined,
      undefined,
    ]);
    expect(view.badges).toHaveLength(1);
  });
});

describe('getTestSummaryFact', () => {
  it('turns failing tests into a red status with the count', () => {
    expect(getTestSummaryFact({ failed: 2, success: 5 }, t).status).toEqual({
      status: 'error',
      label: 'label.tests-failing-count:{"count":2}',
    });
  });

  it('turns all-passing tests into a green status', () => {
    expect(getTestSummaryFact({ failed: 0, success: 5 }, t).status).toEqual({
      status: 'success',
      label: 'label.tests-passing',
    });
  });

  it('turns aborted tests amber, never green', () => {
    expect(
      getTestSummaryFact({ failed: 0, success: 4, aborted: 2 }, t).status
    ).toEqual({
      status: 'warning',
      label: 'label.tests-aborted-count:{"count":2}',
    });
  });

  it('shows no status line when no test has a result', () => {
    expect(getTestSummaryFact({ total: 0 }, t).status).toBeUndefined();
  });
});

describe('getTableProfileFact', () => {
  it('reads rows, columns and the profile time', () => {
    const pills = getTableProfileFact(
      {
        ...TABLE,
        profile: { rowCount: 14200, columnCount: 12, timestamp: Date.now() },
      },
      t
    ).pills;

    expect(pills?.map((pill) => [pill.id, pill.value])).toEqual([
      ['rows', 14200],
      ['columns', 12],
      ['last-profiled', expect.any(String)],
    ]);
  });
});

describe('applyHoverCardFacts', () => {
  const base: HoverCardView = {
    ...getHoverCardViewFromFqn(EntityType.TABLE, TABLE_FQN),
    pills: [{ id: 'own', label: 'Own', value: 1 }],
  };
  const profileFact: HoverCardLiveFact = {
    id: 'profile',
    pills: () => [{ id: 'rows', label: 'Rows' }],
    load: () => null,
  };
  const testsFact: HoverCardLiveFact = {
    id: 'tests',
    pills: () => [],
    load: () => null,
  };

  it('shows a loading fact as skeleton pills after the entity pills', () => {
    const view = applyHoverCardFacts(
      base,
      [profileFact],
      [{ state: 'loading' }],
      t
    );

    expect(view.pills).toEqual([
      { id: 'own', label: 'Own', value: 1 },
      { id: 'rows', label: 'Rows', isLoading: true },
    ]);
  });

  it('keeps the card’s own pill when a fact has a pill with the same id', () => {
    const ownFact: HoverCardLiveFact = {
      id: 'own',
      pills: () => [{ id: 'own', label: 'Own' }],
      load: () => null,
    };

    const view = applyHoverCardFacts(
      base,
      [ownFact],
      [{ state: 'loading' }],
      t
    );

    expect(view.pills).toEqual([{ id: 'own', label: 'Own', value: 1 }]);
  });

  it('shows a failed fact as unavailable with its reason', () => {
    const view = applyHoverCardFacts(
      base,
      [profileFact],
      [{ state: 'error', reason: 'Could not load' }],
      t
    );

    expect(view.pills[1]).toEqual({
      id: 'rows',
      label: 'Rows',
      unavailableReason: 'Could not load',
    });
  });

  it('adds a loaded fact and its status', () => {
    const view = applyHoverCardFacts(
      base,
      [testsFact],
      [
        {
          state: 'success',
          result: { status: { status: 'error', label: 'Failing' } },
        },
      ],
      t
    );

    expect(view.status).toEqual({ status: 'error', label: 'Failing' });
  });

  it('adds nothing for a fact that does not apply', () => {
    expect(applyHoverCardFacts(base, [profileFact], [undefined], t)).toEqual(
      base
    );
  });

  it('adds the strip of a loaded fact', () => {
    const view = applyHoverCardFacts(
      base,
      [testsFact],
      [
        {
          state: 'success',
          result: { strip: { tone: 'error', label: 'Incident · New' } },
        },
      ],
      t
    );

    expect(view.strip).toEqual({ tone: 'error', label: 'Incident · New' });
  });

  it('keeps the deleted status over a fact status', () => {
    const view = applyHoverCardFacts(
      { ...base, status: { status: 'deleted', time: 1 } },
      [testsFact],
      [
        {
          state: 'success',
          result: { status: { status: 'error', label: 'Failing' } },
        },
      ],
      t
    );

    expect(view.status).toEqual({ status: 'deleted', time: 1 });
  });
});
