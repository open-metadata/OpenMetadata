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
import ArticlesEmptyState from './ArticlesEmptyState';

const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
const onCreateArticle = jest.fn();

describe('ArticlesEmptyState', () => {
  it('offers to write the first article', async () => {
    render(<ArticlesEmptyState canCreate onCreateArticle={onCreateArticle} />);
    await user.click(screen.getByRole('button', { name: 'label.new-article' }));

    expect(onCreateArticle).toHaveBeenCalledTimes(1);
  });

  it('only explains articles to a person who may not create them', () => {
    render(
      <ArticlesEmptyState canCreate={false} onCreateArticle={onCreateArticle} />
    );

    expect(screen.getByText('label.create-an-article')).toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });
});
