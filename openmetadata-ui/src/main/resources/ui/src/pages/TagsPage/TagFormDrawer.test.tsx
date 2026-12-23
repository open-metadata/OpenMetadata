/*
 *  Copyright 2025 Collate.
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

import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { UseFormReturn } from 'react-hook-form';
import TagFormDrawer from './TagFormDrawer';
import { TagFormValues } from './TagsPage.interface';

jest.mock('./TagsForm', () => {
  return jest.fn(() => <div data-testid="tags-form">Tags Form</div>);
});

const mockForm = {
  control: {},
  handleSubmit: jest.fn(),
  reset: jest.fn(),
  formState: { isSubmitSuccessful: false },
} as unknown as UseFormReturn<TagFormValues>;

describe('TagFormDrawer', () => {
  const mockOnClose = jest.fn();
  const mockOnSubmit = jest.fn();

  const defaultProps = {
    open: true,
    form: mockForm,
    isTier: false,
    isLoading: false,
    permissions: {
      createTags: true,
      editAll: true,
      editDescription: true,
      editDisplayName: true,
    },
    tagsFormHeader: 'Add Tag',
    onClose: mockOnClose,
    onSubmit: mockOnSubmit,
  };

  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('should render drawer when open is true', () => {
    render(<TagFormDrawer {...defaultProps} />);

    expect(screen.getByTestId('tag-form-drawer')).toBeInTheDocument();
    expect(screen.getByTestId('form-heading')).toHaveTextContent('Add Tag');
  });

  it('should not render drawer when open is false', () => {
    render(<TagFormDrawer {...defaultProps} open={false} />);

    expect(screen.queryByTestId('tag-form-drawer')).not.toBeInTheDocument();
  });

  it('should render the floating drawer, named by its title', () => {
    render(<TagFormDrawer {...defaultProps} />);

    expect(screen.getByRole('dialog', { name: 'Add Tag' })).toHaveAttribute(
      'data-variant',
      'floating'
    );
  });

  it('should stay open on a backdrop click and close on Escape', async () => {
    const user = userEvent.setup({
      advanceTimers: jest.advanceTimersByTime,
    });
    render(<TagFormDrawer {...defaultProps} />);

    await user.click(screen.getByTestId('tag-form-drawer'));

    expect(mockOnClose).not.toHaveBeenCalled();

    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });

    expect(mockOnClose).toHaveBeenCalledTimes(1);
  });

  it('should call onClose when close button is clicked', () => {
    render(<TagFormDrawer {...defaultProps} />);

    const closeButton = screen.getByRole('button', { name: 'label.close' });

    fireEvent.click(closeButton);

    expect(mockOnClose).toHaveBeenCalledTimes(1);
  });

  it('should call onClose when cancel button is clicked', () => {
    render(<TagFormDrawer {...defaultProps} />);

    const cancelButton = screen.getByTestId('cancel-button');

    fireEvent.click(cancelButton);

    expect(mockOnClose).toHaveBeenCalledTimes(1);
  });

  it('should render TagsForm component', () => {
    render(<TagFormDrawer {...defaultProps} />);

    expect(screen.getByTestId('tags-form')).toBeInTheDocument();
  });

  it('should apply disabled attribute to save button when isLoading is true', () => {
    render(<TagFormDrawer {...defaultProps} isLoading />);

    const saveButton = screen.getByTestId('save-button');

    expect(saveButton).toBeDisabled();
  });

  it('should display "Save" text in save button when isLoading is false', () => {
    render(<TagFormDrawer {...defaultProps} />);

    const saveButton = screen.getByTestId('save-button');

    expect(saveButton).toHaveTextContent('label.save');
  });
});
