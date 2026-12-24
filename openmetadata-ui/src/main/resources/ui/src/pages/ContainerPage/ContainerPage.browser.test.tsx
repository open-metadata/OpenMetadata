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
/**
 * The container page: the tab counts, the Containers tab's paging, search and
 * Deleted toggle, nested columns, the column link, and the ancestor
 * breadcrumb of a deeply nested container. Replaces the browser half of
 * Features/Container.spec.ts; which children the server returns for a search
 * or a toggle is pinned by ContainerResourceIT.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Container } from '../../generated/entity/data/container';
import { Column, DataType } from '../../generated/entity/data/table';
import { queryClient } from '../../queryClient';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
  toggleTag,
} from '../../test/browser/entity-matrix/entityMatrix';
import {
  makeContainer,
  UNTOUCHED,
} from '../../test/browser/fixtures/dataAssets';
import { many, uid } from '../../test/browser/fixtures/entities';
import { EntityServer } from '../../test/browser/fixtures/entityPage';
import { DATA_CONSUMER } from '../../test/browser/fixtures/personas';
import { pageOf } from '../../test/browser/fixtures/table';
import { PERSONAL_DATA_PERSONAL } from '../../test/browser/fixtures/tags';
import { worker } from '../../test/browser/msw';
import { suiteTimeout } from '../../test/browser/timeouts';

const SERVICE = makeContainer().service;
const SERVICE_NAME = SERVICE.name ?? '';

/** A container `names` deep under the storage service. */
const containerAt = (
  n: number,
  names: string[],
  extra: Partial<Container> = {}
): Container => ({
  ...UNTOUCHED,
  id: uid('7c2e3f90', 900 + n),
  name: names[names.length - 1],
  fullyQualifiedName: [SERVICE_NAME, ...names].join('.'),
  service: SERVICE,
  ...extra,
});

const asRef = (container: Container) => ({
  id: container.id,
  type: 'container',
  name: container.name,
  fullyQualifiedName: container.fullyQualifiedName,
});

interface ContainerTree {
  /** Every container the server holds, besides the one the page opens. */
  containers?: Container[];
  /** The direct children of each container, deleted ones included. */
  children?: Record<string, Container[]>;
}

/**
 * Serves containers as ContainerResource does: by name (404 for a name that
 * is not a container, such as a column), the ancestor chain, and the direct
 * children filtered by `include` and `q`. Records each children request.
 */
const serveContainers = (
  server: EntityServer<EntityLike>,
  { containers = [], children = {} }: ContainerTree
) => {
  const childRequests: URL[] = [];
  const byFqn = (fqn: string) => {
    const opened = server.current() as Container;

    return opened.fullyQualifiedName === fqn
      ? opened
      : containers.find((c) => c.fullyQualifiedName === fqn);
  };

  worker.use(
    http.get('/api/v1/containers/name/:fqn', ({ params }) => {
      const found = byFqn(String(params.fqn));

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/containers/name/:fqn/ancestors', ({ params }) => {
      const fqn = String(params.fqn);

      return HttpResponse.json(
        containers
          .filter((c) => fqn.startsWith(`${c.fullyQualifiedName}.`))
          .sort(
            (a, b) =>
              (a.fullyQualifiedName ?? '').length -
              (b.fullyQualifiedName ?? '').length
          )
          .map(asRef)
      );
    }),
    http.get('/api/v1/containers/name/:fqn/children', ({ params, request }) => {
      const url = new URL(request.url);
      childRequests.push(url);
      const query = url.searchParams;
      const deleted = query.get('include') === 'deleted';
      const q = (query.get('q') ?? '').toLowerCase();
      const listed = (children[String(params.fqn)] ?? []).filter(
        (c) =>
          Boolean(c.deleted) === deleted && c.name.toLowerCase().includes(q)
      );

      return HttpResponse.json(
        pageOf(listed, {
          offset: Number(query.get('offset') ?? 0),
          limit: Number(query.get('limit') ?? 10),
        })
      );
    })
  );

  return childRequests;
};

