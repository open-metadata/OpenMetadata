/*
 *  Copyright 2024 Collate.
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

import { act, fireEvent, render, screen } from '@testing-library/react';
import { useTranslation } from 'react-i18next';
import ExpandableCard from './ExpandableCard';

describe('ExpandableCard', () => {
  const mockT = jest.fn((key) => key);
  const mockOnExpandStateChange = jest.fn();
  const mockCardProps = {
    title: 'Test Card',
    className: 'test-class',
  };

  beforeEach(() => {
    (useTranslation as jest.Mock).mockReturnValue({ t: mockT });
    jest.clearAllMocks();
  });

  describe('Rendering', () => {
    it('renders with basic props', () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          <div data-testid="test-content">Test Content</div>
        </ExpandableCard>
      );

      expect(screen.getByText('Test Card')).toBeInTheDocument();
      expect(screen.getByTestId('test-content')).toBeInTheDocument();
    });

    it('renders with custom data-testid', () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="custom-test-id">
          <div>Test Content</div>
        </ExpandableCard>
      );

      expect(screen.getByTestId('custom-test-id')).toBeInTheDocument();
    });

    it('hides the body when collapsed but keeps children mounted', async () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          <div data-testid="test-content">Test Content</div>
        </ExpandableCard>
      );

      await act(async () => {
        fireEvent.click(screen.getByRole('button'));
      });

      expect(screen.getByTestId('test-content')).not.toBeVisible();
      expect(screen.getByTestId('test-content')).toBeInTheDocument();
    });

    it('renders with complex nested children', () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          <div data-testid="parent">
            <div data-testid="child-1">Child 1</div>
            <div data-testid="child-2">
              <span>Nested Content</span>
            </div>
          </div>
        </ExpandableCard>
      );

      expect(screen.getByTestId('parent')).toBeInTheDocument();
      expect(screen.getByTestId('child-1')).toBeInTheDocument();
      expect(screen.getByTestId('child-2')).toBeInTheDocument();
      expect(screen.getByText('Nested Content')).toBeInTheDocument();
    });
  });

  describe('hideHeader and bodyClassName', () => {
    it('hides the title row and its toggle when hideHeader is set', () => {
      render(
        <ExpandableCard hideHeader cardProps={mockCardProps}>
          <div data-testid="test-content">Test Content</div>
        </ExpandableCard>
      );

      expect(screen.queryByText('Test Card')).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('expand-collapse-icon')
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('test-content')).toBeInTheDocument();
    });

    it('replaces the default body padding with bodyClassName', () => {
      render(
        <ExpandableCard bodyClassName="tw:p-0" cardProps={mockCardProps}>
          <div data-testid="test-content">Test Content</div>
        </ExpandableCard>
      );

      const body = screen.getByTestId('test-content').parentElement;

      expect(body).toHaveClass('expandable-card-body', 'tw:p-0');
      expect(body).not.toHaveClass('tw:p-5');
    });

    it('keeps the default body padding without bodyClassName', () => {
      render(
        <ExpandableCard cardProps={mockCardProps}>
          <div data-testid="test-content">Test Content</div>
        </ExpandableCard>
      );

      expect(screen.getByTestId('test-content').parentElement).toHaveClass(
        'tw:p-5'
      );
    });
  });

  describe('Expand/Collapse Functionality', () => {
    it('toggles expansion state on button click', async () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      const expandButton = screen.getByRole('button');

      // Initial state (collapsed)
      expect(expandButton.closest('[data-testid="card"]')).toHaveClass(
        'expanded'
      );

      // Click to collapse
      await act(async () => {
        fireEvent.click(expandButton);
      });

      expect(expandButton.closest('[data-testid="card"]')).not.toHaveClass(
        'collapsed'
      );

      // Click to expand again
      await act(async () => {
        fireEvent.click(expandButton);
      });

      expect(expandButton.closest('[data-testid="card"]')).toHaveClass(
        'expanded'
      );
    });

    it('calls onExpandStateChange when expansion state changes', async () => {
      render(
        <ExpandableCard
          cardProps={mockCardProps}
          dataTestId="card"
          onExpandStateChange={mockOnExpandStateChange}>
          <div>Test Content</div>
        </ExpandableCard>
      );

      const expandButton = screen.getByRole('button');

      // Initial state is expanded (true)
      await act(async () => {
        fireEvent.click(expandButton);
      });

      expect(mockOnExpandStateChange).toHaveBeenCalledWith(true);

      await act(async () => {
        fireEvent.click(expandButton);
      });

      expect(mockOnExpandStateChange).toHaveBeenCalledWith(false);
    });

    it('disables expand/collapse when isExpandDisabled is true', () => {
      render(
        <ExpandableCard
          isExpandDisabled
          cardProps={mockCardProps}
          dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      const expandButton = screen.getByRole('button');

      expect(expandButton).toBeDisabled();
    });

    it('maintains expansion state when disabled', async () => {
      render(
        <ExpandableCard
          isExpandDisabled
          cardProps={mockCardProps}
          dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      const expandButton = screen.getByRole('button');

      // Initial state
      expect(expandButton.closest('[data-testid="card"]')).toHaveClass(
        'expanded'
      );

      // Click should not change state
      await act(async () => {
        fireEvent.click(expandButton);
      });

      expect(expandButton.closest('[data-testid="card"]')).toHaveClass(
        'expanded'
      );
    });
  });

  describe('Styling', () => {
    it('applies custom className from cardProps', () => {
      render(
        <ExpandableCard
          cardProps={{
            ...mockCardProps,
            className: 'custom-class',
          }}
          dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      const card = screen.getByRole('button').closest('[data-testid="card"]');

      expect(card).toHaveClass('custom-class');
    });

    it('applies default classes correctly', () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      const card = screen.getByRole('button').closest('[data-testid="card"]');

      expect(card).toHaveClass('tw:w-full');
    });

    it('applies expanded class when expanded', () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      const card = screen.getByRole('button').closest('[data-testid="card"]');

      expect(card).toHaveClass('expanded');
    });
  });

  describe('Edge Cases', () => {
    it('works without onExpandStateChange callback', async () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      const expandButton = screen.getByRole('button');

      await act(async () => {
        fireEvent.click(expandButton);
      });

      const card = screen.getByRole('button').closest('[data-testid="card"]');

      expect(card).not.toHaveClass('expanded');
    });

    it('works with minimal cardProps', () => {
      render(
        <ExpandableCard cardProps={{}} dataTestId="card">
          <div>Test Content</div>
        </ExpandableCard>
      );

      expect(screen.getByRole('button')).toBeInTheDocument();
    });

    it('handles empty children', () => {
      render(
        <ExpandableCard cardProps={mockCardProps} dataTestId="card">
          {null}
        </ExpandableCard>
      );

      expect(screen.getByRole('button')).toBeInTheDocument();
    });
  });
});
