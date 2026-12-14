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
import {
  resetBackendSyncState,
  usePersistentStorage,
} from '../../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { putUserPreference } from '../../../../rest/userAPI';
import AiModeIntroVideo from './AiModeIntroVideo';
import {
  AI_MODE_INTRO_VIDEO_DELAY_MS,
  AI_MODE_INTRO_VIDEO_EMBED_URL,
} from './AiModeIntroVideo.constants';

jest.mock('../../../../rest/userAPI', () => ({
  putUserPreference: jest.fn().mockResolvedValue({ preferences: [] }),
  deleteUserPreference: jest.fn(),
}));

const USER_ID = 'intro-user-id';
const USER_NAME = 'intro-user';
// Longer than the preference store's write debounce, so a queued PUT is sent.
const SYNC_FLUSH_MS = 1000;

const advanceBy = (ms: number) =>
  act(() => {
    jest.advanceTimersByTime(ms);
  });

const introDialog = () =>
  screen.queryByRole('dialog', { name: 'message.ai-mode-intro-video-title' });

const seenFlag = () =>
  usePersistentStorage.getState().getUserPreference(USER_NAME)
    .hasSeenAiModeIntroVideo;

const renderForUser = (hasSeenAiModeIntroVideo?: boolean) => {
  useApplicationStore.setState({
    currentUser: { id: USER_ID, name: USER_NAME } as User,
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
    jest.clearAllMocks();
    resetBackendSyncState();
    usePersistentStorage.getState().clearUserPreference(USER_NAME);
    useApplicationStore.setState({ currentUser: undefined });
  });

  it('plays the Classic-to-AI-mode video on the first visit to AI mode', () => {
    renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    const dialog = introDialog();

    expect(dialog).toHaveTextContent('message.ai-mode-intro-video-description');

    [
      'label.all-user-plural',
      'label.whats-new',
      'label.home',
      'label.ai-mode',
      'label.navigation',
    ].forEach((label) => expect(screen.getByText(label)).toBeInTheDocument());

    expect(
      screen.getByTitle('message.ai-mode-intro-video-title')
    ).toHaveAttribute('src', AI_MODE_INTRO_VIDEO_EMBED_URL);
  });

  it('lets the user see AI mode for a few seconds before opening', () => {
    renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS - 1);

    expect(introDialog()).not.toBeInTheDocument();

    advanceBy(1);

    expect(introDialog()).toBeInTheDocument();
  });

  it('waits for the next visit when the user leaves AI mode before it opens', () => {
    const { unmount } = renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS - 1);
    unmount();
    advanceBy(SYNC_FLUSH_MS);

    expect(seenFlag()).toBeUndefined();
    expect(putUserPreference).not.toHaveBeenCalled();

    render(<AiModeIntroVideo />);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(introDialog()).toBeInTheDocument();
  });

  it('saves the dismissal to the server so the video does not open again', async () => {
    const { unmount } = renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    fireEvent.click(screen.getByRole('button', { name: /close/i }));
    advanceBy(SYNC_FLUSH_MS);
    await act(async () => {
      await Promise.resolve();
    });

    expect(introDialog()).not.toBeInTheDocument();
    expect(seenFlag()).toBe(true);
    expect(putUserPreference).toHaveBeenCalledWith(
      USER_ID,
      'aiModeIntroVideo',
      { seen: true }
    );

    unmount();
    render(<AiModeIntroVideo />);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(introDialog()).not.toBeInTheDocument();
  });

  it('saves a dismissal by Escape too', () => {
    renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    fireEvent.keyDown(screen.getByTestId('ai-mode-intro-video-dialog'), {
      key: 'Escape',
    });
    advanceBy(SYNC_FLUSH_MS);

    expect(introDialog()).not.toBeInTheDocument();
    expect(seenFlag()).toBe(true);
    expect(putUserPreference).toHaveBeenCalledWith(
      USER_ID,
      'aiModeIntroVideo',
      { seen: true }
    );
  });

  it('stays closed after a failed save and opens again on the next visit', async () => {
    (putUserPreference as jest.Mock).mockRejectedValueOnce(
      new Error('save failed')
    );
    const { unmount } = renderForUser();
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    fireEvent.click(screen.getByRole('button', { name: /close/i }));
    advanceBy(SYNC_FLUSH_MS);
    await act(async () => {
      await Promise.resolve();
    });

    expect(seenFlag()).toBeNull();

    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(introDialog()).not.toBeInTheDocument();

    unmount();
    render(<AiModeIntroVideo />);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(introDialog()).toBeInTheDocument();
  });

  it('stays closed for a user who already dismissed it', () => {
    renderForUser(true);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(introDialog()).not.toBeInTheDocument();
  });

  it('waits for the signed-in user before opening', () => {
    render(<AiModeIntroVideo />);
    advanceBy(AI_MODE_INTRO_VIDEO_DELAY_MS);

    expect(introDialog()).not.toBeInTheDocument();
  });
});