/** Opens `/container/<fqn of opened>` as a data consumer. */
const openContainer = async (opened: Container, tree: ContainerTree = {}) => {
  const base = entityConfig('Container');
  let childRequests: URL[] = [];
  const config = {
    ...base,
    url: `/container/${encodeURIComponent(opened.fullyQualifiedName ?? '')}`,
    make: () => opened as EntityLike,
    serveExtras: (server: EntityServer<EntityLike>) => {
      childRequests = serveContainers(server, tree);
    },
  };
  const entityPage = await mountEntityPage(config, DATA_CONSUMER);

  return { ...entityPage, config, childRequests: () => childRequests };
};

const row = (key: string) => page.getByCSS(`[data-row-key="${key}"]`);
const childTable = () => page.getByTestId('container-list-table');
const childRow = (child: Container) =>
  childTable().getByRole('link', { name: child.name, exact: true });
const breadcrumb = () => page.getByTestId('breadcrumb');
const headerName = () => page.getByTestId('entity-header-name');

const column = (
  parentFqn: string,
  name: string,
  extra: Partial<Column> = {}
): Column => ({
  name,
  fullyQualifiedName: `${parentFqn}.${name}`,
  dataType: DataType.Varchar,
  dataTypeDisplay: 'varchar',
  description: `The ${name} column.`,
  tags: [],
  ...extra,
});

beforeEach(() => {
  queryClient.clear();
});

