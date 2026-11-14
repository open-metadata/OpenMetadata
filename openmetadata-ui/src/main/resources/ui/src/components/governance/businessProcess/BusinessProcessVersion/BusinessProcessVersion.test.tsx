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
import { fireEvent, screen } from '@testing-library/react';
import { getBusinessProcessDocument } from '../../../../rest/businessProcessAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { COLLABORATION_XML } from '../ProcessCanvas/ProcessCanvas.mock';
import BusinessProcessVersion, {
  BusinessProcessVersionProps,
} from './BusinessProcessVersion';

jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessDocument: jest.fn(),
}));
jest.mock('../ProcessCanvas/ProcessCanvas', () => ({
  __esModule: true,
  default: ({ xml }: { xml: string }) => (
    <div data-testid="canvas">{xml.length}</div>
  ),
}));
jest.mock(
  '../../../DataAssets/DataAssetsVersionHeader/DataAssetsVersionHeader',
  () => ({
    __esModule: true,
    default: ({
      displayName,
      version,
      onVersionClick,
    }: {
      displayName: string;
      version?: string;
      onVersionClick: () => void;
    }) => (
      <>
        <button data-testid="version-header" onClick={onVersionClick}>
          {displayName}
        </button>
        <span data-testid="version-header-version">{version}</span>
      </>
    ),
  })
);
jest.mock(
  '../../../Entity/EntityVersionTimeLine/EntityVersionTimeLine',
  () => ({
    __esModule: true,
    default: () => <div data-testid="timeline" />,
  })
);
jest.mock('../../../common/EntityDescription/Description', () => ({
  __esModule: true,
  default: ({ description }: { description: string }) => (
    <div data-testid="version-description">{description}</div>
  ),
}));

const props = (
  overrides: Partial<BusinessProcessVersionProps> = {}
): BusinessProcessVersionProps => ({
  backHandler: jest.fn(),
  currentVersionData: {
    id: 'pm-1',
    name: 'orders-flow',
    displayName: 'Orders flow',
    description: 'Order handling',
    document: { sha256: 'abc' },
    changeDescription: {
      fieldsAdded: [],
      fieldsUpdated: [],
      fieldsDeleted: [],
    },
  } as never,
  domains: [],
  isVersionLoading: false,
  owners: [],
  slashedName: [],
  tier: {} as never,
  version: '0.2',
  versionHandler: jest.fn(),
  versionList: { versions: [] } as never,
  ...overrides,
});

describe('BusinessProcessVersion', () => {
  beforeEach(() => jest.clearAllMocks());

  it("draws the diagram of that version, read-only, next to the version's description", async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue(
      COLLABORATION_XML
    );

    renderWithQueryClient(<BusinessProcessVersion {...props()} />);

    expect(await screen.findByTestId('canvas')).toHaveTextContent(
      String(COLLABORATION_XML.length)
    );
    expect(getBusinessProcessDocument).toHaveBeenCalledWith('pm-1', '0.2');
    expect(screen.getByTestId('version-description')).toHaveTextContent(
      'Order handling'
    );
    expect(screen.getByTestId('timeline')).toBeInTheDocument();
  });

  it('summarises what the document change touched, leaving out zero counts', async () => {
    (getBusinessProcessDocument as jest.Mock).mockResolvedValue(
      COLLABORATION_XML
    );
    const base = props();

    renderWithQueryClient(
      <BusinessProcessVersion
        {...props({
          currentVersionData: {
            ...base.currentVersionData,
            document: {
              sha256: 'abc',
              changes: {
                elementsAdded: 2,
                elementsChanged: 3,
                elementsRemoved: 0,
                flowsAdded: 0,
                flowsChanged: 0,
                flowsRemoved: 1,
              },
            },
          } as never,
        })}
      />
    );

    expect(
      await screen.findByTestId('process-version-changes')
    ).toHaveTextContent(
      'label.elements-added-count · label.elements-changed-count · label.flows-removed-count'
    );
  });

  it('asks for no document when the version has none and goes back from the header', () => {
    const backHandler = jest.fn();
    renderWithQueryClient(
      <BusinessProcessVersion
        {...props({
          backHandler,
          currentVersionData: { id: 'pm-1', name: 'orders-flow' } as never,
        })}
      />
    );

    fireEvent.click(screen.getByTestId('version-header'));

    expect(getBusinessProcessDocument).not.toHaveBeenCalled();
    expect(screen.queryByTestId('canvas')).toBeNull();
    expect(backHandler).toHaveBeenCalledTimes(1);
  });

  it('names the publish a version made in the header and leaves other versions as numbers', () => {
    const versionList = {
      versions: [
        { version: 0.3, document: { revision: 1 } },
        { version: 0.2, document: { revision: 1 } },
        { version: 0.1 },
      ].map((v) => JSON.stringify(v)),
    } as never;

    const { rerender } = renderWithQueryClient(
      <BusinessProcessVersion {...props({ versionList, version: '0.2' })} />
    );

    expect(screen.getByTestId('version-header-version')).toHaveTextContent(
      'v1 · 0.2'
    );

    rerender(
      <BusinessProcessVersion {...props({ versionList, version: '0.3' })} />
    );

    expect(screen.getByTestId('version-header-version')).toHaveTextContent(
      /^0\.3$/
    );
  });
});
