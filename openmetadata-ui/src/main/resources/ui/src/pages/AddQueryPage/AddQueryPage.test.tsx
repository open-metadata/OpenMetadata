/*
 *  Copyright 2023 Collate.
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
import { MOCK_TABLE } from '../../mocks/TableData.mock';
import { postQuery } from '../../rest/queryAPI';
import { searchQuery } from '../../rest/searchAPI';
import AddQueryPage from './AddQueryPage.component';

jest.mock('@openmetadata/ui-core-components', () => {
  const actual = jest.requireActual('@openmetadata/ui-core-components');
  const Autocomplete = ({
    'data-testid': testId,
    entityLabel,
    filterOption,
    isLoading,
    items = [],
    onSearchChange,
  }: {
    'data-testid': string;
    entityLabel?: string;
    filterOption?: (item: { label: string }, text: string) => boolean;
    isLoading?: boolean;
    items?: { id: string; label: string }[];
    onSearchChange: (text: string) => void;
  }) => {
    // Filters like core: by label unless the caller passes filterOption.
    const [text, setText] = jest.requireActual('react').useState('');

    return (
      <>
        <input
          aria-label={testId}
          data-entity-label={entityLabel}
          data-loading={String(Boolean(isLoading))}
          data-testid={testId}
          onChange={(event) => {
            setText(event.target.value);
            onSearchChange(event.target.value);
          }}
        />
        {items
          .filter((item) =>
            filterOption
              ? filterOption(item, text)
              : item.label.toLowerCase().includes(text.toLowerCase())
          )
          .map((item) => (
            <span key={item.id}>{item.label}</span>
          ))}
      </>
    );
  };
  Autocomplete.Item = actual.Autocomplete.Item;

  return { ...actual, Autocomplete };
});
jest.mock('../../rest/tableAPI', () => ({
  getTableDetailsByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve({ data: MOCK_TABLE })),
}));
jest.mock('../../rest/queryAPI', () => ({
  postQuery: jest.fn().mockImplementation(() => Promise.resolve()),
}));
jest.mock('../../rest/searchAPI', () => ({
  searchQuery: jest.fn().mockImplementation(() => Promise.resolve()),
}));
jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockReturnValue({ fqn: MOCK_TABLE.fullyQualifiedName }),
  useNavigate: jest.fn(),
}));

jest.mock('../../hoc/withPageLayout', () => ({
  withPageLayout: jest.fn().mockImplementation((Component) => Component),
}));
jest.mock(
  '../../components/common/TitleBreadcrumb/TitleBreadcrumb.component',
  () => {
    return jest.fn().mockImplementation(() => <div>TitleBreadcrumb</div>);
  }
);
jest.mock('../../components/Database/SchemaEditor/SchemaEditor', () => {
  return jest
    .fn()
    .mockImplementation(({ onChange }) => (
      <textarea
        aria-label="SchemaEditor"
        onChange={(e) => onChange(e.target.value)}
      />
    ));
});
jest.mock('../../components/common/RichTextEditor/RichTextEditor', () => {
  return jest.fn().mockImplementation(() => <div>RichTextEditor</div>);
});
jest.mock('../../components/common/ResizablePanels/ResizablePanels', () =>
  jest.fn().mockImplementation(({ firstPanel, secondPanel }) => (
    <>
      <div>{firstPanel.children}</div>
      <div>{secondPanel.children}</div>
    </>
  ))
);
jest.mock('../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockImplementation(() => ({
    permissions: {
      query: {
        Create: true,
      },
    },
  })),
}));

const mockProps = {
  pageTitle: 'add-query',
};

describe('AddQueryPage test', () => {
  it('Component should render', async () => {
    render(<AddQueryPage {...mockProps} />);

    expect(await screen.findByText('TitleBreadcrumb')).toBeInTheDocument();
    expect(await screen.findByLabelText('SchemaEditor')).toBeInTheDocument();
    expect(await screen.findByText('RichTextEditor')).toBeInTheDocument();
    expect(await screen.findByTestId('query-used-in')).toBeInTheDocument();
    expect(await screen.findByTestId('form-title')).toBeInTheDocument();
    expect(await screen.findByTestId('query-form')).toBeInTheDocument();
    expect(
      await screen.findByTestId('sql-editor-container')
    ).toBeInTheDocument();
    expect(await screen.findByTestId('cancel-btn')).toBeInTheDocument();
    expect(await screen.findByTestId('save-btn')).toBeInTheDocument();
  });

  it('shows loading in the tables picker from the keystroke', async () => {
    render(<AddQueryPage {...mockProps} />);

    const picker = await screen.findByTestId('query-used-in');

    expect(picker).toHaveAttribute('data-loading', 'false');
    expect(picker).toHaveAttribute('data-entity-label', 'label.table-plural');

    await act(async () => {
      fireEvent.change(picker, { target: { value: 'orders' } });
    });

    expect(picker).toHaveAttribute('data-loading', 'true');
  });

  it('shows every table the search returns, even when its name does not contain the typed text', async () => {
    (searchQuery as jest.Mock).mockResolvedValue({
      hits: {
        hits: [{ _source: { id: 'orders-id', displayName: 'Sales Ledger' } }],
      },
    });
    render(<AddQueryPage {...mockProps} />);

    const picker = await screen.findByTestId('query-used-in');
    await act(async () => {
      fireEvent.change(picker, { target: { value: 'shop.orders' } });
    });
    await act(async () => {
      jest.advanceTimersByTime(300);
    });

    expect(await screen.findByText('Sales Ledger')).toBeInTheDocument();
  });

  it('requires a query before saving', async () => {
    render(<AddQueryPage {...mockProps} />);

    await act(async () => {
      fireEvent.click(await screen.findByTestId('save-btn'));
    });

    expect(postQuery).not.toHaveBeenCalled();
  });

  it('saves the typed query', async () => {
    render(<AddQueryPage {...mockProps} />);

    fireEvent.change(await screen.findByLabelText('SchemaEditor'), {
      target: { value: 'select 1' },
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('save-btn'));
    });

    expect(postQuery).toHaveBeenCalledWith(
      expect.objectContaining({ query: 'select 1' })
    );
  });
});
