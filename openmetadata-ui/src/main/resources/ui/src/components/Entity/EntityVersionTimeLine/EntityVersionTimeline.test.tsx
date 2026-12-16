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
import { fireEvent, render, screen } from '@testing-library/react';
import { useLimitStore } from '../../../context/LimitsProvider/useLimitsStore';
import { EntityType } from '../../../enums/entity.enum';
import { ChangeDescription } from '../../../generated/entity/type';
import EntityVersionTimeLine from './EntityVersionTimeLine';
import { VersionButton } from './VersionButton';

jest.mock('../../common/PopOverCard/UserPopOverCard', () => ({
  __esModule: true,
  default: ({ userName }: { userName: string }) => <p>{userName}</p>,
}));

const user = {
  name: 'John Doe displayName',
  displayName: 'John Doe displayName',
};

jest.mock('../../../hooks/user-profile/useUserProfile', () => ({
  useUserProfile: jest.fn().mockImplementation(() => [false, false, user]),
}));

jest.mock('../../../context/LimitsProvider/useLimitsStore', () => ({
  useLimitStore: jest
    .fn()
    .mockReturnValue({ resourceLimit: {}, getResourceLimit: jest.fn() }),
}));

describe('VersionButton', () => {
  const version = {
    updatedBy: 'John Doe',
    version: '1.0',
    changeDescription: {} as ChangeDescription,
    updatedAt: 123,
    glossary: '',
  };

  const onVersionSelect = jest.fn();
  const selected = false;
  const isMajorVersion = false;

  it('renders version number', () => {
    render(
      <VersionButton
        isMajorVersion={isMajorVersion}
        selected={selected}
        summary="Some change description"
        version={version}
        onVersionSelect={onVersionSelect}
      />
    );
    const versionNumber = screen.getByText('v1.0');

    expect(versionNumber).toBeInTheDocument();
  });

  it('renders change description', () => {
    render(
      <VersionButton
        isMajorVersion={isMajorVersion}
        selected={selected}
        summary="Some change description"
        version={version}
        onVersionSelect={onVersionSelect}
      />
    );
    const changeDescription = screen.getByText('Some change description');

    expect(changeDescription).toBeInTheDocument();
  });

  it('should render updatedBy with UserPopoverCard', async () => {
    render(
      <VersionButton
        isMajorVersion={isMajorVersion}
        selected={selected}
        summary="Some change description"
        version={version}
        onVersionSelect={onVersionSelect}
      />
    );

    const ownerDisplayName = await screen.findByText('John Doe');

    expect(ownerDisplayName).toBeInTheDocument();
  });

  it('should name the bot that made the change on behalf of the author', () => {
    render(
      <VersionButton
        isMajorVersion={isMajorVersion}
        selected={selected}
        summary="Some change description"
        version={{ ...version, impersonatedBy: 'caip-bot' }}
        onVersionSelect={onVersionSelect}
      />
    );

    const impersonation = screen.getByTestId('version-impersonated-by');

    expect(impersonation).toHaveTextContent('label.impersonated-by-with-colon');
    expect(impersonation).toHaveTextContent('caip-bot');
  });

  it.each([
    ['a direct change', undefined],
    ['a legacy CSV import', version.updatedBy],
  ])('does not render an impersonation row for %s', (_, impersonatedBy) => {
    render(
      <VersionButton
        isMajorVersion={isMajorVersion}
        selected={selected}
        summary="Some change description"
        version={{ ...version, impersonatedBy }}
        onVersionSelect={onVersionSelect}
      />
    );

    expect(screen.getByText(version.updatedBy)).toBeInTheDocument();
    expect(
      screen.queryByTestId('version-impersonated-by')
    ).not.toBeInTheDocument();
  });

  it('calls onVersionSelect when clicked', () => {
    render(
      <VersionButton
        isMajorVersion={isMajorVersion}
        selected={selected}
        summary="Some change description"
        version={version}
        onVersionSelect={onVersionSelect}
      />
    );
    const versionButton = screen.getByTestId('version-selector-v1.0');
    fireEvent.click(versionButton);

    expect(onVersionSelect).toHaveBeenCalledWith('1.0');
  });

  it('marks major and current versions with badges', () => {
    render(
      <VersionButton
        isCurrent
        isMajorVersion
        selected={selected}
        version={version}
        onVersionSelect={onVersionSelect}
      />
    );

    expect(screen.getByText('label.major')).toBeInTheDocument();
    expect(screen.getByText('label.current')).toBeInTheDocument();
  });

  it('renders a read-only row with its action when no select handler is given', () => {
    const onRestore = jest.fn();
    render(
      <VersionButton
        action={<button onClick={onRestore}>restore</button>}
        version={version}
      />
    );

    expect(
      screen.queryByRole('button', { name: 'v1.0' })
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('restore'));

    expect(onRestore).toHaveBeenCalled();
  });
});

