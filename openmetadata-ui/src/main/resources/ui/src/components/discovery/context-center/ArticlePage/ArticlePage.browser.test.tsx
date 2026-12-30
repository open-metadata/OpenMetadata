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
 * An article in AI mode: writing, saving and publishing its text, and its modes. The whole signed-in
 * app is real; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { cdp, page, userEvent } from 'vitest/browser';
import { Kind, Status } from '../../../../generated/entity/feed/inlineReview';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  articleBody,
  articleMode,
  AUTOSAVE_WAIT,
  clickTwice,
  goToArticle,
  moveCursor,
  openArticle,
  pickMode,
  typeInArticle,
} from '../../../../test/browser/app-mode/articlePage';
import {
  makeComment,
  makeSuggestion,
} from '../../../../test/browser/fixtures/inlineReviews';
import {
  childOf,
  makeArticle,
} from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
  ENTITY_OPERATIONS,
  Persona,
  servePersona,
} from '../../../../test/browser/fixtures/personas';
import { ADMIN_OWNER } from '../../../../test/browser/fixtures/user';
import { worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { scaled, suiteTimeout } from '../../../../test/browser/timeouts';

/** An AI model is configured, so the agent can be asked. */
const serveAgent = () =>
  worker.use(
    http.get('/api/v1/inlineReviews/agent', () =>
      HttpResponse.json({
        available: true,
        agent: {
          id: 'b2f7c1de-0000-4000-8000-0000000000aa',
          type: 'user',
          name: 'governance-bot',
          displayName: 'Governance Agent',
        },
      })
    )
  );

const WRITER_PICTURE =
  'data:image/gif;base64,R0lGODlhAQABAAAAACH5BAEKAAEALAAAAAABAAEAAAICTAEAOw==';

const ARTICLE = makeArticle(1, {
  displayName: 'Credit Risk Reporting Rules',
  description: '<p>The share of open tradelines past due.</p>',
  version: 0.3,
});

/** Writes as an input method does: letters that change until they are done. */
const compose = async (steps: string[], result: string) => {
  const { send } = cdp() as unknown as {
    send: (method: string, params: object) => Promise<unknown>;
  };
  for (const text of steps) {
    await send('Input.imeSetComposition', {
      text,
      selectionStart: text.length,
      selectionEnd: text.length,
    });
  }
  await send('Input.insertText', { text: result });
};

const body = articleBody;
const status = () => page.getByTestId('article-status');
const saveStatus = () => page.getByTestId('article-save-status');
const publish = () => page.getByTestId('publish-article');

describe('Article page in AI mode', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('typing is saved to the draft and leaves the published text alone', async () => {
    const { pages, drafts } = await openArticle(ADMIN, ARTICLE);
    await typeInArticle(' Reported monthly.');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain('past due. Reported monthly.');
    await expect.element(saveStatus()).toHaveTextContent('Saved');
    await expect
      .element(status())
      .toHaveTextContent('Agents read v0.3 until you publish');
    expect(pages.patches).toHaveLength(0);
  });

  test('publishing sends the last saved text and ends the draft', async () => {
    const { drafts } = await openArticle(ADMIN, ARTICLE);
    await typeInArticle(' More.');

    await expect.element(publish()).toHaveTextContent('Publish v0.4');

    await userEvent.click(publish());

    await expect.poll(() => drafts.published).toEqual(['revision-1']);
    await expect.element(publish()).not.toBeInTheDocument();
    await expect.element(status()).toHaveTextContent('Approved');

    await networkIdle();
  });

  test('a second click on Publish while the first is sent does nothing', async () => {
    const { drafts } = await openArticle(ADMIN, ARTICLE);
    await typeInArticle(' More.');

    await expect.element(publish()).toBeVisible();

    clickTwice(publish());

    await expect.element(publish()).not.toBeInTheDocument();
    expect(drafts.published).toEqual(['revision-1']);

    await networkIdle();
  });

  test('publishing says when the text first has to be approved', async () => {
    const { drafts } = await openArticle(ADMIN, ARTICLE);
    drafts.holdForApproval();
    await typeInArticle(' More.');
    await userEvent.click(publish());

    await expect
      .element(page.getByText('Sent for approval.', { exact: false }))
      .toBeVisible();
    expect(drafts.published).toEqual(['revision-1']);
    await expect
      .element(status())
      .toHaveTextContent('Agents read v0.3 until you publish');
    await expect.element(publish()).toBeVisible();

    await networkIdle();
  });

  test('an article that could not be loaded says so and loads when asked again', async () => {
    let isBroken = true;
    await goToArticle(ADMIN, ARTICLE, [], () =>
      worker.use(
        http.get('/api/v1/contextCenter/pages/name/:fqn', () =>
          isBroken
            ? HttpResponse.json({ code: 500 }, { status: 500 })
            : undefined
        )
      )
    );
    const reload = page.getByRole('button', { name: 'Reload' });

    await expect.element(reload, { timeout: scaled(60_000) }).toBeVisible();
    await expect.element(page.getByText('No Article')).not.toBeInTheDocument();

    isBroken = false;
    await userEvent.click(reload);

    await expect.element(body()).toHaveTextContent('open tradelines');

    await networkIdle();
  });

  test('someone who may only rename an article changes its title and not its text', async () => {
    const { pages } = await openArticle(
      {
        ...DENIED_EVERY_OPERATION,
        allowed: [Operation.ViewAll, Operation.EditDisplayName],
        denied: [],
      },
      ARTICLE
    );
    await userEvent.fill(page.getByTestId('article-title'), 'Credit Rules');

    await expect
      .poll(() => pages.patches.at(-1)?.ops, AUTOSAVE_WAIT)
      .toEqual([{ op: 'add', path: '/displayName', value: 'Credit Rules' }]);
    await expect.element(body()).toHaveAttribute('contenteditable', 'false');

    await networkIdle();
  });

  test('a title changed back while it is being saved is saved as it shows', async () => {
    const { pages } = await openArticle(ADMIN, ARTICLE);
    const { release } = pages.hold();
    const title = page.getByTestId('article-title');
    await userEvent.fill(title, 'Credit Rules');

    await expect.poll(pages.held, AUTOSAVE_WAIT).toBe(1);

    await userEvent.fill(title, 'Credit Risk Reporting Rules');
    release();

    await expect
      .poll(() => pages.patches.flatMap(({ ops }) => ops), AUTOSAVE_WAIT)
      .toMatchObject([
        { path: '/displayName', value: 'Credit Rules' },
        { path: '/displayName', value: 'Credit Risk Reporting Rules' },
      ]);
    await expect.element(title).toHaveValue('Credit Risk Reporting Rules');

    await networkIdle();
  });

  test('text typed without a connection is kept and sent when it returns', async () => {
    const { drafts } = await openArticle(ADMIN, ARTICLE);
    drafts.setOffline(true);
    await typeInArticle(' Offline.');

    await expect
      .element(saveStatus(), AUTOSAVE_WAIT)
      .toHaveTextContent('Offline, kept on this device');

    drafts.setOffline(false);
    window.dispatchEvent(new Event('online'));

    await expect.poll(() => drafts.saves.at(-1)?.content).toContain('Offline.');
    await expect.element(saveStatus()).toHaveTextContent('Saved');
  });

  test('Saved tells whether there is anything readers do not see yet', async () => {
    await openArticle(ADMIN, ARTICLE);
    await userEvent.click(saveStatus());

    await expect
      .element(page.getByText('There are no unpublished changes'))
      .toBeVisible();

    await userEvent.click(saveStatus());
    await typeInArticle(' Reported monthly.');

    await expect
      .element(status(), AUTOSAVE_WAIT)
      .toHaveTextContent('Agents read v0.3 until you publish');

    await userEvent.click(saveStatus());

    await expect
      .element(page.getByText(/^Saved at .+\. Readers and agents see it/))
      .toBeVisible();
  });

  test('someone without edit rights is not offered Editing and cannot type', async () => {
    await openArticle(DENIED_EVERY_OPERATION, ARTICLE);

    expect(saveStatus().elements()).toHaveLength(0);

    await expect.element(articleMode()).toHaveAccessibleName('Mode: Viewing');

    await userEvent.click(articleMode());
    const modes = page.getByRole('menuitemradio');

    await expect.element(modes.first()).toHaveTextContent(/^Suggesting/);
    await expect.element(modes.last()).toHaveTextContent(/^Viewing/);
    await expect.element(modes.last()).toHaveFocus();
    expect(modes.elements()).toHaveLength(2);

    await userEvent.keyboard('{Escape}');

    await expect.element(articleMode()).toHaveFocus();
    await expect.element(body()).toHaveAttribute('contenteditable', 'false');
  });

  test('maximize leaves only the text and Escape brings the rest back', async () => {
    await openArticle(ADMIN, ARTICLE);
    const breadcrumb = page
      .getByTestId('article-header')
      .getByRole('navigation', { name: 'Breadcrumb' });
    const addSubArticle = page
      .getByTestId('article-page')
      .getByRole('button', { name: 'New sub-article' });

    await expect.element(addSubArticle).toBeVisible();

    await userEvent.click(page.getByRole('button', { name: 'Maximize' }));

    await expect.element(breadcrumb).not.toBeInTheDocument();
    await expect.element(addSubArticle).not.toBeInTheDocument();

    await userEvent.keyboard('{Escape}');

    await expect.element(breadcrumb).toBeVisible();
    await expect.element(addSubArticle).toBeVisible();
  });
});

