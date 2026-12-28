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
import { DataContract } from '../../generated/entity/data/dataContract';
import { Column, DataType } from '../../generated/entity/data/table';
import {
  diffContractList,
  diffNestedContractList,
  getContractSchemaDiffRows,
  getContractTermsOfUse,
  getContractVersionPair,
  getContractYamlDiff,
  isValidationOnlyChange,
  keyContractItems,
  parseContractVersions,
  splitContractClassification,
  splitTaggedSentence,
} from './DataContractVersionUtils';

const contract = (version: number, previousVersion?: number): DataContract =>
  ({
    id: 'id',
    name: 'contract',
    version,
    entity: { id: 'e', type: 'table' },
    changeDescription:
      previousVersion === undefined
        ? undefined
        : {
            fieldsAdded: [],
            fieldsUpdated: [],
            fieldsDeleted: [],
            previousVersion,
          },
  } as DataContract);

const byKey = (item: string) => item;

describe('DataContractVersionUtils', () => {
  describe('parseContractVersions', () => {
    it('parses each version and drops the ones that are not JSON objects', () => {
      const versions = parseContractVersions({
        entityType: 'dataContract',
        versions: [JSON.stringify(contract(0.2)), 'not json', '[]'],
      });

      expect(versions.map((v) => v.version)).toEqual([0.2]);
    });

    it('returns no versions for a missing history', () => {
      expect(parseContractVersions(undefined)).toEqual([]);
    });
  });

  describe('getContractVersionPair', () => {
    const versions = [contract(0.3, 0.2), contract(0.2, 0.1), contract(0.1)];

    it('pairs a version with the one its change description names', () => {
      const { current, previous } = getContractVersionPair(versions, '0.2');

      expect(current?.version).toBe(0.2);
      expect(previous?.version).toBe(0.1);
    });

    it('has no previous version for the first one', () => {
      const { current, previous } = getContractVersionPair(versions, '0.1');

      expect(current?.version).toBe(0.1);
      expect(previous).toBeUndefined();
    });

    it('has neither for a version the history does not hold', () => {
      expect(getContractVersionPair(versions, '9.9')).toEqual({
        current: undefined,
        previous: undefined,
      });
    });

    it('falls back to the next older entry when the named version is missing', () => {
      const { previous } = getContractVersionPair(
        [contract(0.3, 0.25), contract(0.2, 0.1)],
        '0.3'
      );

      expect(previous?.version).toBe(0.2);
    });
  });

  describe('isValidationOnlyChange', () => {
    it('is true when only the validation result fields changed', () => {
      expect(
        isValidationOnlyChange({
          fieldsAdded: [{ name: 'testSuite' }],
          fieldsUpdated: [{ name: 'latestResult' }],
          fieldsDeleted: [],
        })
      ).toBe(true);
    });

    it('is false when a contract field changed too', () => {
      expect(
        isValidationOnlyChange({
          fieldsUpdated: [{ name: 'latestResult' }, { name: 'sla' }],
        })
      ).toBe(false);
    });

    it('is false when nothing changed', () => {
      expect(isValidationOnlyChange({ fieldsUpdated: [] })).toBe(false);
      expect(isValidationOnlyChange(undefined)).toBe(false);
    });
  });

  describe('diffContractList', () => {
    it('marks added and unchanged items and puts removed ones back in place', () => {
      expect(
        diffContractList(['a', 'b', 'c'], ['a', 'c', 'd'], byKey).map(
          ({ item, status }) => `${status}:${item}`
        )
      ).toEqual(['unchanged:a', 'removed:b', 'unchanged:c', 'added:d']);
    });

    it('puts an item removed from the head of the list first', () => {
      expect(
        diffContractList(['x', 'a'], ['a'], byKey).map(
          ({ item, status }) => `${status}:${item}`
        )
      ).toEqual(['removed:x', 'unchanged:a']);
    });

    it('keeps the previous item beside the current one', () => {
      const [entry] = diffContractList(
        [{ name: 'a', value: 1 }],
        [{ name: 'a', value: 2 }],
        (item) => item.name
      );

      expect(entry.previous?.value).toBe(1);
      expect(entry.item.value).toBe(2);
    });
  });

  describe('diffNestedContractList', () => {
    it('gives every item of an added parent the added status', () => {
      expect(
        diffNestedContractList(['a', 'b'], undefined, 'added', byKey).map(
          ({ status }) => status
        )
      ).toEqual(['added', 'added']);
    });

    it('gives every item of a removed parent the removed status', () => {
      expect(
        diffNestedContractList(['a'], undefined, 'removed', byKey).map(
          ({ status }) => status
        )
      ).toEqual(['removed']);
    });

    it('diffs an unchanged parent against its previous list', () => {
      expect(
        diffNestedContractList(['a', 'c'], ['a', 'b'], 'unchanged', byKey).map(
          ({ item, status }) => `${status}:${item}`
        )
      ).toEqual(['unchanged:a', 'removed:b', 'added:c']);
    });

    it('marks nothing outside a version comparison', () => {
      expect(
        diffNestedContractList(['a'], undefined, 'unchanged', byKey).map(
          ({ status }) => status
        )
      ).toEqual(['unchanged']);
    });
  });

  describe('getContractSchemaDiffRows', () => {
    const column = (name: string): Column => ({
      name,
      dataType: DataType.Varchar,
    });

    it('returns the schema as is outside a version comparison', () => {
      const schema = [column('a')];

      expect(getContractSchemaDiffRows(schema)).toBe(schema);
    });

    it('marks each row against the previous schema', () => {
      const rows = getContractSchemaDiffRows(
        [column('a'), column('c')],
        [column('a'), column('b')]
      );

      expect(rows.map((row) => `${row.diffStatus}:${row.name}`)).toEqual([
        'unchanged:a',
        'removed:b',
        'added:c',
      ]);
      expect(rows[0].previousColumn?.name).toBe('a');
    });
  });

  describe('splitContractClassification', () => {
    it('splits on commas and trims each value', () => {
      expect(splitContractClassification('Confidential, PII,')).toEqual([
        'Confidential',
        'PII',
      ]);
      expect(splitContractClassification(undefined)).toEqual([]);
    });
  });

  describe('getContractTermsOfUse', () => {
    it('reads the entity object and the create payload string', () => {
      expect(
        getContractTermsOfUse({
          termsOfUse: { content: 'Terms', inherited: true },
        } as DataContract)
      ).toEqual({ content: 'Terms', inherited: true });
      expect(
        getContractTermsOfUse({
          termsOfUse: 'Plain' as unknown,
        } as DataContract)
      ).toEqual({ content: 'Plain' });
      expect(getContractTermsOfUse(undefined)).toEqual({
        content: '',
        inherited: undefined,
      });
    });
  });

  describe('getContractYamlDiff', () => {
    it('groups a replaced block of keys into one hunk per key', () => {
      const diff = getContractYamlDiff(
        'name: c\ndescription: old\ntermsOfUse: old terms\nsla: {}\n',
        'name: c\ndescription: new\ntermsOfUse: new terms\nsla: {}\n'
      );

      expect(diff.added).toBe(2);
      expect(diff.removed).toBe(2);
      expect(diff.hunks.map((hunk) => hunk.key)).toEqual([
        'description',
        'termsOfUse',
      ]);
      expect(diff.hunks[0].lines).toEqual([
        { type: 'removed', text: 'description: old', oldLineNumber: 2 },
        { type: 'added', text: 'description: new', newLineNumber: 2 },
      ]);
    });

    it('names the schema columns a hunk changes', () => {
      const previous = [
        'schema:',
        '  - name: country',
        '    constraint: NULL',
        '  - name: product',
        '    constraint: NULL',
        '',
      ].join('\n');
      const current = [
        'schema:',
        '  - name: product',
        '    constraint: NOT_NULL',
        '',
      ].join('\n');

      const [hunk] = getContractYamlDiff(previous, current).hunks;

      expect(hunk.key).toBe('schema');
      expect(hunk.columns).toEqual(['country', 'product']);
    });

    it('starts a new hunk for changes far apart under the same key', () => {
      const lines = Array.from({ length: 20 }, (_, i) => `  - item${i}`);
      const previous = ['list:', ...lines, ''].join('\n');
      const current = [
        'list:',
        '  - changed0',
        ...lines.slice(1, 19),
        '  - changed19',
        '',
      ].join('\n');

      expect(getContractYamlDiff(previous, current).hunks).toHaveLength(2);
    });

    it('has no hunks when the documents are the same', () => {
      expect(getContractYamlDiff('a: 1\n', 'a: 1\n')).toEqual({
        hunks: [],
        added: 0,
        removed: 0,
      });
    });
  });

  describe('keyContractItems', () => {
    const getName = (item: { name?: string }) => item.name;

    it('keys items by name, and untitled items by position', () => {
      expect(
        keyContractItems([{ name: 'a' }, {}, { name: 'b' }], getName)?.map(
          ({ key }) => key
        )
      ).toEqual(['a', '#1', 'b']);
    });

    it('numbers repeated names in order, so each key stays unique', () => {
      expect(
        keyContractItems(
          [{ name: 'a' }, { name: 'b' }, { name: 'a' }, { name: 'a' }],
          getName
        )?.map(({ key }) => key)
      ).toEqual(['a', 'b', 'a#1', 'a#2']);
    });

    it('skips a generated key that another item already uses as its name', () => {
      expect(
        keyContractItems(
          [{ name: 'a' }, { name: 'a' }, { name: 'a#1' }, {}, { name: '#3' }],
          getName
        )?.map(({ key }) => key)
      ).toEqual(['a', 'a#1', 'a#1#1', '#3', '#3#1']);
    });

    it('returns undefined for a missing list', () => {
      expect(keyContractItems(undefined, getName)).toBeUndefined();
    });
  });

  describe('splitTaggedSentence', () => {
    it('splits a sentence into plain and emphasised parts', () => {
      expect(
        splitTaggedSentence('<0>Latency</0>: under <0>2 hour</0>')
      ).toEqual([
        { text: 'Latency', bold: true, start: 0 },
        { text: ': under ', bold: false, start: 14 },
        { text: '2 hour', bold: true, start: 22 },
      ]);
    });

    it('keeps text before the first tag and after the last one', () => {
      expect(splitTaggedSentence('Due by <0>08:00</0> each day')).toEqual([
        { text: 'Due by ', bold: false, start: 0 },
        { text: '08:00', bold: true, start: 7 },
        { text: ' each day', bold: false, start: 19 },
      ]);
    });

    it('returns an untagged sentence as one plain part', () => {
      expect(splitTaggedSentence('No emphasis')).toEqual([
        { text: 'No emphasis', bold: false, start: 0 },
      ]);
    });
  });
});
