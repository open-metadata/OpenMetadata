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
import {
  InlineReview,
  Kind,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import ReviewCard, { ReviewActions } from './ReviewCard';
import { TYPING_ID } from './reviewMarks';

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
  onReply: ReviewActions['onReply'] = jest.fn().mockResolvedValue(true)
) => {
  render(
    <ReviewCard
      canDecide
      isEditor
      isSelected
      review={{ ...COMMENT, ...review }}
      onAccept={jest.fn()}
      onReject={jest.fn()}
      onReply={onReply}
      onResolve={jest.fn()}
      onSelect={jest.fn()}
      onUndo={jest.fn()}
    />
  );

  return { onReply };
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

  it('takes no replies on a suggestion that is still being typed', () => {
    renderCard({
      id: TYPING_ID,
      kind: Kind.Suggestion,
      replacement: 'in the register',
    });

    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });
});
