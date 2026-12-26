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
import { isMissingOrClosed } from '../../../../utils/APIUtils';
import {
  DraftSaveState,
  DraftServer,
  DraftSnapshot,
  LocalTextStore,
} from './draftSync.types';

const SAVE_AFTER_PAUSE_MS = 800;
const SAVE_AT_LEAST_EVERY_MS = 3000;

const isRefusedAsOutdated = (error: unknown) =>
  (error as AxiosError).response?.status === HttpStatusCode.PreconditionFailed;

/** Only a request that got no answer is a lost connection. */
const getUnsentState = (error: unknown): DraftSaveState => {
  let state: DraftSaveState = 'offline';
  // Archived, deleted, or no longer theirs to edit: trying again does not help.
  if (isMissingOrClosed(error)) {
    state = 'refused';
  } else if ((error as AxiosError).response) {
    state = 'failed';
  }

  return state;
};

/** Someone else already accepted or rejected what came with the text; the text itself is fine. */
export const isAlreadyDecided = (error: unknown) =>
  (error as AxiosError).response?.status === HttpStatusCode.Conflict;

/** No longer an owner, or no longer let into the article at all. */
export const isForbidden = (error: unknown) =>
  (error as AxiosError).response?.status === HttpStatusCode.Forbidden;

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
  /** Unset when the server has another text, or this one made from an older published text. */
  private sentContent?: string;
  private revision?: string;
  private base: string;
  /** What the server had when the person was asked to choose between two versions. */
  private compared?: Pick<ContentDraft, 'publishedBase' | 'revision'>;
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
    this.recoverUnsentText(draft);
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
   * is refused, `revert` takes the change out of the text again before anything is compared. It may
   * have to wait for another request, and what is typed until then goes along.
   */
  public commit(
    content: string,
    store: (request: SaveContentDraft) => Promise<ContentDraft | undefined>,
    revert: () => void
  ): Promise<void> {
    this.saveSoon.cancel();
    this.content = content;

    return this.enqueue(() =>
      this.send(store, { isForced: true, onFailure: revert })
    );
  }

  /** Whether readers have the text now. Otherwise it waits for an approval and is still a draft. */
  public async publish(): Promise<boolean> {
    let isPublished = true;
    await this.flush();
    await this.enqueue(async () => {
      if (!this.revision) {
        return;
      }
      try {
        const left = await this.server.publish(this.revision);
        isPublished = left.revision !== this.revision;
        this.adopt(left);
      } catch (error) {
        if (isRefusedAsOutdated(error)) {
          await this.askToChoose();
        }

        throw error;
      }
    });
    if (this.content !== this.sentContent) {
      this.saveSoon();
    }

    return isPublished;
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

  /** Shows what someone else saved, unless there is text here that the server does not have. */
  public refresh = () =>
    this.enqueue(async () => {
      const latest = await this.server.load();
      if (
        this.content === this.sentContent &&
        latest.revision !== this.revision
      ) {
        this.replaceText(latest);
      }
    });

  public keepMine = () => this.choose(() => undefined);

  public takeOther = () =>
    this.choose(() => {
      this.content = this.snapshot.otherText ?? '';
      this.update({ textVersion: this.snapshot.textVersion + 1 });
    });

  /** Leaves text that could not be sent on the device for the next visit. */
  public dispose() {
    this.saveSoon.flush();
    this.listeners.clear();
  }

  /** Saves the chosen text over the other one, unless that is no longer the one they saw. */
  private async choose(take: () => void): Promise<void> {
    const latest = await this.server.load();
    const isAsCompared =
      latest.revision === this.compared?.revision &&
      latest.publishedBase === this.compared?.publishedBase;
    if (!isAsCompared) {
      await this.showBoth(latest, true);

      return;
    }
    take();
    this.revision = latest.revision;
    this.base = latest.publishedBase;
    this.update({
      saveState: 'saving',
      otherText: undefined,
      hasOtherChanged: false,
    });
    await this.enqueue(() =>
      this.send((request) => this.server.save(request), { isForced: true })
    );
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
      // Typed and taken back: a copy left here would come back later as somebody's other edit.
      this.local.remove(this.entityId);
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
      await this.handleFailure(error, isForced && isForbidden(error));

      throw error;
    }
    if (this.content !== this.sentContent) {
      this.keepOnDevice();
      this.saveSoon();
    }
  }

  /** The text can be fine when only what came with it was refused, so it is sent by itself. */
  private async handleFailure(error: unknown, isOnlyDecision: boolean) {
    const isSent = this.content === this.sentContent;
    if (!isSent) {
      this.keepOnDevice();
    }
    if (isAlreadyDecided(error) || isOnlyDecision) {
      this.update({ saveState: isSent ? 'saved' : 'saving' });
      if (!isSent) {
        this.saveSoon();
      }
    } else if (!isRefusedAsOutdated(error)) {
      this.update({ saveState: isSent ? 'saved' : getUnsentState(error) });
    } else {
      await this.showNewer(isSent);
    }
  }

  /** Shows what the server has instead, or that it could not be asked. */
  private async showNewer(isSent: boolean) {
    try {
      if (isSent) {
        this.replaceText(await this.server.load());
      } else {
        await this.askToChoose();
      }
    } catch (error) {
      this.update({ saveState: isSent ? 'saved' : getUnsentState(error) });
    }
  }

  private async askToChoose() {
    await this.showBoth(await this.server.load());
  }

  private async showBoth(latest: ContentDraft, hasOtherChanged = false) {
    const known = this.compared ? this.compared.revision : this.revision;
    const isDraftNewer = latest.revision !== known;
    const otherText = isDraftNewer
      ? latest.content ?? ''
      : await this.server.loadPublished();
    if (otherText === this.content) {
      this.adoptSameText(latest);
    } else {
      this.compared = latest;
      this.update({ saveState: 'conflict', otherText, hasOtherChanged });
    }
  }

  /** Two people wrote the same, so there is nothing to choose; what is left is saved as usual. */
  private adoptSameText(latest: ContentDraft) {
    const isStored =
      latest.content === this.content && latest.base === latest.publishedBase;
    this.sentContent = isStored ? this.content : undefined;
    this.adopt(latest);
    this.base = latest.publishedBase;
    if (!isStored) {
      this.saveSoon();
    }
  }

  private recoverUnsentText(draft: ContentDraft) {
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
      this.compared = draft;
      this.update({ saveState: 'conflict', otherText });
    }
  }

  private adopt(draft?: ContentDraft) {
    this.compared = undefined;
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
      hasOtherChanged: false,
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
