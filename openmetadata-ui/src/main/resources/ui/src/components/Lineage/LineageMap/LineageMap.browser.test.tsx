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
 * The main Lineage page's hierarchy: zooming into a service node at the Layer
 * band asks for that service's Asset band, and the page drills there instead
 * of opening the entity drawer the asset tab used to show. Replaces the
 * hierarchy check of playwright/e2e/Pages/Lineage/LineageRightPanel.spec.ts;
 * what the scene API returns for each band is the Java ITs' job.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  LineageBand,
  LineageLens,
  LineageLevelKind,
  LineageScene,
  LineageSceneNode,
} from '../../../generated/api/lineage/lineageScene';
// Registers the `getByCSS` locator.
import '../../../test/browser/entity-matrix/entityMatrix';
import { uid } from '../../../test/browser/fixtures/entities';
import { worker } from '../../../test/browser/msw';
import { currentUrl, renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const ONBOARDING_COOKIE = 'lineageMapsOnboardingSeen';

const SERVICE_FQN = 'pw_drill_mysql';
const UPSTREAM_SERVICE_FQN = 'pw_drill_postgres';
const TABLE_FQN = `${SERVICE_FQN}.pw_db.pw_schema.orders`;
const UPSTREAM_TABLE_FQN = `${UPSTREAM_SERVICE_FQN}.pw_db.pw_schema.raw_orders`;

const serviceNode = (
  i: number,
  fqn: string,
  focus: boolean
): LineageSceneNode => ({
  id: uid('7e1a5c00', i),
  band: LineageBand.Layer,
  levelKind: LineageLevelKind.Service,
  entityType: 'databaseService',
  label: fqn,
  displayName: fqn,
  fullyQualifiedName: fqn,
  serviceType: 'Mysql',
  isExpandable: true,
  childrenCount: 1,
  isFocus: focus,
});

const tableNode = (
  i: number,
  fqn: string,
  serviceFqn: string,
  focus: boolean
): LineageSceneNode => ({
  id: uid('7e1a5c00', i),
  band: LineageBand.Asset,
  levelKind: LineageLevelKind.Table,
  entityType: 'table',
  label: fqn.split('.').pop() ?? fqn,
  displayName: fqn.split('.').pop(),
  fullyQualifiedName: fqn,
  parentFqn: serviceFqn,
  serviceType: 'Mysql',
  isFocus: focus,
});

/**
 * What /lineage/scene answers for the spec's graph: an upstream table in its
 * own service feeding the focused table. At the Layer band the two services
 * and the edge between them; at the Asset band the two tables.
 */
const sceneFor = (band: string | null): LineageScene => {
  if (band === LineageBand.Layer) {
    const [focus, upstream] = [
      serviceNode(1, SERVICE_FQN, true),
      serviceNode(2, UPSTREAM_SERVICE_FQN, false),
    ];

    return {
      band: LineageBand.Layer,
      lens: LineageLens.Service,
      breadcrumb: [],
      nodes: [focus, upstream],
      edges: [
        {
          id: `${upstream.id}->${focus.id}`,
          band: LineageBand.Layer,
          from: upstream.id,
          to: focus.id,
        },
      ],
      focusFqn: TABLE_FQN,
      focusEntityType: 'table',
    };
  }
  const [focus, upstream] = [
    tableNode(3, TABLE_FQN, SERVICE_FQN, true),
    tableNode(4, UPSTREAM_TABLE_FQN, UPSTREAM_SERVICE_FQN, false),
  ];

  return {
    band: LineageBand.Asset,
    lens: LineageLens.Service,
    breadcrumb: [],
    nodes: [focus, upstream],
    edges: [
      {
        id: `${upstream.id}->${focus.id}`,
        band: LineageBand.Asset,
        from: upstream.id,
        to: focus.id,
      },
    ],
    focusFqn: SERVICE_FQN,
    focusEntityType: 'databaseService',
  };
};

let scenes: URLSearchParams[];

beforeEach(() => {
  scenes = [];
  worker.use(
    http.get('/api/v1/lineage/scene', ({ request }) => {
      const params = new URL(request.url).searchParams;
      scenes.push(params);

      return HttpResponse.json(sceneFor(params.get('band')));
    })
  );
  // The user has already dismissed the lineage map's onboarding dialog.
  document.cookie = `${ONBOARDING_COOKIE}=true; path=/`;
});

afterEach(() => {
  document.cookie = `${ONBOARDING_COOKIE}=; path=/; max-age=0`;
});

const urlParam = (name: string) =>
  new URL(currentUrl(), window.location.origin).searchParams.get(name);

describe('Lineage page hierarchy', suiteTimeout(120_000), () => {
  test('zooming into a service drills to its assets instead of opening the entity drawer', async () => {
    const search = new URLSearchParams({
      lineageLens: 'service',
      lineageBand: 'LAYER',
      lineageFocus: TABLE_FQN,
      lineageEntityType: 'table',
    });
    await renderApp(`/lineage?${search.toString()}`);

    const service = page.getByTestId(`lineage-node-${SERVICE_FQN}`);

    await expect.element(service, { timeout: scaled(60_000) }).toBeVisible();
    await expect
      .element(
        page.getByCSS(
          '[data-testid="lineage-map-band-LAYER"] .lineage-map-rail-dot.active'
        )
      )
      .toBeVisible();

    expect(scenes[0].get('band')).toBe(LineageBand.Layer);
    expect(scenes[0].get('focusFqn')).toBe(TABLE_FQN);

    await userEvent.click(service.getByRole('button', { name: 'Zoom In' }));

    await expect.poll(() => urlParam('lineageBand')).toBe('ASSET');

    expect(urlParam('lineageFocus')).toBe(SERVICE_FQN);
    expect(urlParam('lineageEntityType')).toBe('databaseService');
    // Once a scene loads, the map also prefetches its neighbouring band for the
    // same focus, so the drill's request is not necessarily the last one.
    await expect
      .poll(() =>
        scenes.some(
          (params) =>
            params.get('band') === LineageBand.Asset &&
            params.get('focusFqn') === SERVICE_FQN &&
            params.get('entityType') === 'databaseService'
        )
      )
      .toBe(true);
    await expect
      .element(page.getByTestId(`lineage-node-${TABLE_FQN}`))
      .toBeVisible();
    await expect
      .element(
        page.getByCSS(
          '[data-testid="lineage-map-band-ASSET"] .lineage-map-rail-dot.active'
        )
      )
      .toBeVisible();
    await expect
      .element(page.getByTestId('lineage-entity-panel'))
      .not.toBeInTheDocument();
  });
});
