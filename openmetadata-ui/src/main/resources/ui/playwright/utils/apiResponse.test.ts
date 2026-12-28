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
import { APIRequestContext, expect, test } from '@playwright/test';
import { createServer } from 'http';
import { AddressInfo } from 'net';
import { DataProduct } from '../support/domain/DataProduct';
import { TopicClass } from '../support/entity/TopicClass';
import {
  createOrFetch,
  deleteFixtureEntity,
  requireEntityIdentity,
  settleAll,
} from './apiResponse';

test('fixture responses retain their fields after validating their identity', () => {
  const entity = {
    id: 'table-id',
    fullyQualifiedName: 'service.db.schema.table',
    columns: [],
  };

  expect(requireEntityIdentity(entity, 'Table.create')).toEqual(entity);
});

for (const entity of [
  {},
  { id: 'table-id' },
  { fullyQualifiedName: 'table' },
  { id: '', fullyQualifiedName: 'table' },
  { id: 'table-id', fullyQualifiedName: '' },
  { id: 1, fullyQualifiedName: 'table' },
]) {
  test(`fixture responses reject an incomplete identity ${JSON.stringify(
    entity
  )}`, () => {
    expect(() => requireEntityIdentity(entity, 'Table.create')).toThrow(
      'Table.create: entity response is missing id or fullyQualifiedName'
    );
  });
}

test('adding data product assets preserves its entity response', async ({
  playwright,
}) => {
  const entity = {
    id: 'product-id',
    name: 'product',
    fullyQualifiedName: 'product',
  };
  const bulkResult = { numberOfRowsPassed: 1, numberOfRowsFailed: 0 };
  const server = createServer((request, response) => {
    response.writeHead(request.url?.endsWith('/assets/add') ? 200 : 201, {
      'Content-Type': 'application/json',
    });
    response.end(
      JSON.stringify(request.url?.endsWith('/assets/add') ? bulkResult : entity)
    );
  });
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  if (!address || typeof address === 'string') {
    throw new Error('Fixture server did not bind a TCP port');
  }
  const apiContext = await playwright.request.newContext({
    baseURL: `http://127.0.0.1:${address.port}`,
  });

  try {
    const dataProduct = new DataProduct([], 'product');
    await dataProduct.create(apiContext);

    expect(
      await dataProduct.addAssets(apiContext, [
        { id: 'asset-id', type: 'table' },
      ])
    ).toEqual(bulkResult);
    expect(dataProduct.responseData).toEqual(entity);
  } finally {
    await apiContext.dispose();
    await new Promise<void>((resolve, reject) =>
      server.close((error) => (error ? reject(error) : resolve()))
    );
  }
});

test('patching a topic retries the 404 sent while it is still being created', async ({
  playwright,
}) => {
  const fullyQualifiedName = 'sample_kafka.topic';
  const patched = {
    id: 'topic-id',
    name: 'topic',
    fullyQualifiedName,
    description: 'patched',
  };
  let patchRequests = 0;
  const server = createServer((request, response) => {
    patchRequests += request.method === 'PATCH' ? 1 : 0;
    const notFoundYet = patchRequests === 1;
    response.writeHead(notFoundYet ? 404 : 200, {
      'Content-Type': 'application/json',
    });
    response.end(
      JSON.stringify(
        notFoundYet
          ? {
              code: 404,
              message: `topic instance for ${fullyQualifiedName} not found`,
            }
          : patched
      )
    );
  });
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address();
  if (!address || typeof address === 'string') {
    throw new Error('Fixture server did not bind a TCP port');
  }
  const apiContext = await playwright.request.newContext({
    baseURL: `http://127.0.0.1:${address.port}`,
  });

  try {
    const topic = new TopicClass();
    topic.entityResponseData = {
      ...topic.entityResponseData,
      id: 'topic-id',
      fullyQualifiedName,
    };

    const { entity } = await topic.patch({
      apiContext,
      patchData: [{ op: 'add', path: '/description', value: 'patched' }],
    });

    expect(entity).toEqual(patched);
    expect(patchRequests).toBe(2);
  } finally {
    await apiContext.dispose();
    await new Promise<void>((resolve, reject) =>
      server.close((error) => (error ? reject(error) : resolve()))
    );
  }
});

