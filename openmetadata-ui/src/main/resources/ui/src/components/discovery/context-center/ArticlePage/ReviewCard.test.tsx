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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { ComponentProps } from 'react';
import {
  InlineReview,
  Kind,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import ReviewCard, { ReviewActions } from './ReviewCard';
import { TYPING_ID } from './reviewMarks';
import { createUnsentId } from './unsentSuggestions.utils';

const COMMENT: InlineReview = {
  id: 'review-1',
  entityId: 'article-1',
  kind: Kind.Comment,
  status: Status.Open,
  anchor: { quote: 'on record' },
  author: { id: 'user-1', type: 'user', name: 'maya' },
  createdAt: 1_700_000_000_000,
  message: 'On record where?',
  replies: [],
};

const renderCard = (
  review: Partial<InlineReview> = {},
  onReply: ReviewActions['onReply'] = jest.fn().mockResolvedValue(true),
  rights: Partial<
    Pick<
      ComponentProps<typeof ReviewCard>,
      'canDecide' | 'canUndoChanges' | 'onReply'
    >
  > = {}
) => {
  const onHideDecided = jest.fn();
  render(
    <ReviewCard
      canDecide
      canUndoChanges
      isEditor
      isSelected
      review={{ ...COMMENT, ...review }}
      onAccept={jest.fn()}
      onHideDecided={onHideDecided}
      onReject={jest.fn()}
      onReply={onReply}
      onResolve={jest.fn()}
      onSelect={jest.fn()}
      onUndo={jest.fn()}
      {...rights}
    />
  );

  return { onHideDecided, onReply };
};
const box = () => screen.getByRole('textbox', { name: 'label.reply' });
const replyButton = () => screen.getByRole('button', { name: 'label.reply' });
const sendReply = (words: string) => {
  fireEvent.change(box(), { target: { value: words } });
  fireEvent.click(replyButton());
};

describe('ReviewCard', () => {
  it('sends a reply without the spaces around it and empties the box', async () => {
    const { onReply } = renderCard();

    expect(replyButton()).toBeDisabled();

    sendReply(' In the register ');

    expect(onReply).toHaveBeenCalledWith('review-1', 'In the register');

    await waitFor(() => expect(box()).toHaveValue(''));
  });

  it('keeps the words of a reply that could not be sent', async () => {
    renderCard({}, jest.fn().mockResolvedValue(false));

    sendReply('In the register');

    await waitFor(() => expect(replyButton()).toBeEnabled());

    expect(box()).toHaveValue('In the register');
  });

  it('cannot send the same reply twice while it is on its way', () => {
    renderCard({}, () => new Promise(() => undefined));

    sendReply('In the register');

    expect(replyButton()).toBeDisabled();
  });

  it('shows why a suggestion was made and what it is based on', () => {
    renderCard({
      kind: Kind.Suggestion,
      replacement: 'in the register',
      message: 'Names the place',
      evidence: 'FCRA §604',
    });

    expect(screen.getByText('Names the place')).toBeInTheDocument();
    expect(screen.getByText('FCRA §604')).toBeInTheDocument();
  });

  it('decides on the suggestion itself, above the discussion about it', () => {
    renderCard({
      kind: Kind.Suggestion,
      replacement: 'in the register',
      message: 'Names the place',
      replies: [
        {
          id: 'reply-1',
          author: { id: 'user-2', type: 'user', name: 'dana' },
          createdAt: 1_700_000_100_000,
          message: 'Which register?',
        },
      ],
    });
    const inOrder = [
      screen.getByText('Names the place'),
      screen.getByRole('button', { name: 'label.accept' }),
      screen.getByRole('button', { name: 'label.reject' }),
      screen.getByText('Which register?'),
      box(),
    ];

    expect(
      [...inOrder].sort((first, second) =>
        first.compareDocumentPosition(second) & Node.DOCUMENT_POSITION_FOLLOWING
          ? -1
          : 1
      )
    ).toEqual(inOrder);
  });

  it('offers to undo a decision for ten seconds, and longer while it is reached for', () => {
    jest.useFakeTimers();
    const { onHideDecided } = renderCard({ status: Status.Accepted });
    const undo = screen.getByRole('button', { name: 'label.undo' });

    jest.advanceTimersByTime(9_000);
    fireEvent.mouseEnter(undo);
    jest.advanceTimersByTime(60_000);

    expect(onHideDecided).not.toHaveBeenCalled();

    fireEvent.mouseLeave(undo);
    jest.advanceTimersByTime(10_000);

    expect(onHideDecided).toHaveBeenCalledWith('review-1');

    jest.useRealTimers();
  });

  it('offers someone who no longer decides on suggestions to undo only comments', () => {
    const undo = () => screen.queryByRole('button', { name: 'label.undo' });
    const rights = { canUndoChanges: false };
    renderCard(
      { kind: Kind.Suggestion, status: Status.Accepted },
      undefined,
      rights
    );

    expect(screen.getByText('label.accepted')).toBeInTheDocument();
    expect(undo()).not.toBeInTheDocument();

    renderCard({ status: Status.Resolved }, undefined, rights);

    expect(undo()).toBeInTheDocument();
  });

  it('lets someone who may not comment resolve, but not reply', () => {
    renderCard({}, undefined, { onReply: undefined });

    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'label.reply' })
    ).not.toBeInTheDocument();
    expect(
      screen.getByRole('button', { name: 'label.resolve' })
    ).toBeInTheDocument();
  });

  it('says that a suggestion was not sent yet, and takes no replies until then', () => {
    renderCard({
      id: createUnsentId(1),
      kind: Kind.Suggestion,
      replacement: 'in the register',
    });

    expect(screen.getByText('label.not-sent-yet')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });

  it('takes no replies on a suggestion that is still being typed', () => {
    renderCard({
      id: TYPING_ID,
      kind: Kind.Suggestion,
      replacement: 'in the register',
    });

    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });
});
