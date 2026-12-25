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

import { AxiosError, HttpStatusCode } from 'axios';
import { debounce } from 'lodash';
import {
  MovedReview,
  SaveContentDraft,
} from '../../../../generated/api/data/saveContentDraft';
import { ContentDraft } from '../../../../generated/type/contentDraft';
import { DraftServer, DraftSnapshot, LocalTextStore } from './draftSync.types';

const SAVE_AFTER_PAUSE_MS = 800;
const SAVE_AT_LEAST_EVERY_MS = 3000;

const isRefusedAsOutdated = (error: unknown) =>
  (error as AxiosError).response?.status === HttpStatusCode.PreconditionFailed;

/** The article is archived, deleted, or no longer theirs to edit; trying again does not help. */
const isRefused = (error: unknown) =>
  [HttpStatusCode.Forbidden, HttpStatusCode.NotFound].includes(
    (error as AxiosError).response?.status ?? 0
  );

interface SendOptions {
  /** Sends the text even when the server has it, because something else goes with it. */
  isForced?: boolean;
  onFailure?: () => void;
}

/**
 * Sends the text of one article to its draft. Every change is on this device before anything else
 * happens, one request runs at a time, and text is only dropped from the device once the server
 * has exactly that text.
 */
export class DraftSync {
  private content: string;
  private sentContent: string;
  private revision?: string;
  private base: string;
  /** The text without what was brought back from the device. */
  private recovered?: { textBefore: string; hadDraft: boolean };
  private readonly listeners = new Set<() => void>();
  private queue: Promise<unknown> = Promise.resolve();
  private snapshot: DraftSnapshot;
  private readonly saveSoon = debounce(
    () => void this.flush().catch(() => undefined),
    SAVE_AFTER_PAUSE_MS,
    { maxWait: SAVE_AT_LEAST_EVERY_MS }
  );

  private getMovedReviews: () => MovedReview[] = () => [];

  constructor(
    private readonly entityId: string,
    draft: ContentDraft,
    private readonly server: DraftServer,
    private readonly local: LocalTextStore
  ) {
    this.content = draft.content ?? '';
    this.sentContent = this.content;
    this.revision = draft.revision;
    this.base = draft.base;
    this.snapshot = {
      saveState: 'saved',
      isKeptOnDevice: true,
      hasDraft: Boolean(draft.revision),
      savedAt: draft.updatedAt,
      startedAt: draft.startedAt,
      textVersion: 0,
    };
    this.recoverUnsentText();
  }

  public getText = () => this.content;

  public getSnapshot = () => this.snapshot;

  public subscribe = (listener: () => void) => {
    this.listeners.add(listener);

    return () => {
      this.listeners.delete(listener);
    };
  };

  public change(content: string) {
    if (content === this.content) {
      return;
    }
    this.content = content;
    this.keepOnDevice();
    if (this.snapshot.saveState !== 'conflict') {
      this.update({ saveState: navigator.onLine ? 'saving' : 'offline' });
      this.saveSoon();
    }
  }

  /** Sends what is not sent yet. Rejects when the server does not have it afterwards. */
  public flush(): Promise<void> {
    this.saveSoon.cancel();

    return this.enqueue(() =>
      this.send((request) => this.server.save(request))
    );
  }

  /** Says where the words of open comments are now, which is stored with every save. */
  public trackReviews(getMovedReviews: () => MovedReview[]) {
    this.getMovedReviews = getMovedReviews;
  }

  /**
   * Changes the text together with something else the server has to store in the same step. When it
   * is refused, `revert` takes the change out of the text again before anything is compared.
   */
  public commit(
    content: string,
    store: (request: SaveContentDraft) => Promise<ContentDraft | undefined>,
    revert: () => void
  ): Promise<void> {
    this.saveSoon.cancel();

    return this.enqueue(() => {
      this.content = content;

      return this.send(store, { isForced: true, onFailure: revert });
    });
  }

  public async publish(): Promise<void> {
    await this.flush();
    await this.enqueue(async () => {
      if (!this.revision) {
        return;
      }
      try {
        await this.server.publish(this.revision);
      } catch (error) {
        if (isRefusedAsOutdated(error)) {
          await this.askToChoose();
        }

        throw error;
      }
      this.adopt(await this.server.load());
    });
    if (this.content !== this.sentContent) {
      this.saveSoon();
    }
  }

  /** Goes back to the published text. */
  public async discard(): Promise<void> {
    this.saveSoon.cancel();
    await this.enqueue(async () => {
      await this.server.discard();
      this.replaceText(await this.server.load());
    });
  }

  public dismissRecovered() {
    this.recovered = undefined;
    this.update({ recoveredFrom: undefined });
  }

