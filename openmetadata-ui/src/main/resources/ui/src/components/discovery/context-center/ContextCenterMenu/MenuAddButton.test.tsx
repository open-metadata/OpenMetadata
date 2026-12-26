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

import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import MenuAddButton from './MenuAddButton';

const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
const onArticle = jest.fn();
const onFolder = jest.fn();
const ARTICLE = { id: 'article', label: 'New article', onAction: onArticle };
const FOLDER = { id: 'folder', label: 'New folder', onAction: onFolder };

describe('MenuAddButton', () => {
  beforeEach(() => jest.clearAllMocks());

  it('is not there when nothing can be added', () => {
    render(<MenuAddButton actions={[]} label="Add" testId="add" />);

    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('runs its only action on press', async () => {
    render(<MenuAddButton actions={[ARTICLE]} label="Add" testId="add" />);
    await user.click(screen.getByRole('button', { name: 'New article' }));

    expect(onArticle).toHaveBeenCalledTimes(1);
  });

  it('opens a menu for several actions and runs the chosen one', async () => {
    render(
      <MenuAddButton actions={[ARTICLE, FOLDER]} label="Add" testId="add" />
    );
    await user.click(screen.getByRole('button', { name: 'Add' }));
    await user.click(
      await screen.findByRole('menuitem', { name: 'New folder' })
    );

    expect(onFolder).toHaveBeenCalledTimes(1);
    expect(onArticle).not.toHaveBeenCalled();
  });
});
