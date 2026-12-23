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
import { fireEvent, screen, waitFor } from '@testing-library/react';
import { EntityReference } from '../../../generated/entity/type';
import { getDomainStyles } from '../../../rest/domainAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import DomainTags from './DomainTags';

jest.mock('@openmetadata/ui-core-components', () => ({
  DomainTag: ({
    label,
    color,
    icon,
    href,
    inherited,
    inheritedLabel,
    onDelete,
    ['data-testid']: dataTestId,
    closeButtonTestId,
    tooltip,
  }: {
    label: string;
    tooltip?: string;
    color?: string;
    icon?: string;
    href?: string;
    inherited?: boolean;
    inheritedLabel?: string;
    onDelete?: (e: Event) => void;
    'data-testid'?: string;
    closeButtonTestId?: string;
  }) => (
    <div
      data-color={color ?? ''}
      data-href={href ?? ''}
      data-icon={icon ?? ''}
      data-inherited={String(Boolean(inherited))}
      data-inherited-label={inheritedLabel ?? ''}
      data-testid={dataTestId}
      data-tooltip={tooltip ?? ''}>
      {label}
      {onDelete && (
        <button
          data-testid={closeButtonTestId}
          onClick={() => onDelete(new Event('click'))}>
          x
        </button>
      )}
    </div>
  ),
  Button: ({
    children,
    onPress,
    ['data-testid']: dataTestId,
  }: {
    children: React.ReactNode;
    onPress?: () => void;
    'data-testid'?: string;
  }) => (
    <button data-testid={dataTestId} onClick={onPress}>
      {children}
    </button>
  ),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: Record<string, unknown>) =>
      options ? `${key}:${JSON.stringify(options)}` : key,
  }),
}));

jest.mock('../../../rest/domainAPI', () => ({
  getDomainStyles: jest.fn(),
}));

jest.mock('../../../utils/RouterUtils', () => ({
  getDomainPath: (fqn?: string) => `/domain/${fqn}`,
}));

const makeDomain = (
  name: string,
  extra: Partial<EntityReference> = {}
): EntityReference => ({
  id: name,
  type: 'domain',
  name,
  displayName: name,
  fullyQualifiedName: name,
  ...extra,
});

const mockGetDomainStyles = getDomainStyles as jest.Mock;

describe('DomainTags', () => {
  beforeEach(() => {
    mockGetDomainStyles.mockResolvedValue({ data: [] });
  });

  it('should render the empty placeholder when there are no domains', () => {
    renderWithQueryClient(<DomainTags domains={[]} />);

    expect(screen.getByTestId('no-domain-text')).toBeInTheDocument();
  });

  it('should render a chip for each domain linking to its detail page', () => {
    renderWithQueryClient(<DomainTags domains={[makeDomain('Finance')]} />);

    const chip = screen.getByTestId('domain-tag-Finance');

    expect(chip).toHaveTextContent('Finance');
    expect(chip).toHaveAttribute('data-href', '/domain/Finance');
  });

  it('should give each chip its domain name as a tooltip, so a truncated name can be read', () => {
    renderWithQueryClient(
      <DomainTags
        domains={[
          makeDomain('Finance', { displayName: 'Finance & Accounting' }),
        ]}
      />
    );

    expect(screen.getByTestId('domain-tag-Finance')).toHaveAttribute(
      'data-tooltip',
      'Finance & Accounting'
    );
  });

  // Domain references carry no style, so a chip looks its domain's colour and
  // icon up by id; before that every chip drew the default.
  it("should draw each chip in its domain's own colour and icon, from one styles request", async () => {
    mockGetDomainStyles.mockResolvedValue({
      data: [
        {
          id: 'Sales',
          type: 'domain',
          style: { color: '#F14C75', iconURL: 'Database01' },
        },
      ],
    });

    renderWithQueryClient(
      <DomainTags domains={[makeDomain('Sales'), makeDomain('Plain')]} />
    );

    await waitFor(() =>
      expect(screen.getByTestId('domain-tag-Sales')).toHaveAttribute(
        'data-color',
        '#F14C75'
      )
    );

    expect(screen.getByTestId('domain-tag-Sales')).toHaveAttribute(
      'data-icon',
      'Database01'
    );
    expect(screen.getByTestId('domain-tag-Plain')).toHaveAttribute(
      'data-color',
      ''
    );
    expect(mockGetDomainStyles).toHaveBeenCalledTimes(1);
  });

  it('should mark inherited domains and pass the translated inherited label', () => {
    renderWithQueryClient(
      <DomainTags domains={[makeDomain('Finance', { inherited: true })]} />
    );

    const chip = screen.getByTestId('domain-tag-Finance');

    expect(chip).toHaveAttribute('data-inherited', 'true');
    expect(chip.getAttribute('data-inherited-label')).toContain(
      'label.inherited-entity'
    );
  });

  it('should not pass the inherited flag when showInheritedIcon is false', () => {
    renderWithQueryClient(
      <DomainTags
        domains={[makeDomain('Finance', { inherited: true })]}
        showInheritedIcon={false}
      />
    );

    expect(screen.getByTestId('domain-tag-Finance')).toHaveAttribute(
      'data-inherited',
      'false'
    );
  });

  it('should render removable chips (no href) when onRemove is provided', () => {
    const onRemove = jest.fn();
    renderWithQueryClient(
      <DomainTags domains={[makeDomain('Finance')]} onRemove={onRemove} />
    );

    const chip = screen.getByTestId('domain-tag-Finance');

    expect(chip).toHaveAttribute('data-href', '');

    fireEvent.click(screen.getByTestId('remove-domain-Finance'));

    expect(onRemove).toHaveBeenCalledWith(
      expect.objectContaining({ fullyQualifiedName: 'Finance' })
    );
  });

  it('should collapse domains beyond maxVisible behind a "+N More" toggle', () => {
    const domains = [makeDomain('A'), makeDomain('B'), makeDomain('C')];
    renderWithQueryClient(<DomainTags domains={domains} maxVisible={2} />);

    expect(screen.getByTestId('domain-tag-A')).toBeInTheDocument();
    expect(screen.getByTestId('domain-tag-B')).toBeInTheDocument();
    expect(screen.queryByTestId('domain-tag-C')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('show-all-domains'));

    expect(screen.getByTestId('domain-tag-C')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('show-less-domains'));

    expect(screen.queryByTestId('domain-tag-C')).not.toBeInTheDocument();
  });
});
