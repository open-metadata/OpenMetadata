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
import { Document } from '../../../../../../generated/entity/docStore/document';
import {
  Persona,
  ProviderType,
} from '../../../../../../generated/entity/teams/persona';
import { User } from '../../../../../../generated/entity/teams/user';
import {
  copyLayoutData,
  getCopyName,
  getMemberSource,
  getMembersQueryFilter,
  getShortDescription,
  isPrebuiltPersona,
  splitMembers,
} from './prebuiltPersona.utils';

const SOURCE = { id: 'p1', name: 'MarketplaceConsumer' } as Persona;
const TARGET = { id: 'p2', name: 'Copy' } as Persona;
const ALICE = { id: 'u1', type: 'user' };
const SALES = { id: 't1', type: 'team' };

describe('prebuiltPersona.utils', () => {
  it('treats only system personas as prebuilt', () => {
    expect(isPrebuiltPersona({ provider: ProviderType.System })).toBe(true);
    expect(isPrebuiltPersona({ provider: ProviderType.User })).toBe(false);
    expect(isPrebuiltPersona({})).toBe(false);
    expect(isPrebuiltPersona(undefined)).toBe(false);
  });

  it('shortens a description to its first sentence', () => {
    expect(getShortDescription('Finds v2.0 data. Asks for access.')).toBe(
      'Finds v2.0 data.'
    );
    expect(getShortDescription('No full stop')).toBe('No full stop');
    expect(getShortDescription(undefined)).toBe('');
  });

  it('names copies differently over time', () => {
    expect(getCopyName(SOURCE, 1)).toMatch(/^MarketplaceConsumer-copy-\w+$/);
    expect(getCopyName(SOURCE, 1)).not.toBe(getCopyName(SOURCE, 2));
  });

  it('copies the layout and moves the preferences of the source persona only', () => {
    const document = {
      data: {
        pages: [{ pageType: 'Domain' }],
        personaPreferences: [
          {
            personaId: 'p1',
            personaName: 'MarketplaceConsumer',
            landingPage: 1,
          },
          { personaId: 'other', personaName: 'other' },
        ],
      },
    } as unknown as Document;

    expect(copyLayoutData(document, SOURCE, TARGET)).toEqual({
      pages: [{ pageType: 'Domain' }],
      personaPreferences: [
        { personaId: 'p2', personaName: 'Copy', landingPage: 1 },
      ],
    });
    expect(copyLayoutData({ data: {} } as Document, SOURCE, TARGET)).toEqual({
      personaPreferences: [],
    });
  });

  it('matches people added directly or through a team', () => {
    expect(getMembersQueryFilter([ALICE], [SALES])).toEqual({
      query: {
        bool: {
          should: [
            { terms: { _id: ['u1'] } },
            { terms: { 'teams.id': ['t1'] } },
          ],
          minimum_should_match: 1,
        },
      },
    });
    expect(getMembersQueryFilter([], [])).toBeUndefined();
  });

  it('tells how someone got the persona', () => {
    const user = { id: 'u1', teams: [SALES] } as User;

    expect(getMemberSource(user, [ALICE], [SALES])).toEqual({
      isDirect: true,
      teams: [SALES],
    });
    expect(getMemberSource({ id: 'u2' } as User, [ALICE], [SALES])).toEqual({
      isDirect: false,
      teams: [],
    });
  });

  it('splits picked members into users and teams', () => {
    expect(splitMembers([ALICE, SALES])).toEqual({
      users: [ALICE],
      teams: [SALES],
    });
  });
});
