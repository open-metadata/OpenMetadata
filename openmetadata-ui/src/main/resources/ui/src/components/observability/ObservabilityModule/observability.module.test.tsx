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
import { act, render, screen } from '@testing-library/react';
import { PropsWithChildren, useEffect } from 'react';
import { MemoryRouter } from 'react-router-dom';
import {
  RouteActivationStore,
  useRouteActivationStore,
} from '../../platform/ai-shell/context/RouteActivationContext';
import KeepAliveRoutes from '../../platform/ai-shell/KeepAliveRoutes/KeepAliveRoutes';
import { OBSERVABILITY_ROUTES } from '../observability.constants';
import { observabilityModule } from './observability.module';

let mountCount = 0;

jest.mock('../DataQuality/DataQualityPage', () => {
  const DataQualityPage = () => {
    useEffect(() => {
      mountCount += 1;
    }, []);

    return <div data-testid="data-quality-page" />;
  };

  return { __esModule: true, default: DataQualityPage };
});

jest.mock('../ObservabilityLayout/ObservabilityLayout', () => ({
  __esModule: true,
  default: ({ children }: PropsWithChildren) => <>{children}</>,
}));

let store: RouteActivationStore | null = null;
const StoreProbe = () => {
  store = useRouteActivationStore();

  return null;
};

const renderAt = (url: string) =>
  render(
    <MemoryRouter initialEntries={[url]}>
      <KeepAliveRoutes
        listener={<StoreProbe />}
        routes={observabilityModule.routes}
      />
    </MemoryRouter>
  );

describe('observabilityModule Data Quality live refresh', () => {
  beforeEach(() => {
    mountCount = 0;
    store = null;
  });

  it.each([
    OBSERVABILITY_ROUTES.OBSERVABILITY_DATA_QUALITY_BASE,
    `${OBSERVABILITY_ROUTES.OBSERVABILITY_DATA_QUALITY_BASE}/test-cases`,
    `${OBSERVABILITY_ROUTES.OBSERVABILITY_DATA_QUALITY_BASE}/test-suites`,
    `${OBSERVABILITY_ROUTES.OBSERVABILITY_DATA_QUALITY_BASE}/test-cases/sub-tab`,
  ])(
    'reloads the page at %s when the base Data Quality path is marked dirty',
    async (url) => {
      renderAt(url);

      expect(await screen.findByTestId('data-quality-page')).toBeVisible();
      expect(mountCount).toBe(1);

      act(() =>
        store?.markRouteDirty(
          OBSERVABILITY_ROUTES.OBSERVABILITY_DATA_QUALITY_BASE
        )
      );

      expect(mountCount).toBe(2);
    }
  );
});
