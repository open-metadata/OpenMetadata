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
import ElkLayoutWorker from './ELKLayout.worker?worker';

interface ElkRequest {
  id: number;
}

type MessageHandler = ((event: MessageEvent) => void) | null;

interface ElkWorkerTarget {
  onmessage: MessageHandler;
  postMessage(message: ElkRequest): void;
  terminate(): void;
}

type InThreadWorkerConstructor = new () => ElkWorkerTarget;

// elk-worker's typings declare no value export; at runtime the CommonJS module
// exports its in-thread FakeWorker as `Worker`, which bundlers may nest under
// `default`.
interface InThreadWorkerModule {
  Worker?: InThreadWorkerConstructor;
  default?: { Worker?: InThreadWorkerConstructor };
}

const loadInThreadWorker = async () => {
  const module = (await import(
    'elkjs/lib/elk-worker.min.js'
  )) as InThreadWorkerModule;
  const InThreadWorker = module.Worker ?? module.default?.Worker;
  if (!InThreadWorker) {
    throw new Error('elkjs in-thread worker is unavailable');
  }

  return new InThreadWorker();
};

/**
 * Runs ELK in a Web Worker: a layout can take tens of seconds on a large
 * lineage graph, and on the main thread that froze the tab. elkjs never
 * listens for worker errors, so a worker script that fails to load (a CSP
 * without this origin in worker-src, a missing asset) would leave every layout
 * pending forever; this replays the unanswered requests on an in-thread ELK,
 * the way layouts ran before.
 */
class ElkWorkerWithFallback implements ElkWorkerTarget {
  onmessage: MessageHandler = null;
  private readonly unanswered = new Map<number, ElkRequest>();
  private target: ElkWorkerTarget | null = null;

  constructor() {
    try {
      const worker = new ElkLayoutWorker();
      worker.onerror = () => this.fallBackToMainThread();
      this.attach(worker);
    } catch {
      this.fallBackToMainThread();
    }
  }

  postMessage(message: ElkRequest) {
    this.unanswered.set(message.id, message);
    this.target?.postMessage(message);
  }

  terminate() {
    this.target?.terminate();
  }

  private attach(target: ElkWorkerTarget) {
    target.onmessage = (event: MessageEvent<ElkRequest>) => {
      this.unanswered.delete(event.data.id);
      this.onmessage?.(event);
    };
    this.target = target;
  }

  private fallBackToMainThread() {
    this.target?.terminate();
    this.target = null;
    loadInThreadWorker()
      .then((inThreadWorker) => {
        this.attach(inThreadWorker);
        this.unanswered.forEach((message) =>
          inThreadWorker.postMessage(message)
        );
      })
      .catch((error: Error) => {
        this.unanswered.forEach(({ id }) =>
          this.onmessage?.(new MessageEvent('message', { data: { id, error } }))
        );
        this.unanswered.clear();
      });
  }
}

export const createElkWorker = (): Worker =>
  new ElkWorkerWithFallback() as unknown as Worker;