describe(
  'Voting on, following and deleting an article',
  suiteTimeout(120_000),
  () => {
    beforeEach(() => localStorage.clear());

    const helpful = () =>
      page.getByRole('button', { name: 'Helpful', exact: true });
    const notHelpful = () => page.getByRole('button', { name: 'Not helpful' });
    const social = () => page.getByTestId('article-social');
    const openMenu = () =>
      userEvent.click(page.getByRole('button', { name: 'More actions' }));
    const menuItem = (name: string) => page.getByRole('menuitem', { name });

    test('a reader votes, changes the vote and takes it back', async () => {
      const { pages } = await openArticle(DENIED_EVERY_OPERATION, ARTICLE);

      await userEvent.click(helpful());

      await expect.element(helpful()).toHaveAttribute('aria-pressed', 'true');
      await expect.element(helpful()).toHaveTextContent('1');

      await userEvent.click(notHelpful());

      await expect
        .element(notHelpful())
        .toHaveAttribute('aria-pressed', 'true');
      await expect.element(helpful()).toHaveTextContent('0');

      await userEvent.click(notHelpful());

      await expect
        .element(notHelpful())
        .toHaveAttribute('aria-pressed', 'false');
      expect(pages.votes).toEqual(['votedUp', 'votedDown', 'unVoted']);
    });

    test('following from the page shows in the menu, which also stops it', async () => {
      await openArticle(DENIED_EVERY_OPERATION, ARTICLE);
      await userEvent.click(social().getByRole('button', { name: 'Follow' }));

      await expect
        .element(social().getByRole('button', { name: 'Following' }))
        .toHaveTextContent('Following1');

      await openMenu();
      await userEvent.click(menuItem('Unfollow'));

      await expect
        .element(social().getByRole('button', { name: 'Follow' }))
        .toHaveTextContent('Follow0');
    });

    test('the menu is used by keyboard, and Escape keeps the page maximized', async () => {
      await openArticle(ADMIN, ARTICLE);
      await userEvent.click(page.getByRole('button', { name: 'Maximize' }));
      await openMenu();

      await expect.element(menuItem('Copy link')).toHaveFocus();

      await userEvent.keyboard('{ArrowDown}');

      await expect.element(menuItem('Follow')).toHaveFocus();

      await userEvent.keyboard('{Escape}');

      await expect
        .element(page.getByRole('button', { name: 'More actions' }))
        .toHaveFocus();
      await expect
        .element(page.getByRole('button', { name: 'Exit' }))
        .toBeVisible();
    });

    test('an article nobody can read yet cannot be voted on', async () => {
      await openArticle(ADMIN, { ...ARTICLE, description: '' });

      await expect
        .element(social().getByRole('button', { name: 'Follow' }))
        .toBeVisible();
      await expect.element(helpful()).not.toBeInTheDocument();
    });

    test('someone who may not delete is not offered it', async () => {
      await openArticle(DENIED_EVERY_OPERATION, ARTICLE);
      await openMenu();

      await expect.element(menuItem('Copy link')).toBeVisible();
      await expect.element(menuItem('Delete article')).not.toBeInTheDocument();
    });

    test('deleting asks first, says what goes with it and moves it to Archive', async () => {
      const parent = makeArticle(4, {
        displayName: 'Bureau Guide',
        description: '<p>How to read bureau files.</p>',
      });
      const child = childOf(
        makeArticle(5, {
          fullyQualifiedName: `${parent.fullyQualifiedName}.sub`,
        }),
        parent
      );
      const { pages } = await openArticle(ADMIN, parent, [], undefined, [
        child,
      ]);
      const dialog = page.getByRole('dialog', {
        name: 'Delete Bureau Guide',
      });
      await openMenu();
      await userEvent.click(menuItem('Delete article'));

      await expect
        .element(dialog)
        .toHaveTextContent(
          'This also deletes its sub-article. It moves to Archive'
        );

      await userEvent.keyboard('{Escape}');

      await expect.element(dialog).not.toBeInTheDocument();
      expect(pages.deletes).toHaveLength(0);

      await openMenu();
      await userEvent.click(menuItem('Delete article'));
      await userEvent.click(dialog.getByRole('button', { name: 'Delete' }));

      await expect
        .poll(() => window.location.pathname)
        .toBe('/context-center/articles');
      expect(pages.current(parent.id)?.deleted).toBe(true);
      expect(pages.current(child.id)?.deleted).toBe(true);
    });

    test('deleting says so when the sub-articles could not be counted', async () => {
      await openArticle(ADMIN, ARTICLE, [], () =>
        worker.use(
          http.get('/api/v1/search/query', ({ request }) => {
            const isCount =
              new URL(request.url).searchParams.get('size') === '0';

            return isCount
              ? HttpResponse.json({ code: 400 }, { status: 400 })
              : undefined;
          })
        )
      );
      await openMenu();
      await userEvent.click(menuItem('Delete article'));

      await expect
        .element(page.getByTestId('delete-modal'))
        .toHaveTextContent('Its sub-articles couldn’t be counted.');
    });

    test('an archived article says so, cannot be written in, and can be restored', async () => {
      await openArticle(ADMIN, { ...ARTICLE, deleted: true });
      const note = page.getByTestId('article-archived');

      await expect
        .element(note)
        .toHaveTextContent('This article is in Archive');
      await expect.element(social()).not.toBeInTheDocument();
      await expect.element(body()).toHaveAttribute('contenteditable', 'false');

      await userEvent.click(articleMode());

      expect(page.getByRole('menuitemradio').elements()).toHaveLength(1);

      await userEvent.keyboard('{Escape}');
      await userEvent.click(note.getByRole('button', { name: 'Restore' }));

      await expect.element(social()).toBeVisible();
      await expect.element(note).not.toBeInTheDocument();
      await expect.element(body()).toHaveAttribute('contenteditable', 'true');
    });
  }
);

