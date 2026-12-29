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
import { FQN_SEPARATOR_CHAR } from '../constants/char.constants';
import { EntityType, FqnPart } from '../enums/entity.enum';
import { SearchIndex } from '../enums/search.enum';
import { suggestions, userMentionItemWithAvatar } from './FeedUtils';
import {
  entityDisplayName,
  getBackendFormat,
  getEntityField,
  getEntityFQN,
  getEntityType,
  getFrontEndFormat,
} from './FeedUtilsPure';
import { getPartialNameFromTableFQN } from './FqnUtils';
jest.mock('../rest/searchAPI', () => ({
  searchQuery: jest.fn().mockResolvedValue({
    hits: {
      hits: [
        {
          _source: {
            entityType: 'Table',
            name: 'Table1',
            displayName: 'Table 1',
            fullyQualifiedName: 'db.schema.Table1',
          },
          _id: '1',
          _index: SearchIndex.TEAM,
        },
      ],
    },
  }),
}));

jest.mock('./StringUtils', () => ({
  getEncodedFqn: jest.fn().mockImplementation((fqn) => encodeURIComponent(fqn)),
  getDecodedFqn: jest.fn().mockImplementation((fqn) => decodeURIComponent(fqn)),
}));

jest.mock('./FeedUtils', () => ({
  ...jest.requireActual('./FeedUtils'),
  buildMentionLink: jest.fn().mockReturnValue('buildMentionLink'),
  getEntityBreadcrumbs: jest.fn().mockReturnValue('entityBreadcrumbs'),
}));

jest.mock('./EntityDisplayPureUtils', () => ({
  getEntityPlaceHolder: jest.fn().mockReturnValue('entityPlaceHolder'),
}));

jest.mock('./FqnUtils', () => ({
  ...jest.requireActual('./FqnUtils'),
  getPartialNameFromTableFQN: jest.fn(),
}));

describe('Feed Utils', () => {
  it('should getEntityType return the correct entity type', () => {
    expect(getEntityType('<#E::table::db.schema.table>')).toBe('table');
  });

  it('should getEntityFQN return the correct entity FQN', () => {
    expect(getEntityFQN('<#E::table::db.schema.table>')).toBe(
      'db.schema.table'
    );
  });

  it('should getEntityField return the correct entity field', () => {
    expect(getEntityField('<#E::table::db.schema.table::description>')).toBe(
      'description'
    );
  });

  it('should return mention suggestions for "@" mentionChar', async () => {
    const searchTerm = '';
    const mentionChar = '@';

    const result = await suggestions(searchTerm, mentionChar);

    expect(result).toEqual([
      {
        displayName: 'Table 1',
        id: '1',
        value: 'entityPlaceHolder',
        link: 'http://localhost/undefined/Table1',
        name: 'Table1',
        type: 'team',
      },
    ]);
  });

  it('should return correct backend format for a given message', () => {
    const message = `<#E::user::"admin"|[@admin](http://localhost:3000/users/admin)> test`;
    const result = getBackendFormat(message);

    const expectedResult = `<#E::user::"admin"|<#E::user::admin|[@admin](http://localhost:3000/users/admin)>> test`;

    expect(result).toStrictEqual(expectedResult);
  });

  it('should return correct backend format for a given message having . in username', () => {
    const message = `<#E::user::"admin.test"|[@admin.test](http://localhost:3000/users/%22admin.test%22)> test`;
    const result = getBackendFormat(message);

    const expectedResult = `<#E::user::"admin.test"|<#E::user::"admin.test"|[@admin.test](http://localhost:3000/users/%22admin.test%22)>> test`;

    expect(result).toStrictEqual(expectedResult);
  });

  // entityDisplayName
  it('should call getPartialNameFromTableFQN when entity type is TestSuite', () => {
    const fqn = 'test.testSuite';

    entityDisplayName(EntityType.TEST_SUITE, fqn);

    expect(getPartialNameFromTableFQN).toHaveBeenCalledWith(
      fqn,
      [FqnPart.TestCase],
      FQN_SEPARATOR_CHAR
    );
  });
});

describe('getFrontEndFormat', () => {
  it('should return correct frontend format for user mention', () => {
    const message =
      '<#E::user::admin|[@admin](http://localhost:3000/users/admin)>';
    const result = getFrontEndFormat(message);

    expect(result).toBe('[@admin](http://localhost:3000/users/admin)');
  });

  it('should return correct frontend format for api endpoint with chinese characters', () => {
    const encodedFqn = 'pw-api-service.collection.%E6%B5%8B%E8%AF%95';
    const decodedFqn = 'pw-api-service.collection.测试';
    const message = `<#E::apiEndpoint::${encodedFqn}|[#apiEndpoint/${decodedFqn}](http://localhost:3000/apiEndpoint/${encodedFqn})>`;

    const result = getFrontEndFormat(message);

    expect(result).toBe(
      `[#apiEndpoint/${decodedFqn}](http://localhost:3000/apiEndpoint/${decodedFqn})`
    );
  });

  it('should return correct frontend format for user mention with encoded characters in URL', () => {
    const userName = '测试';
    const encodedName = encodeURIComponent(userName);
    const message = `<#E::user::${userName}|[@${userName}](http://localhost:3000/users/${encodedName})>`;

    const result = getFrontEndFormat(message);

    expect(result).toBe(
      `[@${userName}](http://localhost:3000/users/${userName})`
    );
  });

  it('should handle message without mentions', () => {
    const message = 'Hello world';

    expect(getFrontEndFormat(message)).toBe('Hello world');
  });
});

describe('userMentionItemWithAvatar', () => {
  const item = {
    id: '1',
    value: 'Aaron Johnson',
    link: '/users/aaron_johnson0',
    name: 'aaron_johnson0',
    displayName: 'Aaron Johnson',
    breadcrumbs: [],
  };

  it('fills the mention row with the avatar and name before returning it', () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation();

    const element = userMentionItemWithAvatar(item);

    const legacyRenderWarnings = consoleError.mock.calls.filter((args) =>
      String(args[0]).includes('ReactDOM.render')
    );
    consoleError.mockRestore();

    expect(element.querySelector('[data-testid="avatar"]')).toHaveTextContent(
      'A'
    );
    expect(element).toHaveTextContent('Aaron Johnson');
    expect(legacyRenderWarnings).toEqual([]);
  });

  it('shows the profile image when the user has one', () => {
    const element = userMentionItemWithAvatar(item, {
      id: '1',
      name: 'aaron_johnson0',
      email: 'aaron@example.com',
      profile: { images: { image: 'https://example.com/a.png' } },
    });

    expect(
      element.querySelector('[data-testid="profile-image"]')
    ).toHaveAttribute('src', 'https://example.com/a.png');
  });
});