describe('EntityVersionTimeLine', () => {
  const entry = (v: number, previousVersion: number) =>
    JSON.stringify({
      updatedBy: 'John Doe',
      version: v,
      updatedAt: 123,
      changeDescription: { previousVersion },
    });

  it('marks only the latest version as current', () => {
    render(
      <EntityVersionTimeLine
        currentVersion="0.1"
        versionHandler={jest.fn()}
        versionList={{
          entityType: 'table',
          versions: [entry(0.2, 0.1), entry(0.1, 0.1)],
        }}
        onBack={jest.fn()}
      />
    );

    expect(screen.getAllByText('label.current')).toHaveLength(1);
    expect(screen.getByTestId('version-entry-v0.2')).toHaveTextContent(
      'label.current'
    );
    expect(screen.getByTestId('version-history-close')).toBeInTheDocument();
  });

  it('shows a version label in place of the number and keeps the number beside it', () => {
    render(
      <EntityVersionTimeLine
        currentVersion="0.2"
        versionHandler={jest.fn()}
        versionLabels={new Map([[0.2, 'Published 3']])}
        versionList={{
          entityType: 'table',
          versions: [entry(0.2, 0.1), entry(0.1, 0.1)],
        }}
        onBack={jest.fn()}
      />
    );

    const labelled = screen.getByTestId('version-entry-v0.2');

    expect(labelled).toHaveAccessibleName('Published 3 v0.2');
    expect(labelled).toHaveTextContent('Published 3v0.2');
    expect(screen.getByTestId('version-entry-v0.1')).toHaveAccessibleName(
      'v0.1'
    );
  });

  it('keeps the connector under the last visible row when hidden versions follow', () => {
    (useLimitStore as unknown as jest.Mock).mockReturnValueOnce({
      resourceLimit: { table: { configuredLimit: { maxVersions: 1 } } },
      getResourceLimit: jest.fn(),
    });

    render(
      <EntityVersionTimeLine
        currentVersion="0.2"
        entityType={EntityType.TABLE}
        versionHandler={jest.fn()}
        versionList={{
          entityType: 'table',
          versions: [entry(0.2, 0.1), entry(0.1, 0.1)],
        }}
        onBack={jest.fn()}
      />
    );

    expect(screen.getByTestId('version-connector-v0.2')).not.toHaveClass(
      'tw:group-last:hidden'
    );
    expect(screen.getByTestId('version-connector-v0.1')).toHaveClass(
      'tw:group-last:hidden'
    );
  });

  it('renders as the fixed full-height overlay dialog', () => {
    render(
      <EntityVersionTimeLine
        currentVersion="0.1"
        versionHandler={jest.fn()}
        versionList={{ entityType: 'table', versions: [entry(0.1, 0.1)] }}
        onBack={jest.fn()}
      />
    );

    expect(screen.getByRole('dialog')).toHaveClass('versions-list-container');
  });
});