  /** Goes back to the text as it was without what was brought back from the device. */
  public async discardRecovered(): Promise<void> {
    const { recovered } = this;
    this.dismissRecovered();
    if (recovered?.hadDraft) {
      this.change(recovered.textBefore);
      this.update({ textVersion: this.snapshot.textVersion + 1 });
      await this.flush();
    } else if (recovered) {
      await this.discard();
    }
  }

  public async keepMine(): Promise<void> {
    const latest = await this.server.load();
    this.revision = latest.revision;
    this.base = latest.publishedBase;
    this.update({ saveState: 'saving', otherText: undefined });
    await this.enqueue(() =>
      this.send((request) => this.server.save(request), { isForced: true })
    );
  }

  public async takeOther(): Promise<void> {
    const other = this.snapshot.otherText ?? '';
    this.content = other;
    this.update({ textVersion: this.snapshot.textVersion + 1 });
    await this.keepMine();
  }

  /** Leaves text that could not be sent on the device for the next visit. */
  public dispose() {
    this.saveSoon.flush();
    this.listeners.clear();
  }

  private async send(
    store: (request: SaveContentDraft) => Promise<ContentDraft | undefined>,
    { isForced = false, onFailure }: SendOptions = {}
  ): Promise<void> {
    if (this.snapshot.saveState === 'conflict') {
      onFailure?.();

      throw new Error('The person has to choose between two versions first');
    }
    const content = this.content;
    if (!isForced && content === this.sentContent) {
      this.update({ saveState: 'saved' });

      return;
    }
    this.update({ saveState: 'saving' });
    try {
      const saved = await store({
        content,
        revision: this.revision,
        base: this.base,
        movedReviews: this.getMovedReviews(),
      });
      this.sentContent = content;
      this.adopt(saved);
    } catch (error) {
      onFailure?.();
      await this.handleFailure(error);

      throw error;
    }
    if (this.content !== this.sentContent) {
      this.keepOnDevice();
      this.saveSoon();
    }
  }

  private async handleFailure(error: unknown) {
    const isSent = this.content === this.sentContent;
    if (!isSent) {
      this.keepOnDevice();
    }
    if (!isRefusedAsOutdated(error)) {
      const unsentState = isRefused(error) ? 'refused' : 'offline';
      this.update({ saveState: isSent ? 'saved' : unsentState });
    } else if (isSent) {
      this.replaceText(await this.server.load());
    } else {
      await this.askToChoose();
    }
  }

  private async askToChoose() {
    const latest = await this.server.load();
    const isDraftNewer = latest.revision !== this.revision;
    const otherText = isDraftNewer
      ? latest.content ?? ''
      : await this.server.loadPublished();
    if (otherText === this.content) {
      this.adopt(latest);
    } else {
      this.update({ saveState: 'conflict', otherText });
    }
  }

  private recoverUnsentText() {
    const unsent = this.local.read(this.entityId);
    if (!unsent || unsent.content === this.content) {
      this.local.remove(this.entityId);

      return;
    }
    const otherText = this.content;
    this.content = unsent.content;
    if (unsent.revision === this.revision && unsent.base === this.base) {
      this.recovered = {
        textBefore: otherText,
        hadDraft: this.snapshot.hasDraft,
      };
      this.update({
        saveState: 'saving',
        recoveredFrom: unsent.typedAt ?? Date.now(),
      });
      this.saveSoon();
    } else {
      this.update({ saveState: 'conflict', otherText });
    }
  }

  private adopt(draft?: ContentDraft) {
    if (draft) {
      this.revision = draft.revision;
      this.base = draft.base;
    }
    const isSent = this.content === this.sentContent;
    if (isSent) {
      this.local.remove(this.entityId);
    }
    this.update({
      saveState: isSent ? 'saved' : 'saving',
      hasDraft: Boolean(this.revision),
      savedAt: draft?.updatedAt ?? this.snapshot.savedAt,
      startedAt: draft?.startedAt,
      otherText: undefined,
    });
  }

  private replaceText(draft: ContentDraft) {
    this.content = draft.content ?? '';
    this.sentContent = this.content;
    this.adopt(draft);
    this.update({ textVersion: this.snapshot.textVersion + 1 });
  }

  private keepOnDevice() {
    const isKeptOnDevice = this.local.write(this.entityId, {
      content: this.content,
      revision: this.revision,
      base: this.base,
      typedAt: Date.now(),
    });
    if (isKeptOnDevice !== this.snapshot.isKeptOnDevice) {
      this.update({ isKeptOnDevice });
    }
  }

  private enqueue<T>(task: () => Promise<T>): Promise<T> {
    const result = this.queue.then(task);
    this.queue = result.catch(() => undefined);

    return result;
  }

  private update(change: Partial<DraftSnapshot>) {
    this.snapshot = { ...this.snapshot, ...change };
    this.listeners.forEach((listener) => listener());
  }
}