test('fixture setup waits for every operation and reports every failure', async () => {
  let finish!: () => void;
  let finished = false;
  let settled = false;
  const remaining = new Promise<void>((resolve) => {
    finish = resolve;
  }).then(() => {
    finished = true;
  });
  const outcome = settleAll([
    Promise.reject(new Error('user failed')),
    remaining,
    Promise.reject(new Error('table failed')),
  ]).then(
    () => undefined,
    (error: unknown) => {
      settled = true;
      return error;
    }
  );
  await Promise.resolve();
  expect(settled).toBe(false);
  finish();
  const error = await outcome;
  expect(finished).toBe(true);
  expect(error).toBeInstanceOf(AggregateError);
  expect(String(error)).toContain('user failed');
  expect(String(error)).toContain('table failed');
});

test('fixture setup accepts a complete successful batch', async () => {
  await expect(
    settleAll([Promise.resolve('entity'), undefined])
  ).resolves.toBeUndefined();
});

for (const status of [200, 204, 401, 404, 403, 503]) {
  test(`fixture cleanup handles HTTP ${status} without repeating the DELETE`, async ({
    playwright,
  }) => {
    let requests = 0;
    const server = createServer((_request, response) => {
      requests++;
      response.writeHead(status);
      response.end();
    });
    await new Promise<void>((resolve) =>
      server.listen(0, '127.0.0.1', resolve)
    );
    const apiContext = await playwright.request.newContext({
      baseURL: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    });
    try {
      const result = deleteFixtureEntity(apiContext, '/api/v1/tables/fixture');
      if (status === 403 || status === 503) {
        await expect(result).rejects.toThrow(`HTTP ${status}`);
      } else {
        expect((await result).status()).toBe(status);
      }
      expect(requests).toBe(1);
    } finally {
      await apiContext.dispose();
      await new Promise<void>((resolve, reject) =>
        server.close((error) => (error ? reject(error) : resolve()))
      );
    }
  });
}

for (const status of [404, 500, 503]) {
  test(`fixture creation preserves the first HTTP ${status}`, async ({
    playwright,
  }) => {
    let writes = 0;
    const server = createServer((_request, response) => {
      writes++;
      response.writeHead(writes === 1 ? status : 201, {
        'Content-Type': 'application/json',
      });
      response.end(JSON.stringify({ id: 'entity' }));
    });
    await new Promise<void>((resolve) =>
      server.listen(0, '127.0.0.1', resolve)
    );
    const apiContext = await playwright.request.newContext({
      baseURL: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    });
    try {
      await expect(
        createOrFetch(apiContext, {
          label: 'fixture',
          createPath: '/api/v1/tables',
          fqnSegments: ['table'],
          data: { name: 'table' },
        })
      ).rejects.toThrow(String(status));
      expect(writes).toBe(1);
    } finally {
      await apiContext.dispose();
      await new Promise<void>((resolve, reject) =>
        server.close((error) => (error ? reject(error) : resolve()))
      );
    }
  });
}

for (const { retryStatus, dropped } of [
  { retryStatus: 200, dropped: 1 },
  { retryStatus: 404, dropped: 1 },
  { retryStatus: 200, dropped: 2 },
]) {
  test(`fixture cleanup after ${dropped} dropped socket(s) then HTTP ${retryStatus}`, async ({
    playwright,
  }) => {
    let requests = 0;
    const server = createServer((request, response) => {
      requests++;
      if (requests <= dropped) {
        request.socket.destroy();
      } else {
        response.writeHead(retryStatus);
        response.end();
      }
    });
    await new Promise<void>((resolve) =>
      server.listen(0, '127.0.0.1', resolve)
    );
    const apiContext = await playwright.request.newContext({
      baseURL: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    });
    try {
      const result = deleteFixtureEntity(apiContext, '/api/v1/tables/fixture');
      if (dropped > 1) {
        await expect(result).rejects.toThrow(/socket hang up|ECONNRESET/);
      } else {
        expect((await result).status()).toBe(retryStatus);
      }
      expect(requests).toBe(2);
    } finally {
      await apiContext.dispose();
      await new Promise<void>((resolve, reject) =>
        server.close((error) => (error ? reject(error) : resolve()))
      );
    }
  });
}

test('fixture cleanup does not retry an error that is not a dropped socket', async () => {
  let calls = 0;
  const apiContext = {
    delete: async () => {
      calls++;

      throw new Error('apiRequestContext.delete: Invalid URL');
    },
  } as unknown as APIRequestContext;

  await expect(
    deleteFixtureEntity(apiContext, '/api/v1/tables/fixture')
  ).rejects.toThrow('Invalid URL');
  expect(calls).toBe(1);
});
