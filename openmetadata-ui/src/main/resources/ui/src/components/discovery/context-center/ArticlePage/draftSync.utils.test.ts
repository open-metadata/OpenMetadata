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

import { ContentDraft } from '../../../../generated/type/contentDraft';
import { DraftServer, LocalText, LocalTextStore } from './draftSync.types';
import { DraftSync } from './draftSync.utils';

const ID = 'article-1';
const PUBLISHED = 'Refunds take five days.';

const outdated = { response: { status: 412 } };
const unreachable = { message: 'Network Error' };
const gone = { response: { status: 404 } };
const broken = { response: { status: 500 } };

/** Behaves like the drafts API: it refuses a save that was not made from its latest state. */
class FakeServer implements DraftServer {
  public published = PUBLISHED;
  public draft?: { content: string; revision: string; base: string };
  public isReachable = true;
  public isGone = false;
  public isBroken = false;
  public savedTexts: string[] = [];
  private count = 0;

  private toDraft = (): ContentDraft => ({
    entityId: ID,
    content: this.draft?.content ?? this.published,
    revision: this.draft?.revision,
    base: this.draft?.base ?? `hash of ${this.published}`,
    publishedBase: `hash of ${this.published}`,
  });

  public load = async () => this.toDraft();

  public loadPublished = async () => this.published;

  public save: DraftServer['save'] = async ({ content, revision, base }) => {
    if (!this.isReachable) {
      throw unreachable;
    }
    if (this.isGone) {
      throw gone;
    }
    if (this.isBroken) {
      throw broken;
    }
    if (revision !== this.draft?.revision) {
      throw outdated;
    }
    this.count += 1;
    this.draft = { content, base, revision: `r${this.count}` };
    this.savedTexts.push(content);

    return this.toDraft();
  };

  public publish: DraftServer['publish'] = async (revision) => {
    if (
      this.draft?.revision !== revision ||
      this.draft.base !== `hash of ${this.published}`
    ) {
      throw outdated;
    }
    this.published = this.draft.content;
    this.draft = undefined;

    return this.toDraft();
  };

  public discard = async () => {
    this.draft = undefined;
  };
}

const createLocal = (initial?: LocalText, hasRoom = true) => {
  let text = initial;
  const store: LocalTextStore = {
    read: () => text,
    write: (_, next) => {
      text = hasRoom ? next : text;

      return hasRoom;
    },
    remove: () => {
      text = undefined;
    },
  };

  return { store, read: () => text };
};

const open = async (server: FakeServer, local = createLocal()) =>
  new DraftSync(ID, await server.load(), server, local.store);

