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

import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from '@testing-library/react';
import { User } from '../../../../generated/entity/teams/user';
import { usePersistentStorage } from '../../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import AiModeIntroVideo from './AiModeIntroVideo';
import {
  AI_MODE_INTRO_VIDEO_DELAY_MS,
  AI_MODE_INTRO_VIDEO_URL,
} from './AiModeIntroVideo.constants';

const USER_NAME = 'intro-user';

// The modal is a lazy chunk, so a "not shown" check is only meaningful once
// that chunk has had the chance to load.
const flushLazyModal = () =>
  act(async () => {
    await import('./AiModeIntroVideoModal');
  });

const advanceBy = (ms: number) =>
  act(() => {
    jest.advanceTimersByTime(ms);
  });

const renderForUser = (hasSeenAiModeIntroVideo?: boolean) => {
  useApplicationStore.setState({
    currentUser: { id: 'intro-user-id', name: USER_NAME } as User,
  });
  if (hasSeenAiModeIntroVideo !== undefined) {
    usePersistentStorage
      .getState()
      .setUserPreference(USER_NAME, { hasSeenAiModeIntroVideo });
  }

  return render(<AiModeIntroVideo />);
};

describe('AiModeIntroVideo', () => {
  beforeEach(() => {
    jest.useFakeTimers();
  });

  afterEach(() => {
    cleanup();
    jest.useRealTimers();
    usePersistentStorage.getState().clearUserPreference(USER_NAME);
    useApplicationStore.setState({ currentUser: undefined });
  });

  it('plays the Classic-to-AI-mode video on the first visit to AI mode', async () => {
    renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    const dialog = await screen.findByRole('dialog', {
      name: 'message.ai-mode-intro-video-title',
    });

    expect(dialog).toHaveTextContent('message.ai-mode-intro-video-title');
    expect(dialog).toHaveTextContent('message.ai-mode-intro-video-description');

    [
      'label.all-user-plural',
      'label.whats-new',
      'label.home',
      'label.ai-mode',
      'label.navigation',
    ].forEach((label) => expect(screen.getByText(label)).toBeInTheDocument());

    const videoId = new URL(AI_MODE_INTRO_VIDEO_URL).searchParams.get('v');

    expect(
      screen.getByTitle('message.ai-mode-intro-video-title')
    ).toHaveAttribute(
      'src',
      expect.stringContaining(`https://www.youtube.com/embed/${videoId}`)
    );
  });

  it('lets the user see AI mode for a few seconds before opening', async () => {
    renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS - 1);
    await flushLazyModal();

    expect(
      screen.queryByTestId('ai-mode-intro-video-dialog')
    ).not.toBeInTheDocument();

    advanceBy(1);

    expect(
      await screen.findByTestId('ai-mode-intro-video-dialog')
    ).toBeInTheDocument();
  });

  it('waits for the next visit when the user leaves AI mode before it opens', async () => {
    const { unmount } = renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS - 1);
    unmount();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(
      usePersistentStorage.getState().getUserPreference(USER_NAME)
        .hasSeenAiModeIntroVideo
    ).toBeUndefined();

    render(<AiModeIntroVideo />);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(
      await screen.findByTestId('ai-mode-intro-video-dialog')
    ).toBeInTheDocument();
  });

  it('remembers the dismissal so the video does not open again', async () => {
    const { unmount } = renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    fireEvent.click(await screen.findByTestId('close-resource-player'));

    expect(
      screen.queryByTestId('ai-mode-intro-video-dialog')
    ).not.toBeInTheDocument();
    expect(
      usePersistentStorage.getState().getUserPreference(USER_NAME)
        .hasSeenAiModeIntroVideo
    ).toBe(true);

    unmount();
    render(<AiModeIntroVideo />);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);
    await flushLazyModal();

    expect(
      screen.queryByTestId('ai-mode-intro-video-dialog')
    ).not.toBeInTheDocument();
  });

  it('remembers a dismissal by Escape too', async () => {
    renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    fireEvent.keyDown(await screen.findByTestId('ai-mode-intro-video-dialog'), {
      key: 'Escape',
    });

    expect(
      screen.queryByTestId('ai-mode-intro-video-dialog')
    ).not.toBeInTheDocument();
    expect(
      usePersistentStorage.getState().getUserPreference(USER_NAME)
        .hasSeenAiModeIntroVideo
    ).toBe(true);
  });

  it('stays closed for a user who already dismissed it', async () => {
    renderForUser(true);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);
    await flushLazyModal();

    expect(
      screen.queryByTestId('ai-mode-intro-video-dialog')
    ).not.toBeInTheDocument();
  });

  it('waits for the signed-in user before opening', async () => {
    render(<AiModeIntroVideo />);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);
    await flushLazyModal();

    expect(
      screen.queryByTestId('ai-mode-intro-video-dialog')
    ).not.toBeInTheDocument();
  });
});