describe(
  'Comments and suggestions on an article',
  suiteTimeout(120_000),
  () => {
    beforeEach(() => localStorage.clear());

    const REVIEWED = makeArticle(2, {
      displayName: 'PII Handling',
      description:
        '<p>The share of open rows.</p><p>Withhold address.</p><p>Mask dob.</p>',
      version: 0.5,
      owners: [ADMIN_OWNER],
    });
    const ADDRESS = makeSuggestion(
      1,
      'Withhold address',
      'Withhold any address'
    );
    const DOB = makeSuggestion(2, 'Mask dob', 'Mask dob and phone');
    const COMMENT = makeComment(3, 'open rows', { message: 'Which rows?' });
    const column = () => page.getByRole('complementary', { name: 'Comments' });
    const noReviews = () => page.getByTestId('no-reviews');
    const card = (text: string) =>
      column().getByRole('article').filter({ hasText: text });
    const change = (text: string) =>
      body().getByRole('insertion').filter({ hasText: text });
    const askToSayInFull = async () => {
      await userEvent.tripleClick(body().getByText('Mask dob.'));
      await userEvent.click(
        page
          .getByRole('toolbar', { name: 'Selected text' })
          .getByRole('button', { name: 'Ask agent' })
      );
      await userEvent.fill(
        column().getByRole('textbox', { name: 'Ask an agent' }),
        'Say it in full'
      );
      await userEvent.click(
        column().getByRole('button', { name: 'Ask', exact: true })
      );
    };

    test('accepting beside the words changes only them, and undo puts the old words back', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        ADDRESS,
        DOB,
      ]);

      await expect.element(change('Withhold any address')).toBeVisible();
      await expect.element(column().getByText('2 changes')).toBeVisible();

      await userEvent.click(
        body().getByRole('button', { name: 'Accept' }).first()
      );

      await expect.poll(() => reviewed.decisions.length).toBe(1);
      expect(reviewed.decisions[0].ids).toEqual([ADDRESS.id]);
      expect(drafts.saves.at(-1)?.content).toBe(
        '<p>The share of open rows.</p><p>Withhold any address.</p><p>Mask dob.</p>'
      );

      await userEvent.click(
        card('Accepted').getByRole('button', { name: 'Undo' })
      );

      await expect.poll(() => reviewed.decisions.length).toBe(2);
      expect(drafts.saves.at(-1)?.content).toContain(
        '<p>Withhold address.</p>'
      );
      await expect.element(change('Withhold any address')).toBeVisible();

      await networkIdle();
    });

    test('a second click on a decision that is being stored does nothing', async () => {
      const { reviewed } = await openArticle(ADMIN, REVIEWED, [ADDRESS, DOB]);
      clickTwice(body().getByRole('button', { name: 'Accept' }).first());

      await expect.element(card('Accepted')).toBeVisible();

      await userEvent.click(card('Mask dob and phone').getByRole('button'));
      clickTwice(column().getByRole('button', { name: 'Reject' }));

      await expect.element(card('Rejected')).toBeVisible();
      expect(reviewed.decisions.map(({ ids }) => ids)).toEqual([
        [ADDRESS.id],
        [DOB.id],
      ]);
      await expect
        .element(page.getByText('no longer in the text', { exact: false }))
        .not.toBeInTheDocument();

      await networkIdle();
    });

    test('undo brings back the links and formats an accepted change replaced', async () => {
      const description =
        '<p>First.</p><p>Mask <a href="https://example.com/dob">the dob</a> <strong>always</strong>.</p>';
      const { drafts } = await openArticle(
        ADMIN,
        { ...REVIEWED, description },
        [makeSuggestion(1, 'Mask the dob always', 'Hide it')]
      );
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect
        .poll(() => drafts.saves.at(-1)?.content)
        .toBe('<p>First.</p><p>Hide it.</p>');

      await userEvent.click(
        column().getByRole('button', { name: 'Undo', exact: true })
      );

      await expect
        .poll(() => drafts.saves.at(-1)?.content)
        .toMatch(/<a [^>]*example\.com\/dob[^>]*>the dob<\/a> <strong>always/);

      await networkIdle();
    });

    test.each([
      ['replaced words', 'Withhold address', 'Withhold any address'],
      ['added words', '', ' of customers'],
      ['deleted words', ' address', ''],
    ])('a refused undo of %s can be tried again', async (_, quote, words) => {
      const suggestion = makeSuggestion(1, quote, words);
      if (!quote) {
        suggestion.anchor = { quote, prefix: 'Withhold address', suffix: '.' };
      }
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        suggestion,
      ]);
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.poll(() => reviewed.decisions.length).toBe(1);
      expect(drafts.saves.at(-1)?.content).not.toContain(
        '<p>Withhold address.</p>'
      );

      const allowDecisions = reviewed.refuseDecisions(500);
      const undo = card('Accepted').getByRole('button', { name: 'Undo' });
      await userEvent.click(undo);

      await expect.poll(reviewed.getFailedCount).toBe(1);

      allowDecisions();
      await userEvent.click(undo);

      await expect.poll(() => reviewed.decisions.length).toBe(2);
      expect(drafts.saves.at(-1)?.content).toBe(REVIEWED.description);

      await networkIdle();
    });

    test('the undo shortcut can be tried again after it was refused', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        ADDRESS,
      ]);
      await userEvent.click(body().getByText('Mask dob.'));
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.poll(() => reviewed.decisions.length).toBe(1);

      const allowDecisions = reviewed.refuseDecisions(500);
      await userEvent.click(body().getByText('Mask dob.'));
      await userEvent.keyboard('{ControlOrMeta>}z{/ControlOrMeta}');

      await expect.poll(reviewed.getFailedCount).toBe(1);
      await expect.element(body()).toHaveTextContent('Withhold any address.');

      allowDecisions();
      await userEvent.keyboard('{ControlOrMeta>}z{/ControlOrMeta}');

      await expect.poll(() => reviewed.decisions.length).toBe(2);
      expect(drafts.saves.at(-1)?.content).toBe(REVIEWED.description);

      await networkIdle();
    });

    test('undo leaves the same words elsewhere alone once the accepted ones were changed', async () => {
      const article = {
        ...REVIEWED,
        description: '<p>Feed the cat</p><p>Walk the dog.</p>',
      };
      const { reviewed } = await openArticle(ADMIN, article, [
        makeSuggestion(6, 'cat', 'dog'),
      ]);
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.element(body()).toHaveTextContent('Feed the dog');

      await userEvent.click(body().getByText('Feed the dog'));
      await moveCursor('{End}');
      await userEvent.keyboard(`${'{Backspace}'.repeat(3)}wolf`);

      await expect.element(body()).toHaveTextContent('Feed the wolf');

      await userEvent.click(
        card('Accepted').getByRole('button', { name: 'Undo' })
      );

      await expect
        .element(
          page.getByText(
            'The words this change is about are no longer in the text.'
          )
        )
        .toBeVisible();
      await expect.element(body()).toHaveTextContent('Walk the dog.');
      expect(reviewed.decisions).toHaveLength(1);

      await networkIdle();
    });

    test('deciding on the open card goes on to the next change in the text', async () => {
      const first = makeSuggestion(4, 'open rows', 'open, reportable rows');
      const article = {
        ...REVIEWED,
        description: `<p>Rules.</p>${REVIEWED.description}`,
      };
      const { reviewed } = await openArticle(ADMIN, article, [
        // Oldest first, as the server sends them; not the order of the text.
        DOB,
        first,
        ADDRESS,
      ]);
      const summary = (text: string) =>
        card(text).getByRole('button', { expanded: true });

      await userEvent.click(change('open, reportable rows'));
      await userEvent.click(
        card('open, reportable rows').getByRole('button', { name: 'Accept' })
      );

      await expect.element(summary('Withhold any address')).toBeVisible();

      await userEvent.click(
        card('Withhold any address').getByRole('button', { name: 'Reject' })
      );

      await expect.element(summary('Mask dob and phone')).toBeVisible();
      expect(reviewed.decisions.map(({ ids }) => ids)).toEqual([
        [first.id],
        [ADDRESS.id],
      ]);

      await networkIdle();
    });

    test('the undo shortcut takes back an accepted change', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        ADDRESS,
      ]);

      await userEvent.click(body().getByText('Mask dob.'));
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.element(card('Accepted')).toBeVisible();
      // Its card goes away by itself; the shortcut still knows the decision.
      await expect
        .element(card('Accepted'), { timeout: 15_000 })
        .not.toBeInTheDocument();

      await userEvent.keyboard('{ControlOrMeta>}z{/ControlOrMeta}');

      await expect.poll(() => reviewed.decisions.length).toBe(2);
      expect(reviewed.decisions[1]).toMatchObject({
        ids: [ADDRESS.id],
        status: Status.Open,
      });
      expect(drafts.saves.at(-1)?.content).toContain(
        '<p>Withhold address.</p>'
      );
      await expect.element(change('Withhold any address')).toBeVisible();

      await networkIdle();
    });

    test('clicking marked words opens their card when the comments are closed', async () => {
      await openArticle(ADMIN, REVIEWED, [ADDRESS]);
      await userEvent.click(page.getByRole('button', { name: /^Comments/ }));

      await expect.element(column()).not.toBeInTheDocument();

      await userEvent.click(change('Withhold any address'));

      await expect
        .element(
          card('Withhold any address').getByRole('button', { name: 'Reject' })
        )
        .toBeVisible();

      await networkIdle();
    });

    test('a suggestion to add words goes with the sentence that is deleted', async () => {
      const added = makeSuggestion(1, '', 'home ', {
        anchor: {
          quote: '',
          prefix: '\nWithhold ',
          suffix: 'address.\nMask dob.',
        },
      });
      const { drafts } = await openArticle(ADMIN, REVIEWED, [added]);

      await expect.element(change('home')).toBeVisible();

      await userEvent.tripleClick(body().getByText(/^Withhold/));
      await userEvent.keyboard('{Delete}');

      await expect
        .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
        .not.toContain('Withhold');
      await expect.element(change('home')).not.toBeInTheDocument();
      expect(drafts.saves.at(-1)?.movedReviews).toEqual([]);
      await expect.element(card('home')).toBeVisible();

      await networkIdle();
    });

    test('an answer that was already loaded shows once', async () => {
      const answer = {
        ...makeSuggestion(200, 'Mask dob.', 'agent words'),
        byAgent: true,
      };
      const { reviewed } = await openArticle(
        ADMIN,
        REVIEWED,
        [answer],
        serveAgent
      );
      await askToSayInFull();

      await expect.poll(() => reviewed.creates.length).toBe(1);

      await networkIdle();

      expect(card('agent words').elements()).toHaveLength(1);
    });

    test('accept all takes every open change in one step and leaves comments open', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        ADDRESS,
        DOB,
        COMMENT,
      ]);
      await userEvent.click(
        column().getByRole('button', { name: 'Accept all' })
      );

      await expect.poll(() => reviewed.decisions.length).toBe(1);
      expect(reviewed.decisions[0].ids).toEqual([ADDRESS.id, DOB.id]);
      expect(drafts.saves.at(-1)?.content).toContain(
        '<p>Withhold any address.</p><p>Mask dob and phone.</p>'
      );
      await expect.element(card('Which rows?')).toBeVisible();

      await networkIdle();
    });

    test('accept all leaves the second of two changes to the same words open', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        makeSuggestion(8, 'address', 'any address'),
        ADDRESS,
      ]);
      await userEvent.click(
        column().getByRole('button', { name: 'Accept all' })
      );

      await expect.poll(() => reviewed.decisions.length).toBe(1);
      expect(reviewed.decisions[0].ids).toEqual([ADDRESS.id]);
      expect(drafts.saves.at(-1)?.content).toContain(
        '<p>Withhold any address.</p>'
      );
      await expect.element(column().getByText('1 change')).toBeVisible();

      await networkIdle();
    });

    test('rejecting leaves the text alone', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        ADDRESS,
      ]);
      await userEvent.click(body().getByRole('button', { name: 'Reject' }));

      await expect.element(card('Rejected')).toBeVisible();
      expect(reviewed.decisions[0].status).toBe('Rejected');
      expect(drafts.saves).toHaveLength(0);
      await expect.element(body()).toHaveTextContent('Withhold address.');

      await networkIdle();
    });

    test('changes are decided in Editing and hidden in Viewing', async () => {
      await openArticle(ADMIN, REVIEWED, [ADDRESS, COMMENT]);
      const accept = () =>
        page.getByRole('button', { name: /^Accept/ }).elements();

      expect(accept()).not.toHaveLength(0);

      await pickMode('Suggesting');

      await expect.element(column().getByText('1 change')).toBeVisible();
      expect(accept()).toHaveLength(0);

      await pickMode('Viewing');

      await expect
        .poll(() => column().getByRole('article').elements())
        .toHaveLength(1);
      await expect.element(card('Which rows?')).toBeVisible();
      expect(column().getByText('1 change').elements()).toHaveLength(0);
    });

    test('a reader resolves the comments they wrote and no others', async () => {
      const mine = makeComment(4, 'Mask dob', {
        author: { ...DENIED_EVERY_OPERATION.user, type: 'user' },
        message: 'Is this still true?',
      });
      await openArticle(DENIED_EVERY_OPERATION, REVIEWED, [COMMENT, mine]);
      const resolve = column().getByRole('button', { name: 'Resolve' });
      await userEvent.click(column().getByText('Which rows?'));

      await expect
        .element(column().getByRole('textbox', { name: 'Reply' }))
        .toBeVisible();
      expect(resolve.elements()).toHaveLength(0);

      await userEvent.click(column().getByText('Is this still true?'));

      await expect.element(resolve).toBeVisible();

      await networkIdle();
    });

    test('a comment on selected words shows beside them and in the text', async () => {
      const { reviewed } = await openArticle(ADMIN, REVIEWED);
      await userEvent.tripleClick(body().getByText('Mask dob.'));
      await userEvent.click(
        page
          .getByRole('toolbar', { name: 'Selected text' })
          .getByRole('button', { name: 'Comment' })
      );
      await userEvent.fill(
        column().getByRole('textbox', { name: 'Add a comment' }),
        'Phone too?'
      );
      await userEvent.click(column().getByRole('button', { name: 'Comment' }));

      await expect.element(card('Phone too?')).toBeVisible();
      expect(reviewed.creates).toHaveLength(1);
      expect(reviewed.creates[0]).toMatchObject({
        kind: 'Comment',
        message: 'Phone too?',
      });

      await networkIdle();
    });

    test('a comment carries the name and picture of the person who wrote it', async () => {
      const writer = {
        ...ADMIN.user,
        displayName: 'Marcus Hale',
        profile: { images: { image512: WRITER_PICTURE } },
      };
      const mine = makeComment(4, 'Mask dob', {
        author: { ...writer, type: 'user' },
        message: 'Is this still true?',
      });
      await openArticle({ ...ADMIN, user: writer }, REVIEWED, [mine]);

      const written = card('Is this still true?');

      await expect.element(written.getByText('Marcus Hale')).toBeVisible();
      await expect
        .poll(() => written.element().querySelector('img')?.src)
        .toBe(WRITER_PICTURE);

      await networkIdle();
    });

    test('the agent answers a request with a suggestion people can accept', async () => {
      const { drafts, reviewed } = await openArticle(
        ADMIN,
        REVIEWED,
        [],
        serveAgent
      );
      await askToSayInFull();

      await expect
        .element(card('@Governance Agent Say it in full'))
        .toBeVisible();
      await expect.element(change('agent words')).toBeVisible();

      await userEvent.click(
        card('agent words').getByRole('button', { name: 'agent words' })
      );

      await expect.element(card('The agent says why.')).toBeVisible();
      expect(reviewed.creates).toHaveLength(1);
      expect(drafts.saves).toHaveLength(0);

      await networkIdle();
    });

    test('an article nobody commented on shows how to start, and takes a comment on all of it', async () => {
      const { reviewed } = await openArticle(ADMIN, REVIEWED);

      await expect
        .element(noReviews())
        .toHaveTextContent('Start the discussion');
      await expect
        .element(noReviews().getByRole('button', { name: /Ask an agent/ }))
        .not.toBeInTheDocument();

      await userEvent.click(
        noReviews().getByRole('button', { name: /Comment on the article/ })
      );
      await userEvent.fill(
        column().getByRole('textbox', { name: 'Comment on the whole article' }),
        'Who owns this?'
      );
      await userEvent.click(
        column().getByRole('button', { name: 'Comment', exact: true })
      );

      await expect
        .element(card('Who owns this?'))
        .toHaveTextContent('Whole article');
      await expect.element(noReviews()).not.toBeInTheDocument();
      expect(reviewed.creates).toEqual([
        {
          kind: Kind.Comment,
          anchor: { quote: '' },
          message: 'Who owns this?',
        },
      ]);
    });

    test('an agent reviews the whole article and answers beside it', async () => {
      const { reviewed } = await openArticle(ADMIN, REVIEWED, [], serveAgent);
      await userEvent.click(
        noReviews().getByRole('button', { name: /Ask an agent to review/ })
      );

      const request = column().getByRole('textbox', {
        name: 'Ask an agent to review',
      });

      await expect
        .element(request)
        .toHaveValue('Review this article for gaps and anything out of date.');

      await userEvent.click(
        column().getByRole('button', { name: 'Ask', exact: true })
      );

      await expect
        .element(card('The retention period is missing.'))
        .toHaveTextContent('Agent');
      expect(reviewed.creates[0].anchor).toEqual({ quote: '' });
    });

    test('the menu comments on the article when other comments are there', async () => {
      await openArticle(ADMIN, REVIEWED, [COMMENT]);
      await userEvent.click(page.getByRole('button', { name: 'More actions' }));
      await userEvent.click(
        page.getByRole('menuitem', { name: 'Comment on article' })
      );

      await expect
        .element(
          column().getByRole('textbox', {
            name: 'Comment on the whole article',
          })
        )
        .toHaveFocus();
    });

    test('comments that could not be loaded say so and load when asked again', async () => {
      let isBroken = true;
      await openArticle(ADMIN, REVIEWED, [COMMENT], () =>
        worker.use(
          http.get('/api/v1/inlineReviews/page/:id', () =>
            isBroken
              ? HttpResponse.json({ code: 500 }, { status: 500 })
              : HttpResponse.json([COMMENT])
          )
        )
      );

      await expect
        .element(column().getByRole('alert'))
        .toHaveTextContent('Couldn’t load the comments.');
      await expect.element(noReviews()).not.toBeInTheDocument();

      isBroken = false;
      await userEvent.click(column().getByRole('button', { name: 'Retry' }));

      await expect.element(card('Which rows?')).toBeVisible();
      await expect.element(column().getByRole('alert')).not.toBeInTheDocument();
    });

    test('someone who only reads is told nobody commented and offered nothing', async () => {
      await openArticle(ADMIN, REVIEWED);
      await pickMode('Viewing');

      await expect
        .element(noReviews())
        .toHaveTextContent('Nobody has commented on this article.');
      expect(noReviews().getByRole('button').elements()).toHaveLength(0);
    });

    test('no agent is offered where no AI model is configured', async () => {
      await openArticle(ADMIN, REVIEWED);
      await userEvent.tripleClick(body().getByText('Mask dob.'));
      const toolbar = page.getByRole('toolbar', { name: 'Selected text' });

      await expect
        .element(toolbar.getByRole('button', { name: 'Suggest' }))
        .toBeVisible();
      await expect
        .element(toolbar.getByRole('button', { name: 'Ask agent' }))
        .not.toBeInTheDocument();
    });

    test('new words written beside the text stay on one line', async () => {
      const { reviewed } = await openArticle(ADMIN, REVIEWED);
      await userEvent.tripleClick(body().getByText('Mask dob.'));
      await userEvent.click(
        page
          .getByRole('toolbar', { name: 'Selected text' })
          .getByRole('button', { name: 'Suggest' })
      );
      const words = column().getByRole('textbox', { name: 'Suggest an edit' });
      await userEvent.fill(words, 'Mask dob\nand phone.');
      await userEvent.click(
        column().getByRole('button', { name: 'Suggest', exact: true })
      );

      await expect.poll(() => reviewed.creates.length).toBe(1);
      expect(reviewed.creates[0].replacement).toBe('Mask dob and phone.');

      await networkIdle();
    });

    test('a comment follows its words when text is added before them', async () => {
      const { drafts } = await openArticle(ADMIN, REVIEWED, [
        makeComment(4, 'dob', { message: 'Year only' }),
      ]);
      await userEvent.click(body().getByText('Mask dob.'));
      await moveCursor('{Home}');
      await userEvent.keyboard('Never show dob. ');

      await expect
        .poll(() => drafts.saves.length, AUTOSAVE_WAIT)
        .toBeGreaterThan(0);
      expect(drafts.saves.at(-1)?.movedReviews).toEqual([
        expect.objectContaining({
          anchor: expect.objectContaining({
            quote: 'dob',
            prefix: expect.stringMatching(/Never show dob\. Mask $/),
          }),
        }),
      ]);

      await networkIdle();
    });

    test('an admin who is no owner edits and resolves comments, but does not decide on suggestions', async () => {
      const { reviewed } = await openArticle(
        ADMIN,
        { ...REVIEWED, owners: [{ id: 'someone-else', type: 'user' }] },
        [ADDRESS, COMMENT]
      );

      await expect.element(change('Withhold any address')).toBeVisible();
      await expect.element(column().getByText('1 change')).toBeVisible();
      expect(
        page.getByRole('button', { name: /^(Accept|Reject)/ }).elements()
      ).toHaveLength(0);

      await userEvent.click(column().getByText('Which rows?'));
      await userEvent.click(column().getByRole('button', { name: 'Resolve' }));

      await expect.poll(() => reviewed.decisions.length).toBe(1);
      await expect.element(card('Resolved')).toBeVisible();

      await userEvent.click(body().getByText('Mask dob.'));
      await userEvent.keyboard('{ControlOrMeta>}z{/ControlOrMeta}');

      await expect.element(column().getByText('Which rows?')).toBeVisible();
      expect(reviewed.decisions.map(({ status }) => status)).toEqual([
        'Resolved',
        'Open',
      ]);

      await networkIdle();
    });

    test('someone in a team that owns the article accepts a suggestion', async () => {
      const team = { id: 'risk-team', type: 'team', name: 'Risk' };
      const { reviewed } = await openArticle(
        { ...ADMIN, user: { ...ADMIN.user, teams: [team] } },
        { ...REVIEWED, owners: [team] },
        [ADDRESS]
      );
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.poll(() => reviewed.decisions.length).toBe(1);
      expect(reviewed.decisions[0].status).toBe('Accepted');

      await networkIdle();
    });

    test('someone without edit rights can suggest but not accept or reject', async () => {
      await openArticle(DENIED_EVERY_OPERATION, REVIEWED, [ADDRESS]);
      await pickMode('Suggesting');

      await expect.element(change('Withhold any address')).toBeVisible();
      expect(
        page.getByRole('button', { name: /^(Accept|Reject)/ }).elements()
      ).toHaveLength(0);

      await userEvent.tripleClick(body().getByText('Mask dob.'));

      await expect
        .element(page.getByRole('button', { name: 'Suggest', exact: true }))
        .toBeVisible();
    });

    describe('without some of the rights to comment and suggest', () => {
      /** A reader whose roles deny these as well. */
      const readerWithout = (...denied: Operation[]): Persona => ({
        ...DENIED_EVERY_OPERATION,
        denied: [...ENTITY_OPERATIONS, ...denied],
      });
      const toolbar = () =>
        page.getByRole('toolbar', { name: 'Selected text' });
      const offeredModes = async () => {
        await userEvent.click(articleMode());

        return page
          .getByRole('menuitemradio')
          .elements()
          .map((item) => item.textContent?.match(/^[A-Z][a-z]+ing/)?.[0]);
      };

      test('someone who may only comment does so without typing in the text', async () => {
        const { reviewed } = await openArticle(
          readerWithout(Operation.Suggest),
          REVIEWED,
          [ADDRESS],
          serveAgent
        );
        await pickMode('Commenting');

        await expect.element(change('Withhold any address')).toBeVisible();
        await expect
          .element(body())
          .toHaveAttribute('contenteditable', 'false');

        await userEvent.tripleClick(body().getByText('Mask dob.'));

        await expect
          .element(toolbar().getByRole('button', { name: 'Comment' }))
          .toBeVisible();

        // By now the page knows there is an agent.
        await networkIdle();

        expect(toolbar().getByRole('button').elements()).toHaveLength(1);

        await userEvent.click(
          toolbar().getByRole('button', { name: 'Comment' })
        );
        await userEvent.fill(
          column().getByRole('textbox', { name: 'Add a comment' }),
          'Since when?'
        );
        await userEvent.click(
          column().getByRole('button', { name: 'Comment', exact: true })
        );

        await expect.poll(() => reviewed.creates.length).toBe(1);
        expect(reviewed.creates[0]).toMatchObject({
          kind: Kind.Comment,
          message: 'Since when?',
        });

        await networkIdle();
      });

      test('someone who may only suggest is offered no comment and no reply', async () => {
        await openArticle(readerWithout(Operation.Comment), REVIEWED, [
          COMMENT,
        ]);
        await pickMode('Suggesting');
        await userEvent.click(column().getByText('Which rows?'));

        expect(column().getByRole('textbox').elements()).toHaveLength(0);

        await userEvent.tripleClick(body().getByText('Mask dob.'));

        await expect
          .element(toolbar().getByRole('button', { name: 'Suggest' }))
          .toBeVisible();
        expect(toolbar().getByRole('button').elements()).toHaveLength(1);

        await networkIdle();
      });

      test('someone who may only comment is not offered the agent, which answers with suggestions', async () => {
        await openArticle(
          {
            ...DENIED_EVERY_OPERATION,
            allowed: [
              Operation.ViewAll,
              Operation.EditAll,
              Operation.CollaborateAll,
            ],
            denied: [Operation.Suggest],
          },
          REVIEWED,
          [],
          serveAgent
        );

        await expect
          .element(
            noReviews().getByRole('button', { name: /^Comment on the article/ })
          )
          .toBeVisible();
        expect(noReviews().getByRole('button').elements()).toHaveLength(1);

        await userEvent.hover(body().getByText('Mask dob.'));
        await userEvent.click(
          page.getByRole('button', { name: 'Block actions' })
        );
        const actions = page.getByRole('menu', { name: 'Block actions' });

        await expect
          .element(actions.getByRole('menuitem', { name: 'Comment' }))
          .toBeVisible();
        expect(
          actions.getByRole('menuitem', { name: /agent/ }).elements()
        ).toHaveLength(0);

        await networkIdle();
      });

      test('someone who edits but may not comment has no comment among the actions of a block', async () => {
        await openArticle(
          {
            ...DENIED_EVERY_OPERATION,
            allowed: [
              Operation.ViewAll,
              Operation.EditAll,
              Operation.CollaborateAll,
            ],
            denied: [Operation.Comment],
          },
          REVIEWED
        );
        await userEvent.hover(body().getByText('Mask dob.'));
        await userEvent.click(
          page.getByRole('button', { name: 'Block actions' })
        );
        const actions = page.getByRole('menu', { name: 'Block actions' });

        await expect
          .element(actions.getByRole('menuitem', { name: 'Duplicate' }))
          .toBeVisible();
        expect(
          actions.getByRole('menuitem', { name: 'Comment' }).elements()
        ).toHaveLength(0);

        await networkIdle();
      });

      test('someone with neither only reads, and sees what others said', async () => {
        await openArticle(readerWithout(Operation.CollaborateAll), REVIEWED, [
          COMMENT,
        ]);

        await expect.element(column().getByText('Which rows?')).toBeVisible();
        expect(await offeredModes()).toEqual(['Viewing']);
      });
    });

    test('someone who is no owner any more can go on, but not decide', async () => {
      const { reviewed } = await openArticle(ADMIN, REVIEWED, [ADDRESS]);
      reviewed.refuseDecisions(403);
      worker.use(
        http.get('/api/v1/contextCenter/pages/name/:fqn', () =>
          HttpResponse.json({ ...REVIEWED, owners: [] })
        )
      );
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.element(page.getByText('Not stored')).toBeVisible();
      await expect
        .element(body().getByRole('button', { name: 'Accept' }))
        .not.toBeInTheDocument();
      await expect.element(change('Withhold any address')).toBeVisible();
      await expect.element(saveStatus()).toHaveTextContent('Saved');

      await networkIdle();
    });

    test('an owner who may not edit the text any more is not offered to decide or edit', async () => {
      const { reviewed } = await openArticle(ADMIN, REVIEWED, [ADDRESS]);
      reviewed.refuseDecisions(403);
      servePersona({
        ...ADMIN,
        user: { ...ADMIN.user, isAdmin: false },
        allowed: [Operation.ViewAll, Operation.CollaborateAll],
      });
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.element(articleMode()).toHaveTextContent('Viewing');
      await expect
        .element(body().getByRole('button', { name: 'Accept' }))
        .not.toBeInTheDocument();

      await networkIdle();
    });

    test('a refused accept leaves the text as it was', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        ADDRESS,
      ]);
      reviewed.refuseDecisions();
      const releaseRefusal = reviewed.holdFailures();
      const removed = body().getByRole('deletion');
      await userEvent.click(body().getByRole('button', { name: 'Accept' }));

      await expect.poll(reviewed.getFailedCount).toBe(1);
      await expect.element(body()).toHaveTextContent('Withhold any address.');
      await expect.element(removed).not.toBeInTheDocument();
      await expect
        .element(change('Withhold any address'))
        .not.toBeInTheDocument();

      releaseRefusal();

      await expect.element(removed).toHaveTextContent(/^Withhold address$/);
      await expect.element(change('Withhold any address')).toBeVisible();
      expect(drafts.saves).toHaveLength(0);

      await networkIdle();
    });

    test('a suggestion someone else decided meanwhile goes away and leaves the text alone', async () => {
      const { drafts, reviewed } = await openArticle(ADMIN, REVIEWED, [
        ADDRESS,
        DOB,
      ]);
      reviewed.rejectElsewhere(ADDRESS.id);
      await userEvent.click(
        body().getByRole('button', { name: 'Accept' }).first()
      );

      await expect
        .element(page.getByText('This was already decided'))
        .toBeVisible();
      await expect.element(column().getByText('1 change')).toBeVisible();
      await expect.element(body()).toHaveTextContent('Withhold address.');
      expect(drafts.saves).toHaveLength(0);

      await networkIdle();
    });

    describe('Suggesting mode', () => {
      const openSuggesting = async () => {
        const servers = await openArticle(ADMIN, REVIEWED);
        await pickMode('Suggesting');

        return servers;
      };
      const putCursorAfter = async (text: string) => {
        await userEvent.click(body().getByText(text));
        await moveCursor('{End}');
      };
      const leave = () =>
        userEvent.click(body().getByText('Withhold address.'));
      const cards = () => column().getByRole('article').elements();

      test('typing suggests new words and leaves the approved text alone', async () => {
        const { drafts, reviewed } = await openSuggesting();
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');

        await expect.element(change('Phone too.')).toBeVisible();
        expect(reviewed.creates).toHaveLength(0);

        await leave();

        await expect.poll(() => reviewed.creates.length).toBe(1);
        expect(reviewed.creates[0]).toMatchObject({
          kind: 'Suggestion',
          anchor: { quote: '', prefix: expect.stringMatching(/Mask dob\.$/) },
          replacement: ' Phone too.',
        });
        await expect.poll(() => cards().length).toBe(1);
        expect(drafts.saves).toHaveLength(0);

        await networkIdle();
      });

      test('letters of an input method are suggested once they are done', async () => {
        const { drafts, reviewed } = await openSuggesting();
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' caf');
        await compose(['´', 'é'], 'é');

        await expect.element(change(' café')).toBeVisible();

        await compose(['k', 'か', 'かn', 'かな'], 'かな');

        await expect.element(change(' caféかな')).toBeVisible();

        await leave();

        await expect.poll(() => reviewed.creates.length).toBe(1);
        expect(reviewed.creates[0].replacement).toBe(' caféかな');
        expect(drafts.saves).toHaveLength(0);

        await networkIdle();
      });

      test('an input method over selected words suggests to replace them', async () => {
        const { drafts, reviewed } = await openSuggesting();
        await userEvent.tripleClick(body().getByText('Mask dob.'));
        await compose(['k', 'か'], 'か');
        await leave();

        await expect.poll(() => reviewed.creates.length).toBe(1);
        expect(reviewed.creates[0]).toMatchObject({
          anchor: { quote: 'Mask dob.' },
          replacement: 'か',
        });
        await expect.element(body()).toHaveTextContent('Mask dob.');
        expect(drafts.saves).toHaveLength(0);

        await networkIdle();
      });

      test('typing over erased words suggests one replacement', async () => {
        const { reviewed } = await openSuggesting();
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(`${'{Backspace}'.repeat(4)}year`);

        await expect
          .element(body().getByRole('deletion'))
          .toHaveTextContent('dob.');

        await leave();

        await expect.poll(() => reviewed.creates.length).toBe(1);
        expect(reviewed.creates[0]).toMatchObject({
          anchor: { quote: 'dob.' },
          replacement: 'year',
        });

        await networkIdle();
      });

      test('typing over everything suggests to replace the first block only', async () => {
        const { reviewed } = await openSuggesting();
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}x');
        await userEvent.click(body().getByText('Mask dob.'));

        await expect.poll(() => reviewed.creates.length).toBe(1);
        expect(reviewed.creates[0]).toMatchObject({
          anchor: { quote: 'The share of open rows.' },
          replacement: 'x',
        });

        await networkIdle();
      });

      test('words typed on while a suggestion is being stored are one of their own', async () => {
        const { reviewed } = await openSuggesting();
        const store = reviewed.holdCreates();
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone');
        (body().element() as HTMLElement).blur();

        await expect.poll(() => reviewed.creates.length).toBe(1);

        (body().element() as HTMLElement).focus();
        await userEvent.keyboard(' too.');
        store();
        await leave();

        await expect.poll(() => reviewed.creates.length).toBe(2);
        expect(reviewed.creates.map(({ replacement }) => replacement)).toEqual([
          ' Phone',
          ' too.',
        ]);
        await expect.poll(() => cards().length).toBe(2);

        await networkIdle();
      });

      test('shortcuts and Markdown rules do not change the text', async () => {
        const { drafts, reviewed } = await openSuggesting();
        await userEvent.tripleClick(body().getByText('Mask dob.'));
        await userEvent.keyboard('{ControlOrMeta>}b{/ControlOrMeta}');
        await leave();

        expect(body().element().querySelector('strong')).toBeNull();
        expect(body().getByRole('paragraph').elements()).toHaveLength(3);
        expect(drafts.saves).toHaveLength(0);
        expect(reviewed.creates).toHaveLength(0);

        await networkIdle();
      });

      test('a suggestion written offline stays and is sent once when the connection is back', async () => {
        const { reviewed } = await openSuggesting();
        reviewed.setOffline(true);
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');
        await leave();

        await expect.poll(reviewed.getFailedCount).toBe(1);
        await expect.element(change('Phone too.')).toBeVisible();

        reviewed.setOffline(false);
        globalThis.dispatchEvent(new Event('online'));

        await expect.poll(() => reviewed.creates.length).toBe(1);
        expect(reviewed.creates[0].replacement).toBe(' Phone too.');
        await expect.poll(() => cards().length).toBe(1);

        await networkIdle();

        expect(reviewed.creates).toHaveLength(1);
      });

      test('a suggestion is sent when the connection comes back before the failure is known', async () => {
        const { reviewed } = await openSuggesting();
        reviewed.setOffline(true);
        const fail = reviewed.holdFailures();
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');
        await leave();

        await expect.poll(reviewed.getFailedCount).toBe(1);

        reviewed.setOffline(false);
        globalThis.dispatchEvent(new Event('online'));
        fail();

        await expect.poll(() => reviewed.creates.length).toBe(1);
        await expect.poll(() => cards().length).toBe(1);

        await networkIdle();

        expect(reviewed.creates).toHaveLength(1);
      });

      test('typing elsewhere keeps a suggestion that could not be sent, and both are sent once', async () => {
        const { reviewed } = await openSuggesting();
        reviewed.setOffline(true);
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');
        await putCursorAfter('Withhold address.');
        await userEvent.keyboard(' Always.');

        await expect.element(change('Phone too.')).toBeVisible();
        await expect.element(change('Always.')).toBeVisible();

        await putCursorAfter('Mask dob.');

        await expect.poll(reviewed.getFailedCount).toBe(2);
        await expect.poll(() => cards().length).toBe(2);

        reviewed.setOffline(false);
        globalThis.dispatchEvent(new Event('online'));

        await expect
          .poll(() => reviewed.creates.map(({ replacement }) => replacement))
          .toEqual([' Phone too.', ' Always.']);

        await networkIdle();

        expect(reviewed.creates).toHaveLength(2);
        await expect.poll(() => cards().length).toBe(2);
      });

      test('a suggestion left unsent follows the text in Editing and can be accepted there', async () => {
        const { drafts, reviewed } = await openSuggesting();
        reviewed.setOffline(true);
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');
        await pickMode('Editing');

        await expect.poll(reviewed.getFailedCount).toBe(1);
        await expect.element(change('Phone too.')).toBeVisible();

        await putCursorAfter('Mask dob.');
        await moveCursor('{Home}');
        await userEvent.keyboard('Always: ');
        reviewed.setOffline(false);
        await userEvent.click(body().getByRole('button', { name: 'Accept' }));

        await expect.poll(() => reviewed.decisions.length).toBe(1);
        expect(reviewed.creates).toHaveLength(1);
        expect(reviewed.creates[0].anchor.prefix).toMatch(
          /Always: Mask dob\.$/
        );
        expect(drafts.saves.at(-1)?.content).toContain(
          '<p>Always: Mask dob. Phone too.</p>'
        );

        await networkIdle();
      });

      test('a suggestion accepted as it is sent shows its words once meanwhile', async () => {
        const { reviewed } = await openSuggesting();
        reviewed.setOffline(true);
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');
        await pickMode('Editing');

        await expect.poll(reviewed.getFailedCount).toBe(1);

        reviewed.setOffline(false);
        reviewed.refuseDecisions();
        const releaseRefusal = reviewed.holdFailures();
        await userEvent.click(body().getByRole('button', { name: 'Accept' }));

        await expect.poll(reviewed.getFailedCount).toBe(2);
        await expect
          .element(body())
          .toHaveTextContent(/Mask dob\. Phone too\.$/);
        await expect.element(change('Phone too.')).not.toBeInTheDocument();

        releaseRefusal();

        await expect.element(change('Phone too.')).toBeVisible();

        await networkIdle();
      });

      test.each([
        ['an owner', [ADMIN_OWNER]],
        ['someone who is no owner', []],
      ])(
        'an unsent suggestion of %s can be rejected and does not come back',
        async (_who, owners) => {
          const { reviewed } = await openArticle(ADMIN, {
            ...REVIEWED,
            owners,
          });
          await pickMode('Suggesting');
          reviewed.setOffline(true);
          await putCursorAfter('Mask dob.');
          await userEvent.keyboard(' Phone too.');
          await pickMode('Editing');

          await expect.poll(reviewed.getFailedCount).toBe(1);

          expect(
            body().getByRole('button', { name: 'Accept' }).elements()
          ).toHaveLength(owners.length);

          await userEvent.click(body().getByRole('button', { name: 'Reject' }));

          await expect.poll(() => cards().length).toBe(0);

          reviewed.setOffline(false);
          globalThis.dispatchEvent(new Event('online'));
          await networkIdle();

          expect(reviewed.creates).toHaveLength(0);
          expect(
            Object.keys(localStorage).filter((key) =>
              key.includes('suggestions')
            )
          ).toEqual([]);
        }
      );

      test('an unsent suggestion rejected while it is sent does not come back as open', async () => {
        const { reviewed } = await openSuggesting();
        reviewed.setOffline(true);
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');
        await pickMode('Editing');

        await expect.poll(reviewed.getFailedCount).toBe(1);

        // Go back online, but hold the POST so it stays in flight.
        reviewed.setOffline(false);
        const releaseCreate = reviewed.holdCreates();
        globalThis.dispatchEvent(new Event('online'));

        // The suggestion was sent to the server, but the response is held.
        await expect.poll(() => reviewed.creates.length).toBe(1);

        // Reject while the POST is in flight.
        await userEvent.click(body().getByRole('button', { name: 'Reject' }));

        // The waiting card disappears immediately.
        await expect.poll(() => cards().length).toBe(0);

        // Let the POST complete; the created review is rejected on the server.
        releaseCreate();
        await networkIdle();

        // The created review was rejected, not left open.
        await expect.poll(() => reviewed.decisions.length).toBe(1);
        expect(reviewed.decisions[0].status).toBe(Status.Rejected);
        await expect.element(card('Rejected')).toBeVisible();
      });

      test('a refused suggestion stays on screen and is not sent again', async () => {
        const { reviewed } = await openSuggesting();
        reviewed.refuseCreates(403);
        await putCursorAfter('Mask dob.');
        await userEvent.keyboard(' Phone too.');
        await leave();

        await expect.poll(reviewed.getFailedCount).toBe(1);
        await expect.element(change('Phone too.')).toBeVisible();

        globalThis.dispatchEvent(new Event('online'));
        await networkIdle();

        expect(reviewed.getFailedCount()).toBe(1);
        await expect.element(change('Phone too.')).toBeVisible();
      });
    });
  }
);
