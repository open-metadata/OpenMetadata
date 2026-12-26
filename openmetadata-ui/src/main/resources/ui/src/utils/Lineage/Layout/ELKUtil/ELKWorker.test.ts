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
import ELK from 'elkjs/lib/elk-api.js';
import { createElkWorker } from './ELKWorker';

const graph = {
  id: 'root',
  layoutOptions: { 'elk.algorithm': 'layered', 'elk.direction': 'RIGHT' },
  children: [
    { id: 'a', width: 100, height: 50 },
    { id: 'b', width: 100, height: 50 },
  ],
  edges: [{ id: 'a-b', sources: ['a'], targets: ['b'] }],
};

const layoutX = async () => {
  const result = await new ELK({ workerFactory: createElkWorker }).layout(
    graph
  );

  return Object.fromEntries(
    (result.children ?? []).map((child) => [child.id, child.x ?? Number.NaN])
  );
};

class WorkerThatFailsToLoad {
  static created = 0;
  static terminated = 0;
  onerror: (() => void) | null = null;
  onmessage: unknown = null;

  constructor() {
    WorkerThatFailsToLoad.created += 1;
    setTimeout(() => this.onerror?.());
  }

  postMessage() {
    // The script never loaded, so nothing ever answers.
  }

  terminate() {
    WorkerThatFailsToLoad.terminated += 1;
  }
}

/** Loads and answers `register`, then throws in the worker on a layout. */
class WorkerThatThrowsOnLayout {
  onerror: ((event: { message: string }) => void) | null = null;
  onmessage: ((event: { data: unknown }) => void) | null = null;

  postMessage({ id, cmd }: { id: number; cmd?: string }) {
    setTimeout(() =>
      cmd === 'layout'
        ? this.onerror?.({ message: 'layout blew up' })
        : this.onmessage?.({ data: { id } })
    );
  }

  terminate() {
    // Nothing to stop.
  }
}

// The first layout loads and transforms elkjs's 1.6 MB in-thread worker;
// shared CI runners exceed the 5 s default on a cold cache.
jest.setTimeout(30000);

describe('createElkWorker', () => {
  // elkjs's in-thread worker dispatches through setTimeout.
  beforeEach(() => {
    jest.useRealTimers();
  });

  afterEach(() => {
    Reflect.deleteProperty(globalThis, 'Worker');
    jest.useFakeTimers();
  });

  it('lays out on the main thread when the environment has no Web Worker', async () => {
    expect(typeof Worker).toBe('undefined');

    const x = await layoutX();

    expect(x.b).toBeGreaterThan(x.a);
  });

  it('answers requests sent before the worker script failed to load', async () => {
    Object.assign(globalThis, { Worker: WorkerThatFailsToLoad });

    const x = await layoutX();

    expect(x.b).toBeGreaterThan(x.a);
    expect(WorkerThatFailsToLoad.created).toBe(1);
    expect(WorkerThatFailsToLoad.terminated).toBe(1);
  });

  it('can be terminated after it fell back to the main thread', async () => {
    const elk = new ELK({ workerFactory: createElkWorker });
    await elk.layout(graph);

    // elkjs's in-thread worker has no terminate().
    expect(() => elk.terminateWorker()).not.toThrow();
  });

  it('answers this and later requests with an error when the in-thread ELK cannot load either', async () => {
    await jest.isolateModulesAsync(async () => {
      jest.doMock('elkjs/lib/elk-worker.min.js', () => ({}));
      const { createElkWorker: createIsolatedWorker } = await import(
        './ELKWorker'
      );
      const elk = new ELK({ workerFactory: createIsolatedWorker });

      await expect(elk.layout(graph)).rejects.toThrow(
        'elkjs in-thread worker is unavailable'
      );
      await expect(elk.layout(graph)).rejects.toThrow(
        'elkjs in-thread worker is unavailable'
      );
    });
  });

  it('answers a layout that throws in a loaded worker with the error instead of laying it out on the main thread', async () => {
    Object.assign(globalThis, { Worker: WorkerThatThrowsOnLayout });

    await expect(layoutX()).rejects.toThrow('layout blew up');
  });

  it('answers a request sent after terminate with an error', () => {
    const elkWorker = createElkWorker();
    const answers: unknown[] = [];
    elkWorker.onmessage = (event) => answers.push(event.data);
    elkWorker.terminate();

    elkWorker.postMessage({ id: 7, cmd: 'layout' });

    expect(answers).toEqual([
      { id: 7, error: new Error('ELK worker terminated') },
    ]);
  });
});