describe('Container page', suiteTimeout(120_000), () => {
  test('the Schema and Containers tabs show how many columns and children it has', async () => {
    const parent = containerAt(1, ['pw_counted']);
    const fqn = parent.fullyQualifiedName ?? '';
    parent.dataModel = {
      columns: many(3, (i) => column(fqn, `col_${i}`)),
    };
    const { childRequests } = await openContainer(parent, {
      children: {
        [fqn]: many(20, (i) => containerAt(100 + i, ['pw_counted', `c${i}`])),
      },
    });

    await expect
      .element(page.getByTestId('schema').getByTestId('count'))
      .toHaveTextContent('3');
    await expect
      .element(page.getByTestId('children').getByTestId('count'))
      .toHaveTextContent('20');
    // The count comes from a total-only request, before the tab is opened.
    expect(childRequests().map((url) => url.searchParams.get('limit'))).toEqual(
      ['0']
    );
  });

  test('the Containers tab pages its children and changes page size', async () => {
    const parent = containerAt(2, ['pw_paged']);
    const fqn = parent.fullyQualifiedName ?? '';
    const children = many(20, (i) =>
      containerAt(200 + i, ['pw_paged', `child_${String(i).padStart(2, '0')}`])
    );
    const { childRequests } = await openContainer(parent, {
      children: { [fqn]: children },
    });
    const indicator = page.getByTestId('page-indicator');
    const dropdown = page.getByTestId('page-size-selection-dropdown');
    const lastRequest = () => {
      const params = childRequests().at(-1)?.searchParams;

      return `limit=${params?.get('limit')}&offset=${params?.get('offset')}`;
    };

    await expect.element(childRow(children[0])).toBeVisible();
    await expect.element(indicator).toHaveTextContent('Page 1 of 2');
    await expect.element(page.getByTestId('previous')).toBeDisabled();

    await userEvent.click(page.getByTestId('next'));

    await expect.poll(lastRequest).toBe('limit=15&offset=15');
    await expect.element(childRow(children[15])).toBeVisible();
    await expect.element(indicator).toHaveTextContent('Page 2 of 2');
    await expect.element(page.getByTestId('next')).toBeDisabled();

    await userEvent.click(dropdown);
    await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

    await expect.poll(lastRequest).toBe('limit=25&offset=0');
    await expect.element(childRow(children[19])).toBeVisible();
    await expect.element(indicator).toHaveTextContent('Page 1 of 1');
    await expect.element(page.getByTestId('next')).toBeDisabled();
    await expect.element(page.getByTestId('previous')).toBeDisabled();

    await userEvent.click(dropdown);
    await userEvent.click(page.getByRole('menuitem', { name: '15 / Page' }));

    await expect.poll(lastRequest).toBe('limit=15&offset=0');
    await expect.element(indicator).toHaveTextContent('Page 1 of 2');
    await expect.element(page.getByTestId('previous')).toBeDisabled();
  });

  describe('Containers tab search and Deleted toggle', () => {
    const parent = containerAt(3, ['pw_search_parent']);
    const fqn = parent.fullyQualifiedName ?? '';
    const child = (n: number, name: string, deleted = false) =>
      containerAt(300 + n, ['pw_search_parent', name], { deleted });
    const alice = child(1, 'pw_search_alice');
    const bob = child(2, 'pw_search_bob');
    const carol = child(3, 'pw_search_carol');
    const gone = child(4, 'pw_search_deleted', true);
    const tree = { children: { [fqn]: [alice, bob, carol, gone] } };
    const search = () => page.getByPlaceholder('Search for Containers');
    const listRequest = (requests: URL[]) =>
      requests.filter((url) => url.searchParams.get('limit') !== '0').at(-1);
    const sent = (requests: URL[], name: string) =>
      listRequest(requests)?.searchParams.get(name) ?? null;
    // Path and include of the latest list request, read together so an
    // earlier page's request cannot pass for this one's.
    const listed = (requests: URL[]) =>
      `${listRequest(requests)?.pathname}|${sent(requests, 'include')}`;

    test('a search lists the matching children of this container only, and clearing it lists them all again', async () => {
      const { childRequests } = await openContainer(parent, tree);

      await expect.element(childRow(alice)).toBeVisible();
      await expect.element(childRow(bob)).toBeVisible();
      await expect.element(childRow(carol)).toBeVisible();
      await expect.element(childRow(gone)).not.toBeInTheDocument();

      await userEvent.fill(search(), 'alice');

      await expect.poll(() => sent(childRequests(), 'q')).toBe('alice');
      expect(listRequest(childRequests())?.pathname).toBe(
        `/api/v1/containers/name/${fqn}/children`
      );
      await expect.element(childRow(bob)).not.toBeInTheDocument();
      await expect.element(childRow(alice)).toBeVisible();
      await expect.element(childRow(carol)).not.toBeInTheDocument();

      await userEvent.fill(search(), 'zzzdoesnotmatch');

      await expect
        .poll(() => sent(childRequests(), 'q'))
        .toBe('zzzdoesnotmatch');
      await expect.element(childRow(alice)).not.toBeInTheDocument();
      await expect
        .element(childTable().getByText('No matching results'))
        .toBeVisible();

      await userEvent.clear(search());

      await expect.poll(() => sent(childRequests(), 'q')).toBeNull();
      await expect.element(childRow(alice)).toBeVisible();
      await expect.element(childRow(bob)).toBeVisible();
      await expect.element(childRow(carol)).toBeVisible();
    });

    test('the Deleted toggle swaps the live children for the deleted ones and back', async () => {
      const { childRequests } = await openContainer(parent, tree);

      await expect.element(childRow(alice)).toBeVisible();
      expect(sent(childRequests(), 'include')).toBe('non-deleted');

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.poll(() => sent(childRequests(), 'include')).toBe('deleted');
      await expect.element(childRow(gone)).toBeVisible();
      await expect.element(childRow(alice)).not.toBeInTheDocument();
      await expect.element(childRow(bob)).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect
        .poll(() => sent(childRequests(), 'include'))
        .toBe('non-deleted');
      await expect.element(childRow(alice)).toBeVisible();
      await expect.element(childRow(gone)).not.toBeInTheDocument();
    });

    test('turning on Deleted during a search keeps the search, so a deleted child can be found by name', async () => {
      const { childRequests } = await openContainer(parent, tree);

      await expect.element(childRow(alice)).toBeVisible();

      await userEvent.fill(search(), 'deleted');

      await expect.poll(() => sent(childRequests(), 'q')).toBe('deleted');
      expect(sent(childRequests(), 'include')).toBe('non-deleted');
      await expect.element(childRow(alice)).not.toBeInTheDocument();
      await expect.element(childRow(gone)).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.poll(() => sent(childRequests(), 'include')).toBe('deleted');
      expect(sent(childRequests(), 'q')).toBe('deleted');
      await expect.element(childRow(gone)).toBeVisible();
      await expect.element(search()).toHaveValue('deleted');
    });

    test('the Deleted toggle lists the deleted children of the container on screen, at each level', async () => {
      const grandparent = containerAt(10, ['pw_scope_top']);
      const middle = containerAt(11, ['pw_scope_top', 'pw_scope_middle']);
      const leaf = containerAt(
        12,
        ['pw_scope_top', 'pw_scope_middle', 'pw_scope_leaf'],
        { deleted: true }
      );
      const scoped = {
        containers: [grandparent, middle],
        children: {
          [grandparent.fullyQualifiedName ?? '']: [middle],
          [middle.fullyQualifiedName ?? '']: [leaf],
        },
      };
      const entityPage = await openContainer(grandparent, scoped);

      await expect.element(childRow(middle)).toBeVisible();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect
        .poll(() => listed(entityPage.childRequests()))
        .toBe(
          `/api/v1/containers/name/${grandparent.fullyQualifiedName}/children|deleted`
        );
      await expect.element(childRow(middle)).not.toBeInTheDocument();
      await expect.element(childRow(leaf)).not.toBeInTheDocument();

      entityPage.config.url = `/container/${middle.fullyQualifiedName}`;
      await entityPage.reload();

      await expect.element(headerName()).toHaveTextContent(middle.name);
      // The live children have loaded, so the leaf's absence means something.
      await expect
        .poll(() => listed(entityPage.childRequests()))
        .toBe(
          `/api/v1/containers/name/${middle.fullyQualifiedName}/children|non-deleted`
        );
      await expect.element(childRow(leaf)).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('show-deleted'));

      await expect
        .poll(() => listed(entityPage.childRequests()))
        .toBe(
          `/api/v1/containers/name/${middle.fullyQualifiedName}/children|deleted`
        );
      await expect.element(childRow(leaf)).toBeVisible();
    });
  });

  describe('the data model', () => {
    const container = containerAt(20, ['pw_modelled']);
    const fqn = container.fullyQualifiedName ?? '';
    const struct = column(fqn, 'struct_col', {
      dataType: DataType.Struct,
      dataTypeDisplay: 'struct',
      children: [
        // The server sends an empty children array on a leaf field.
        column(`${fqn}.struct_col`, 'nested_field', { children: [] }),
      ],
    });
    const nested = struct.children?.[0] as Column;
    const nestedFqn = nested.fullyQualifiedName ?? '';
    const flat = column(fqn, 'flat_col');
    const flatFqn = flat.fullyQualifiedName ?? '';
    container.dataModel = { columns: [struct, flat] };
    const detailPanel = () => page.getByCSS('.column-detail-panel');

    test('tagging a nested field does not give it an expand toggle', async () => {
      const { server } = await openContainer(container);
      const tag = PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '';

      await expect.element(row(nestedFqn)).not.toBeInTheDocument();
      await expect
        .element(row(flatFqn).getByTestId('expand-icon'))
        .not.toBeInTheDocument();

      await userEvent.click(
        row(struct.fullyQualifiedName ?? '').getByTestId('expand-icon')
      );

      await expect.element(row(nestedFqn)).toBeVisible();
      await expect
        .element(row(nestedFqn).getByTestId('expand-icon'))
        .not.toBeInTheDocument();

      await toggleTag(row(nestedFqn), tag, true);

      await expect
        .element(row(nestedFqn).getByTestId(`tag-${tag}`))
        .toBeVisible();
      await expect
        .poll(
          () =>
            (server.current() as Container).dataModel?.columns?.[0]
              .children?.[0].tags
        )
        .toEqual([expect.objectContaining({ tagFQN: tag })]);
      await expect
        .element(row(nestedFqn).getByTestId('expand-icon'))
        .not.toBeInTheDocument();
    });

    test('a copied column link opens that column in the detail panel, and closing it keeps the container URL', async () => {
      const copy = vi
        .spyOn(navigator.clipboard, 'writeText')
        .mockResolvedValue(undefined);
      onTestFinished(() => copy.mockRestore());
      const entityPage = await openContainer(container);

      await userEvent.hover(row(flatFqn));
      await userEvent.click(
        row(flatFqn).getByTestId('copy-column-link-button')
      );

      await expect.poll(() => copy.mock.calls.length).toBe(1);
      await expect.element(detailPanel()).not.toBeInTheDocument();

      const copied = new URL(String(copy.mock.calls[0][0]));

      expect(copied.protocol).toMatch(/^https?:$/);
      expect(copied.pathname).toBe(`/container/${flatFqn}`);

      // Opened in a fresh page load, as pasting it in the address bar would.
      entityPage.config.url = copied.pathname;
      await entityPage.reload();

      await expect.element(detailPanel()).toHaveTextContent(flat.name);
      await expect.element(headerName()).toHaveTextContent(container.name);

      await userEvent.click(detailPanel().getByTestId('close-button'));

      await expect.element(detailPanel()).not.toBeInTheDocument();
      await expect.poll(() => location.pathname).toBe(`/container/${fqn}`);
    });
  });

  describe('a container four levels deep', () => {
    const names = many(4, (i) => `pw_level_${i}`);
    const [l1, l2, l3, l4] = names.map((_, i) =>
      containerAt(40 + i, names.slice(0, i + 1))
    );
    const tree = { containers: [l1, l2, l3, l4] };
    const serviceCrumb = () =>
      breadcrumb().getByRole('link', { name: SERVICE_NAME });
    const crumbLink = (c: Container) =>
      breadcrumb().getByRole('link', { name: c.name, exact: true });

    test('loads by its five-part FQN, and its breadcrumb walks back up level by level', async () => {
      await openContainer(l4, tree);

      await expect.element(headerName()).toHaveTextContent(l4.name);
      await expect.element(serviceCrumb()).toBeVisible();
      await expect.element(crumbLink(l1)).toBeVisible();
      await expect.element(crumbLink(l2)).toBeVisible();
      await expect.element(crumbLink(l3)).toBeVisible();

      await userEvent.click(crumbLink(l3));

      await expect
        .poll(() => location.pathname)
        .toBe(`/container/${l3.fullyQualifiedName}`);
      await expect.element(headerName()).toHaveTextContent(l3.name);
      await expect.element(serviceCrumb()).toBeVisible();
      await expect.element(crumbLink(l1)).toBeVisible();
      await expect.element(crumbLink(l2)).toBeVisible();
      await expect.element(breadcrumb()).not.toHaveTextContent(l4.name);

      await userEvent.click(crumbLink(l2));

      await expect
        .poll(() => location.pathname)
        .toBe(`/container/${l2.fullyQualifiedName}`);
      await expect.element(headerName()).toHaveTextContent(l2.name);
      await expect.element(serviceCrumb()).toBeVisible();
      await expect.element(crumbLink(l1)).toBeVisible();
      await expect.element(breadcrumb()).not.toHaveTextContent(l3.name);
      await expect.element(breadcrumb()).not.toHaveTextContent(l4.name);
    });
  });
});