describe('DraftSync', () => {
  beforeEach(() => {
    jest.useFakeTimers();
  });

  afterEach(() => {
    jest.useRealTimers();
  });

  it('keeps a keystroke on the device before the server has it', async () => {
    const server = new FakeServer();
    const local = createLocal();
    const sync = await open(server, local);

    sync.change('Refunds');

    expect(local.read()?.content).toBe('Refunds');
    expect(server.savedTexts).toEqual([]);
    expect(sync.getSnapshot().saveState).toBe('saving');
  });

  it('saves 0.8 seconds after a pause and then drops the copy on the device', async () => {
    const server = new FakeServer();
    const local = createLocal();
    const sync = await open(server, local);

    sync.change('Refunds take three days.');
    await jest.advanceTimersByTimeAsync(799);

    expect(server.savedTexts).toEqual([]);

    await jest.advanceTimersByTimeAsync(1);

    expect(server.savedTexts).toEqual(['Refunds take three days.']);
    expect(local.read()).toBeUndefined();
    expect(sync.getSnapshot()).toMatchObject({
      saveState: 'saved',
      hasDraft: true,
    });
  });

  it('still saves when the device has no room, and says there is no copy', async () => {
    const server = new FakeServer();
    server.isReachable = false;
    const sync = await open(server, createLocal(undefined, false));

    sync.change('Refunds');
    await jest.advanceTimersByTimeAsync(800);

    expect(sync.getSnapshot()).toMatchObject({
      saveState: 'offline',
      isKeptOnDevice: false,
    });

    server.isReachable = true;
    await sync.flush();

    expect(server.savedTexts).toEqual(['Refunds']);
  });

  it('says that text for an article that is gone is not saved, rather than offline', async () => {
    const server = new FakeServer();
    const local = createLocal();
    const sync = await open(server, local);
    server.isGone = true;

    sync.change('Refunds');
    await jest.advanceTimersByTimeAsync(800);

    expect(sync.getSnapshot().saveState).toBe('refused');
    expect(local.read()?.content).toBe('Refunds');
  });

  it('says a save the server failed is not saved, rather than offline, and can be sent again', async () => {
    const server = new FakeServer();
    const local = createLocal();
    const sync = await open(server, local);
    server.isBroken = true;

    sync.change('Refunds');
    await jest.advanceTimersByTimeAsync(800);

    expect(sync.getSnapshot().saveState).toBe('failed');
    expect(local.read()?.content).toBe('Refunds');

    server.isBroken = false;
    await sync.flush();

    expect(server.savedTexts).toEqual(['Refunds']);
    expect(sync.getSnapshot().saveState).toBe('saved');
  });

  it('leaves no copy on the device of words that were typed and taken back', async () => {
    const server = new FakeServer();
    const local = createLocal();
    const sync = await open(server, local);

    sync.change(`${PUBLISHED} Or`);
    sync.change(PUBLISHED);
    await jest.advanceTimersByTimeAsync(800);

    expect(local.read()).toBeUndefined();
    expect(server.savedTexts).toEqual([]);
    expect(sync.getSnapshot().saveState).toBe('saved');
  });

  it('saves at least every 3 seconds while typing goes on', async () => {
    const server = new FakeServer();
    const sync = await open(server);

    for (let length = 1; length <= 7; length++) {
      sync.change('x'.repeat(length));
      await jest.advanceTimersByTimeAsync(500);
    }

    expect(server.savedTexts).toHaveLength(1);
  });

  it('keeps text typed offline and sends it when flushed again', async () => {
    const server = new FakeServer();
    server.isReachable = false;
    const local = createLocal();
    const sync = await open(server, local);

    sync.change('Typed offline');
    await jest.advanceTimersByTimeAsync(800);

    expect(sync.getSnapshot().saveState).toBe('offline');
    expect(local.read()?.content).toBe('Typed offline');

    server.isReachable = true;
    await sync.flush();

    expect(server.draft?.content).toBe('Typed offline');
    expect(sync.getSnapshot().saveState).toBe('saved');
  });

  it('brings back text that never reached the server', async () => {
    const server = new FakeServer();
    const { base } = await server.load();
    const sync = await open(
      server,
      createLocal({ content: 'Typed before a crash', base })
    );

    expect(sync.getText()).toBe('Typed before a crash');

    await sync.flush();

    expect(server.draft?.content).toBe('Typed before a crash');
  });

  it('says when the text it brought back was typed, until that is dismissed', async () => {
    const server = new FakeServer();
    const { base } = await server.load();
    const sync = await open(
      server,
      createLocal({ content: 'Typed before a crash', base, typedAt: 1234 })
    );

    expect(sync.getSnapshot().recoveredFrom).toBe(1234);

    sync.dismissRecovered();

    expect(sync.getSnapshot().recoveredFrom).toBeUndefined();
    expect(sync.getText()).toBe('Typed before a crash');
  });

  it('drops the text it brought back and leaves no draft when there was none', async () => {
    const server = new FakeServer();
    const { base } = await server.load();
    const local = createLocal({ content: 'Typed before a crash', base });
    const sync = await open(server, local);
    await sync.flush();

    await sync.discardRecovered();

    expect(sync.getText()).toBe(server.published);
    expect(server.draft).toBeUndefined();
    expect(local.read()).toBeUndefined();
    expect(sync.getSnapshot().textVersion).toBe(1);
  });

  it('keeps the draft that was there when it drops the text it brought back', async () => {
    const server = new FakeServer();
    const { base } = await server.load();
    const { revision } = await server.save({ content: 'Shared draft', base });
    const sync = await open(
      server,
      createLocal({ content: 'Typed before a crash', base, revision })
    );
    await sync.flush();

    await sync.discardRecovered();

    expect(sync.getText()).toBe('Shared draft');
    expect(server.draft?.content).toBe('Shared draft');
  });

  it('shows both versions when someone else saved first, and saves the chosen one', async () => {
    const server = new FakeServer();
    const mine = await open(server);
    const theirs = await open(server);
    theirs.change('Theirs');
    await theirs.flush();

    mine.change('Mine');

    await expect(mine.flush()).rejects.toBe(outdated);
    expect(mine.getSnapshot()).toMatchObject({
      saveState: 'conflict',
      otherText: 'Theirs',
    });
    expect(server.draft?.content).toBe('Theirs');

    await mine.keepMine();

    expect(server.draft?.content).toBe('Mine');
    expect(mine.getSnapshot().saveState).toBe('saved');
  });

  it.each([
    [unreachable, 'offline'],
    [broken, 'failed'],
    [gone, 'refused'],
  ])(
    'does not go on saying it saves when the other version cannot be read: %j',
    async (failure, saveState) => {
      const server = new FakeServer();
      const local = createLocal();
      const mine = await open(server, local);
      const theirs = await open(server);
      theirs.change('Theirs');
      await theirs.flush();
      server.load = async () => {
        throw failure;
      };
      mine.change('Mine');

      await expect(mine.flush()).rejects.toBe(outdated);

      expect(mine.getSnapshot().saveState).toBe(saveState);
      expect(local.read()?.content).toBe('Mine');
    }
  );

  it('takes the other version when that one is chosen', async () => {
    const server = new FakeServer();
    const mine = await open(server);
    const theirs = await open(server);
    theirs.change('Theirs');
    await theirs.flush();
    mine.change('Mine');
    await mine.flush().catch(() => undefined);

    await mine.takeOther();

    expect(mine.getText()).toBe('Theirs');
    expect(mine.getSnapshot()).toMatchObject({
      saveState: 'saved',
      textVersion: 1,
    });
  });

  describe('when the other version changes while someone chooses', () => {
    const openConflict = async () => {
      const server = new FakeServer();
      const mine = await open(server);
      const theirs = await open(server);
      theirs.change('Theirs');
      await theirs.flush();
      mine.change('Mine');
      await mine.flush().catch(() => undefined);
      theirs.change('Theirs, longer');
      await theirs.flush();

      return { mine, server };
    };

    it.each(['keepMine', 'takeOther'] as const)(
      '%s asks again and overwrites nothing',
      async (choose) => {
        const { mine, server } = await openConflict();

        await mine[choose]();

        expect(server.draft?.content).toBe('Theirs, longer');
        expect(mine.getText()).toBe('Mine');
        expect(mine.getSnapshot()).toMatchObject({
          saveState: 'conflict',
          otherText: 'Theirs, longer',
          hasOtherChanged: true,
        });

        await mine.keepMine();

        expect(server.draft?.content).toBe('Mine');
        expect(mine.getSnapshot()).toMatchObject({
          saveState: 'saved',
          hasOtherChanged: false,
        });
      }
    );

    it('asks again when the text was published meanwhile', async () => {
      const { mine, server } = await openConflict();
      await mine.keepMine();
      server.published = 'Published elsewhere';

      await mine.takeOther();

      expect(server.draft?.content).toBe('Theirs, longer');
      expect(mine.getSnapshot().otherText).toBe('Published elsewhere');
    });

    it('checks text brought back from the device the same way', async () => {
      const server = new FakeServer();
      const theirs = await open(server);
      theirs.change('Theirs');
      await theirs.flush();
      const mine = await open(
        server,
        createLocal({ content: 'Mine', base: 'old' })
      );
      theirs.change('Theirs, longer');
      await theirs.flush();

      await mine.keepMine();

      expect(server.draft?.content).toBe('Theirs, longer');
      expect(mine.getSnapshot().otherText).toBe('Theirs, longer');
    });
  });

  it('shows newer text when asked to, unless there is unsent text here', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    const theirs = await open(server);
    theirs.change('Theirs');
    await theirs.flush();

    await sync.refresh();

    expect(sync.getText()).toBe('Theirs');

    theirs.change('Theirs, longer');
    await theirs.flush();
    sync.change('Mine');
    await sync.refresh();

    expect(sync.getText()).toBe('Mine');
  });

  it('can be published after someone else published the same text', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    sync.change('The same');
    await sync.flush();
    server.published = 'The same';

    await expect(sync.publish()).rejects.toBe(outdated);

    await jest.advanceTimersByTimeAsync(800);

    expect(sync.getSnapshot().saveState).toBe('saved');
    await expect(sync.publish()).resolves.toBe(true);
  });

  it('publishes the latest text and leaves no draft', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    sync.change('Refunds take three days.');

    await sync.publish();

    expect(server.published).toBe('Refunds take three days.');
    expect(sync.getSnapshot().hasDraft).toBe(false);
  });

  it('says when a publish waits for an approval, and keeps the draft', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    sync.change('Refunds take three days.');
    server.publish = () => server.load();

    await expect(sync.publish()).resolves.toBe(false);

    expect(sync.getSnapshot()).toMatchObject({
      hasDraft: true,
      saveState: 'saved',
    });
  });

  it('knows what is left after a publish without asking again', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    sync.change('Refunds take three days.');
    server.load = async () => {
      throw unreachable;
    };

    await expect(sync.publish()).resolves.toBe(true);

    expect(sync.getSnapshot()).toMatchObject({
      hasDraft: false,
      saveState: 'saved',
    });
  });

  it('does not publish over text that was changed elsewhere', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    sync.change('Mine');
    await sync.flush();
    server.published = 'Changed elsewhere';

    await expect(sync.publish()).rejects.toBe(outdated);

    expect(server.published).toBe('Changed elsewhere');
    expect(sync.getSnapshot()).toMatchObject({
      saveState: 'conflict',
      otherText: 'Changed elsewhere',
    });
  });

  it('keeps typing on after a publish', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    sync.change('First');
    await sync.publish();

    sync.change('Second');
    await sync.flush();

    expect(server.published).toBe('First');
    expect(server.draft?.content).toBe('Second');
  });

  describe('a change made with a decision', () => {
    const decide = async (
      server: FakeServer,
      sync: DraftSync,
      error: unknown
    ) =>
      expect(
        sync.commit(
          'Accepted text',
          () => Promise.reject(error),
          () => sync.change(server.published)
        )
      ).rejects.toBe(error);

    it('keeps what is typed while it waits for another request', async () => {
      const server = new FakeServer();
      const sync = await open(server);
      sync.change('Refunds take');
      const saving = sync.flush();
      const decided = sync.commit(
        'Refunds take three',
        (request) => server.save(request),
        jest.fn()
      );

      sync.change('Refunds take three days');
      await Promise.all([saving, decided]);

      expect(sync.getText()).toBe('Refunds take three days');
      expect(server.draft?.content).toBe('Refunds take three days');
    });

    it('is taken back when the server cannot be reached', async () => {
      const server = new FakeServer();
      const sync = await open(server);

      await decide(server, sync, unreachable);

      expect(sync.getText()).toBe(server.published);
      expect(sync.getSnapshot().saveState).toBe('saved');
    });

    it.each([
      ['came too late', 409],
      ['is not theirs to make', 403],
    ])(
      'leaves what was typed meanwhile to the next save when it %s',
      async (_why, status) => {
        const server = new FakeServer();
        const sync = await open(server);
        const refused = { response: { status } };

        await sync
          .commit(
            'Decided',
            async () => {
              throw refused;
            },
            () => sync.change('Typed meanwhile')
          )
          .catch(() => undefined);

        expect(sync.getSnapshot().otherText).toBeUndefined();

        await jest.advanceTimersByTimeAsync(800);

        expect(server.draft?.content).toBe('Typed meanwhile');
        expect(sync.getSnapshot().saveState).toBe('saved');
      }
    );

    it('gives way to newer text when the person had nothing unsent', async () => {
      const server = new FakeServer();
      const sync = await open(server);
      const theirs = await open(server);
      theirs.change('Theirs');
      await theirs.flush();

      await decide(server, sync, outdated);

      expect(sync.getText()).toBe('Theirs');
      expect(sync.getSnapshot()).toMatchObject({
        saveState: 'saved',
        otherText: undefined,
        textVersion: 1,
      });
    });

    it('is taken back at once while two versions wait for a choice', async () => {
      const server = new FakeServer();
      const { base } = await server.load();
      const sync = await open(
        server,
        createLocal({ content: 'Mine', base, revision: 'an older one' })
      );
      const revert = jest.fn();

      await expect(
        sync.commit('Accepted text', () => server.load(), revert)
      ).rejects.toThrow('choose');
      expect(revert).toHaveBeenCalledTimes(1);
    });
  });

  it('goes back to the published text when the draft is discarded', async () => {
    const server = new FakeServer();
    const sync = await open(server);
    sync.change('Never mind');
    await sync.flush();

    await sync.discard();

    expect(sync.getText()).toBe(PUBLISHED);
    expect(sync.getSnapshot()).toMatchObject({
      hasDraft: false,
      textVersion: 1,
    });
  });
});
