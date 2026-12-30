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
  cmd?: string;
}

type MessageHandler = ((event: MessageEvent) => void) | null;

interface ElkWorkerTarget {
  onmessage: MessageHandler;
  postMessage(message: ElkRequest): void;
  // elkjs's in-thread worker has none.
  terminate?(): void;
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
 * the way layouts ran before. If that cannot load either, every request,
 * pending or later, is answered with the error instead of waiting forever.
 * Once the worker has answered, it loaded: a later error is a failed layout,
 * answered with the error, not replayed where it would freeze the tab.
 */
class ElkWorkerWithFallback implements ElkWorkerTarget {
  onmessage: MessageHandler = null;
  private readonly unanswered = new Map<number, ElkRequest>();
  private target: ElkWorkerTarget | null = null;
  private fallingBack = false;
  private failure: Error | null = null;
  private terminated = false;
  private hasAnswered = false;

  constructor() {
    try {
      const worker = new ElkLayoutWorker();
      worker.onerror = (event: ErrorEvent) => {
        if (this.hasAnswered) {
          this.answerUnansweredWithError(
            new Error(event.message || 'ELK layout failed in the worker')
          );
        } else {
          this.fallBackToMainThread();
        }
      };
      this.attach(worker);
    } catch {
      this.fallBackToMainThread();
    }
  }

  postMessage(message: ElkRequest) {
    if (this.terminated) {
      this.answerWithError(message, new Error('ELK worker terminated'));
    } else if (this.failure) {
      this.answerWithError(message, this.failure);
    } else {
      this.unanswered.set(message.id, message);
      this.target?.postMessage(message);
    }
  }

  terminate() {
    this.terminated = true;
    this.target?.terminate?.();
    this.target = null;
    this.unanswered.clear();
  }

  private attach(target: ElkWorkerTarget) {
    target.onmessage = (event: MessageEvent<ElkRequest>) => {
      this.hasAnswered = true;
      this.unanswered.delete(event.data.id);
      this.onmessage?.(event);
    };
    this.target = target;
  }

  // elkjs handles a failed `register` with `catch(console.err)`, which is not
  // a function, so rejecting it would surface as an unhandled rejection; the
  // layouts that follow carry the error instead.
  private answerWithError({ id, cmd }: ElkRequest, error: Error) {
    this.onmessage?.(
      new MessageEvent('message', {
        data: cmd === 'register' ? { id } : { id, error },
      })
    );
  }

  private answerUnansweredWithError(error: Error) {
    this.unanswered.forEach((message) => this.answerWithError(message, error));
    this.unanswered.clear();
  }

  private fallBackToMainThread() {
    if (!this.fallingBack && !this.terminated) {
      this.fallingBack = true;
      this.target?.terminate?.();
      this.target = null;
      loadInThreadWorker()
        .then((inThreadWorker) => {
          if (!this.terminated) {
            this.attach(inThreadWorker);
            this.unanswered.forEach((message) =>
              inThreadWorker.postMessage(message)
            );
          }
        })
        .catch((error: Error) => {
          this.failure = error;
          this.answerUnansweredWithError(error);
        });
    }
  }
}

export const createElkWorker = (): Worker =>
  new ElkWorkerWithFallback() as unknown as Worker;
