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
});
