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
 * An asset's Activity Feed under a navbar domain pick:
 * playwright/e2e/Features/Tasks/DomainFiltering.spec.ts. Tasks are a work
 * queue the pick never narrows, so an asset's task requests carry no domain
 * whatever the pick, and the asset's tasks are listed. The pick reaches every
 * request through the interceptor AuthProvider installs (`withDomainFilter`),
 * installed here too; picking reloads the app, so each case starts from the
 * pick the reload restores.
 */
import { http, HttpResponse } from 'msw';
import { afterAll, beforeAll, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DEFAULT_DOMAIN_VALUE } from '../../../constants/constants';
import { withDomainFilter } from '../../../hoc/withDomainFilter';
import { useDomainStore } from '../../../hooks/useDomainStore';
import axiosClient from '../../../rest';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { ADMIN } from '../fixtures/personas';
import { TABLE_FQN } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { suiteTimeout } from '../timeouts';
import { refOf } from './domainPage';

const TASK = {
  id: '9b8c7d00-0000-4000-8000-000000000001',
  taskId: 'TASK-00001',
  name: 'Update the description',
  type: 'DescriptionUpdate',
  category: 'MetadataUpdate',
  status: 'Open',
  about: `<#E::table::${TABLE_FQN}>`,
  aboutEntityLink: `<#E::table::${TABLE_FQN}>`,
  createdBy: { id: ADMIN.user.id, type: 'user', name: ADMIN.user.name },
  assignees: [{ id: ADMIN.user.id, type: 'user', name: ADMIN.user.name }],
  createdAt: 1_700_000_000_000,
  updatedAt: 1_700_000_000_000,
};

const serveTasks = () => {
  const requests: URLSearchParams[] = [];
  worker.use(
    // The task card's author, and its task type's form: none configured.
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN.user)),
    http.get('/api/v1/taskFormSchemas', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/tasks', ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json({ data: [TASK], paging: { total: 1 } });
    }),
    http.get('/api/v1/tasks/count', ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json({ open: 1, completed: 0, total: 1 });
    })
  );

  return requests;
};

describe(
  'An asset’s tasks under a navbar domain pick',
  suiteTimeout(120_000),
  () => {
    let interceptor: number;

    beforeAll(() => {
      interceptor = axiosClient.interceptors.request.use(withDomainFilter);
    });

    afterAll(() => {
      axiosClient.interceptors.request.eject(interceptor);
      useDomainStore.setState({
        activeDomain: DEFAULT_DOMAIN_VALUE,
        activeDomainEntityRef: undefined,
      });
    });

    test.each([
      ['the asset’s domain', DOMAINS[0]],
      ['another domain', DOMAINS[1]],
      ['All Domains', undefined],
    ])(
      'with %s picked, the task requests carry no domain and list the asset’s task',
      async (_, domain) => {
        useDomainStore.setState({
          activeDomain: domain?.fullyQualifiedName ?? DEFAULT_DOMAIN_VALUE,
          activeDomainEntityRef: domain && refOf(domain),
        });
        const requests = serveTasks();
        await mountEntityPage(entityConfig('Table'), ADMIN);

        await userEvent.click(page.getByTestId('activity_feed'));
        await userEvent.click(
          page.getByTestId('activity-feed-left-panel-tasks')
        );

        await expect
          .element(page.getByTestId('task-feed-card').first())
          .toBeVisible();

        await networkIdle();

        expect(requests.length).toBeGreaterThan(0);
        expect(requests.map((q) => q.get('domain'))).toEqual(
          requests.map(() => null)
        );
      }
    );
  }
);
