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
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  LineageBand,
  LineageLens,
  LineageLevelKind,
  LineageScene,
} from '../../../generated/api/lineage/lineageScene';
// Registers the `getByCSS` locator.
import '../../../test/browser/entity-matrix/entityMatrix';
import {
  resetLineageMapOnboarding,
  sceneEdge,
  sceneNode,
  serveScenes,
  skipLineageMapOnboarding,
} from '../../../test/browser/fixtures/lineage';
import { currentUrl, renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const SERVICE_FQN = 'pw_drill_mysql';
const UPSTREAM_SERVICE_FQN = 'pw_drill_postgres';
const TABLE_FQN = `${SERVICE_FQN}.pw_db.pw_schema.orders`;
const UPSTREAM_TABLE_FQN = `${UPSTREAM_SERVICE_FQN}.pw_db.pw_schema.raw_orders`;

const serviceNode = (fqn: string, focus: boolean) =>
  sceneNode(
    fqn,
    LineageLevelKind.Service,
    LineageBand.Layer,
    'databaseService',
    {
      serviceType: 'Mysql',
      isFocus: focus,
    }
  );

const tableNode = (fqn: string, serviceFqn: string, focus: boolean) =>
  sceneNode(fqn, LineageLevelKind.Table, LineageBand.Asset, 'table', {
    parentFqn: serviceFqn,
    serviceType: 'Mysql',
    isExpandable: false,
    childrenCount: undefined,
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
      serviceNode(SERVICE_FQN, true),
      serviceNode(UPSTREAM_SERVICE_FQN, false),
    ];

    return {
      band: LineageBand.Layer,
      lens: LineageLens.Service,
      breadcrumb: [],
      nodes: [focus, upstream],
      edges: [sceneEdge(upstream, focus, LineageBand.Layer)],
      focusFqn: TABLE_FQN,
      focusEntityType: 'table',
    };
  }
  const [focus, upstream] = [
    tableNode(TABLE_FQN, SERVICE_FQN, true),
    tableNode(UPSTREAM_TABLE_FQN, UPSTREAM_SERVICE_FQN, false),
  ];

  return {
    band: LineageBand.Asset,
    lens: LineageLens.Service,
    breadcrumb: [],
    nodes: [focus, upstream],
    edges: [sceneEdge(upstream, focus, LineageBand.Asset)],
    focusFqn: SERVICE_FQN,
    focusEntityType: 'databaseService',
  };
};

let scenes: URLSearchParams[];

beforeEach(() => {
  scenes = serveScenes((params) => sceneFor(params.get('band')));
  skipLineageMapOnboarding();
});

afterEach(resetLineageMapOnboarding);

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

    expect(
      scenes.some(
        (params) =>
          params.get('band') === LineageBand.Layer &&
          params.get('focusFqn') === TABLE_FQN
      )
    ).toBe(true);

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
    // The ASSET rail dot above shows the drill has finished, so the drawer
    // would already be open if zooming in opened it.
    await expect
      .element(page.getByTestId('lineage-entity-panel'))
      .not.toBeInTheDocument();
  });
});
