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
import test, { APIRequestContext, expect, Page } from '@playwright/test';
import { migratedTo } from '../../../constant/migration';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import {
  createNewPage,
  disableEtagConditionalReads,
} from '../../../utils/common';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  excludeGlossaryFromApprovalWorkflow,
  includeGlossaryInApprovalWorkflow,
} from '../../../utils/glossary';
import { waitForResponseWithStatus } from '../../../utils/waitHelpers';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

/**
 * Test suite for glossary status filter functionality with nested/hierarchical terms.
 *
 * Tests cover:
 * - Status filtering with parent-child relationships
 * - Multi-level hierarchy (3+ levels) filtering
 * - Multiple children with different statuses
 * - Search + status filter combinations
 * - Expand/collapse behavior with filters
 * - Edge cases including deep nesting (5 levels)
 *
 * Key behavior: Status filter applies to flat search results only.
 * When expanding a parent that matches the filter, ALL children are shown
 * regardless of their status.
 */
test.describe('Glossary Status Filter - Nested Terms', () => {
  // Run tests serially to share glossary state from beforeAll
  test.describe.configure({ mode: 'serial' });

  const glossary = new Glossary();

  // Basic hierarchy: Parent (Approved) -> Child (Draft)
  let basicParent: GlossaryTerm;
  let basicChild: GlossaryTerm;

  // Multi-level hierarchy: Grandparent (Approved) -> Parent (Draft) -> Child (In Review)
  let multiGrandparent: GlossaryTerm;
  let multiParent: GlossaryTerm;
  let multiChild: GlossaryTerm;

  // Multi-children: Parent (Approved) -> [Child1 (Approved), Child2 (Draft), Child3 (In Review), Child4 (Rejected)]
  let multiChildrenParent: GlossaryTerm;
  const multiChildren: GlossaryTerm[] = [];

  // Deep hierarchy: 5 levels with different statuses
  const deepTerms: GlossaryTerm[] = [];

  // Expand-all mixed-status hierarchy:
  // ApprovedParent (Approved) -> [ApprovedChild1, ApprovedChild2, MixedStatusChild (Draft)]
  // DraftParent (Draft) -> DraftChild (Draft)
  let approvedParent: GlossaryTerm;
  let approvedChild1: GlossaryTerm;
  let approvedChild2: GlossaryTerm;
  let mixedStatusChild: GlossaryTerm;
  let draftParent: GlossaryTerm;
  let draftChild: GlossaryTerm;

  // Helper to set term status via PATCH API
  const setTermStatus = async (
    apiContext: APIRequestContext,
    term: GlossaryTerm,
    status: string
  ) => {
    const response = await apiContext.patch(
      `/api/v1/glossaryTerms/${term.responseData.id}`,
      {
        data: [
          {
            op: 'replace',
            path: '/entityStatus',
            value: status,
          },
        ],
        headers: {
          'Content-Type': 'application/json-patch+json',
        },
      }
    );

    expect(response.ok(), await response.text()).toBe(true);
  };

  // Helper to apply status filter
  const applyStatusFilter = async (page: Page, statuses: string[]) => {
    const statusDropdown = page.getByTestId('glossary-status-dropdown');
    await statusDropdown.click();
    await page.getByTestId('glossary-status-option-all').waitFor();

    // Click "All" twice to ensure we start from a clean state (nothing selected)
    // First click toggles the current state, second click ensures "All" is unchecked
    const allCheckbox = page.getByTestId('glossary-status-option-all');
    await allCheckbox.click();
    await allCheckbox.click();

    // Select specific statuses
    for (const status of statuses) {
      const checkbox = page.getByTestId(`glossary-status-option-${status}`);
      await checkbox.click();
    }

    // Wait for API response after clicking Save
    await Promise.all([
      waitForResponseWithStatus(
        page,
        (response) =>
          response.request().method() === 'GET' &&
          response.url().includes('/api/v1/glossaryTerms'),
        200
      ),
      page.getByTestId('glossary-status-save-btn').click(),
    ]);

    // Wait for table loader to disappear
    await waitForAllLoadersToDisappear(
      page.locator('[data-testid="glossary-terms-scroll-container"]')
    );
  };

  // Helper to reset filter to "All"
  const resetStatusFilter = async (page: Page) => {
    const statusDropdown = page.getByTestId('glossary-status-dropdown');
    await statusDropdown.click();
    await page.getByTestId('glossary-status-option-all').waitFor();

    // Click "All" twice to clear, then once more to select all
    // This ensures "All" ends up checked regardless of initial state
    const allCheckbox = page.getByTestId('glossary-status-option-all');
    await allCheckbox.click();
    await allCheckbox.click();
    await allCheckbox.click();

    await Promise.all([
      waitForResponseWithStatus(
        page,
        (response) =>
          response.request().method() === 'GET' &&
          response.url().includes('/api/v1/glossaryTerms'),
        200
      ),
      page.getByTestId('glossary-status-save-btn').click(),
    ]);

    await waitForAllLoadersToDisappear(
      page.locator('[data-testid="glossary-terms-scroll-container"]')
    );
  };

  // Helper to expand a specific term in the table
  const expandTerm = async (page: Page, termName: string) => {
    const termRow = page.locator(`[data-row-key*="${termName}"]`).first();
    await expect(termRow).toBeVisible();

    const chevron = termRow.locator('[data-testid="expand-icon"]');
    const expandedChevron = termRow.locator(
      '[data-testid="expand-icon"][aria-expanded="true"]'
    );

    // A listing response landing after the click re-collapses every row.
    await expect(async () => {
      // The chevron is swapped for a spinner while the children load.
      if ((await chevron.count()) > 0) {
        const isExpanded =
          (await chevron.getAttribute('aria-expanded')) === 'true';

        if (!isExpanded) {
          await chevron.click({ timeout: 5000 });
        }
      }

      await expect(expandedChevron).toHaveCount(1, { timeout: 5000 });
    }).toPass({ timeout: 30000 });
  };

  // Helper to click the expand-all button and wait for terms to load
  const clickExpandAll = async (page: Page) => {
    const expandButton = page.getByTestId('expand-collapse-all-button');
    await expect(expandButton).toBeEnabled();

    const termRes = waitForResponseWithStatus(
      page,
      (response) => response.url().includes('/api/v1/glossaryTerms'),
      200
    );
    await expandButton.click();
    await termRes;

    await waitForAllLoadersToDisappear(page);
  };

  // Helper to verify term is visible in table
  const verifyTermVisible = async (page: Page, displayName: string) => {
    const term = page.getByTestId(displayName);
    await expect(term).toBeVisible();
  };

  // Helper to verify term is NOT visible in table
  const verifyTermNotVisible = async (page: Page, displayName: string) => {
    const term = page.getByTestId(displayName);
    await expect(term).not.toBeVisible();
  };

  // Helper to perform search
  const performSearch = async (page: Page, query: string) => {
    const searchInput = page.getByPlaceholder(/search.*term/i);
    await searchInput.fill(query);

    await waitForAllLoadersToDisappear(
      page.locator('[data-testid="glossary-terms-scroll-container"]')
    );
    await page
      .locator('tbody > tr:not([aria-hidden="true"])')
      .first()
      .waitFor({ state: 'visible' })
      .catch(() => {});
  };

  // Helper to clear search
  const clearSearch = async (page: Page) => {
    const searchInput = page.getByPlaceholder(/search.*term/i);
    await searchInput.clear();

    await waitForAllLoadersToDisappear(
      page.locator('[data-testid="glossary-terms-scroll-container"]')
    );
    await page
      .locator('tbody > tr:not([aria-hidden="true"])')
      .first()
      .waitFor({ state: 'visible' })
      .catch(() => {});
  };

  // Helper to get row count
  const getRowCount = async (page: Page) => {
    const rows = page.locator('tbody > tr:not([aria-hidden="true"])');

    return rows.count();
  };

  test.beforeAll(async ({ browser }) => {
    multiChildren.length = 0;
    deepTerms.length = 0;
    const { apiContext, afterAction } = await createNewPage(browser);

    await glossary.create(apiContext);
    // GlossaryTermApprovalWorkflow owns term stages, so this glossary stays excluded until
    // afterAll: a run its seeding events start late would otherwise approve the seeded terms.
    await excludeGlossaryFromApprovalWorkflow(apiContext, glossary);

    // Create basic hierarchy: Parent (Approved) -> Child (Draft)
    basicParent = new GlossaryTerm(glossary, undefined, 'BasicParent');
    await basicParent.create(apiContext);

    basicChild = new GlossaryTerm(glossary, undefined, 'BasicChild');
    basicChild.data.parent = basicParent.responseData.fullyQualifiedName;
    await basicChild.create(apiContext);
    await setTermStatus(apiContext, basicChild, 'Draft');

    // Create multi-level hierarchy: Grandparent (Approved) -> Parent (Draft) -> Child (In Review)
    multiGrandparent = new GlossaryTerm(
      glossary,
      undefined,
      'MultiGrandparent'
    );
    await multiGrandparent.create(apiContext);

    multiParent = new GlossaryTerm(glossary, undefined, 'MultiParent');
    multiParent.data.parent = multiGrandparent.responseData.fullyQualifiedName;
    await multiParent.create(apiContext);
    await setTermStatus(apiContext, multiParent, 'Draft');

    multiChild = new GlossaryTerm(glossary, undefined, 'MultiChild');
    multiChild.data.parent = multiParent.responseData.fullyQualifiedName;
    await multiChild.create(apiContext);
    await setTermStatus(apiContext, multiChild, 'In Review');

    // Create multi-children hierarchy: Parent (Approved) -> 4 children with different statuses
    multiChildrenParent = new GlossaryTerm(
      glossary,
      undefined,
      'MultiChildrenParent'
    );
    await multiChildrenParent.create(apiContext);

    const childStatuses = ['Approved', 'Draft', 'In Review', 'Rejected'];
    for (let i = 0; i < childStatuses.length; i++) {
      const child = new GlossaryTerm(glossary, undefined, `MultiChild${i + 1}`);
      child.data.parent = multiChildrenParent.responseData.fullyQualifiedName;
      await child.create(apiContext);
      if (childStatuses[i] !== 'Approved') {
        await setTermStatus(apiContext, child, childStatuses[i]);
      }
      multiChildren.push(child);
    }

    // Create deep hierarchy: 5 levels with different statuses
    const deepStatuses = [
      'Approved',
      'Draft',
      'In Review',
      'Rejected',
      'Deprecated',
    ];
    let parentFqn = '';
    for (let i = 0; i < 5; i++) {
      const term = new GlossaryTerm(glossary, undefined, `DeepLevel${i}`);
      if (parentFqn) {
        term.data.parent = parentFqn;
      }
      await term.create(apiContext);
      if (deepStatuses[i] !== 'Approved') {
        await setTermStatus(apiContext, term, deepStatuses[i]);
      }
      deepTerms.push(term);
      parentFqn = term.responseData.fullyQualifiedName;
    }

    // Create expand-all mixed-status hierarchy:
    // ApprovedParent (Approved) -> ApprovedChild1, ApprovedChild2, MixedStatusChild (Draft)
    approvedParent = new GlossaryTerm(glossary, undefined, 'ApprovedParent');
    await approvedParent.create(apiContext);

    approvedChild1 = new GlossaryTerm(glossary, undefined, 'ApprovedChild1');
    approvedChild1.data.parent = approvedParent.responseData.fullyQualifiedName;
    await approvedChild1.create(apiContext);

    approvedChild2 = new GlossaryTerm(glossary, undefined, 'ApprovedChild2');
    approvedChild2.data.parent = approvedParent.responseData.fullyQualifiedName;
    await approvedChild2.create(apiContext);

    mixedStatusChild = new GlossaryTerm(
      glossary,
      undefined,
      'MixedStatusChild'
    );
    mixedStatusChild.data.parent =
      approvedParent.responseData.fullyQualifiedName;
    await mixedStatusChild.create(apiContext);
    await setTermStatus(apiContext, mixedStatusChild, 'Draft');

    // DraftParent (Draft) -> DraftChild (Draft)
    draftParent = new GlossaryTerm(glossary, undefined, 'DraftParent');
    await draftParent.create(apiContext);
    await setTermStatus(apiContext, draftParent, 'Draft');

    draftChild = new GlossaryTerm(glossary, undefined, 'DraftChild');
    draftChild.data.parent = draftParent.responseData.fullyQualifiedName;
    await draftChild.create(apiContext);
    await setTermStatus(apiContext, draftChild, 'Draft');

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await includeGlossaryInApprovalWorkflow(apiContext, glossary);
    await glossary.delete(apiContext);
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await disableEtagConditionalReads(page);
    await glossary.visitEntityPage(page);
    await page.getByTestId('glossary-terms-table').waitFor();
    await waitForAllLoadersToDisappear(
      page.locator('[data-testid="glossary-terms-scroll-container"]')
    );
  });

  // ==================== BASIC NESTED TERM STATUS FILTERING ====================

  test.describe('Basic Nested Term Status Filtering', () => {
    test(
      'filter by parent status shows parent and allows expansion to see children',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await applyStatusFilter(page, ['Approved']);

        // Parent should be visible
        await verifyTermVisible(page, basicParent.data.displayName);

        // Expand parent to reveal child
        await expandTerm(page, basicParent.responseData.name);

        // Child should be visible (all children shown when expanded, regardless of status)
        await verifyTermVisible(page, basicChild.data.displayName);
      }
    );

    test(
      'filter shows parent when status matches and all children on expand',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await applyStatusFilter(page, ['Approved']);

        // Verify parent is visible
        await verifyTermVisible(page, basicParent.data.displayName);

        // Expand parent
        await expandTerm(page, basicParent.responseData.name);

        // Child should be visible even though it's Draft (children loaded without filter)
        await verifyTermVisible(page, basicChild.data.displayName);
      }
    );

    test(
      'multiple status filter shows terms matching any selected status',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await applyStatusFilter(page, ['Approved', 'Draft']);

        // Both Approved and Draft terms should be visible at root level
        await verifyTermVisible(page, basicParent.data.displayName);
      }
    );
  });

  // ==================== MULTI-LEVEL HIERARCHY TESTS ====================

  test.describe('Multi-Level Hierarchy (3 levels)', () => {
    test(
      'filter by grandparent status shows only approved terms',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await applyStatusFilter(page, ['Approved']);

        // Grandparent is Approved, should be visible
        await verifyTermVisible(page, multiGrandparent.data.displayName);

        // Parent is Draft, should NOT be visible (doesn't match Approved filter)
        await verifyTermNotVisible(page, multiParent.data.displayName);

        // Child is In Review, should NOT be visible (doesn't match Approved filter)
        await verifyTermNotVisible(page, multiChild.data.displayName);
      }
    );

    test(
      'expanding grandparent shows parent with any status',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await applyStatusFilter(page, ['Approved']);

        // Expand grandparent
        await expandTerm(page, multiGrandparent.responseData.name);

        // Parent should be visible even though it's Draft (children loaded without filter)
        await verifyTermVisible(page, multiParent.data.displayName);
      }
    );
  });

  // ==================== SEARCH + STATUS FILTER TESTS ====================

  test.describe('Search + Status Filter with Nested Terms', () => {
    test(
      'search for child term name + apply non-matching status filter shows no results',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        // Search for child term (Draft status)
        await performSearch(page, basicChild.data.name);

        // Apply Approved filter (doesn't match child's Draft status)
        await applyStatusFilter(page, ['Approved']);

        // Child should NOT be visible (status doesn't match)
        await verifyTermNotVisible(page, basicChild.data.displayName);
      }
    );

    test(
      'search for child term name + matching status shows child',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await performSearch(page, basicChild.data.name);
        await applyStatusFilter(page, ['Draft']);

        // Child is Draft, should be visible
        await verifyTermVisible(page, basicChild.data.displayName);
      }
    );

    test(
      'search for parent term name with child status filter shows no results',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await performSearch(page, basicParent.data.name);
        await applyStatusFilter(page, ['Draft']);

        // Parent is Approved, should NOT be visible with Draft filter
        await verifyTermNotVisible(page, basicParent.data.displayName);
      }
    );

    test(
      'clearing search maintains status filter',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await performSearch(page, basicChild.data.name);
        await applyStatusFilter(page, ['Approved']);

        await clearSearch(page);

        // Status filter should still be active (Approved)
        await verifyTermVisible(page, basicParent.data.displayName);
      }
    );

    test(
      'clearing status filter maintains search results',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await performSearch(page, basicParent.data.name);
        await applyStatusFilter(page, ['Draft']);

        // Parent not visible (doesn't match Draft)
        await verifyTermNotVisible(page, basicParent.data.displayName);

        // Reset filter to All
        await resetStatusFilter(page);

        // Now parent should be visible (search still active, but no status filter)
        await verifyTermVisible(page, basicParent.data.displayName);
      }
    );
  });

  // ==================== EXPAND/COLLAPSE BEHAVIOR TESTS ====================

  test.describe('Expand/Collapse Behavior', () => {
    test(
      'apply filter, expand parent, verify children shown',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        await applyStatusFilter(page, ['Approved']);
        await verifyTermVisible(page, basicParent.data.displayName);

        await expandTerm(page, basicParent.responseData.name);

        // Child should be visible
        await verifyTermVisible(page, basicChild.data.displayName);
      }
    );

    test(
      'change filter while expanded updates visible root terms',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        // Expand parent first with All filter
        await expandTerm(page, basicParent.responseData.name);
        await verifyTermVisible(page, basicChild.data.displayName);

        // Change filter to Draft only
        await applyStatusFilter(page, ['Draft']);

        // Parent (Approved) should no longer be visible
        await verifyTermNotVisible(page, basicParent.data.displayName);
      }
    );

    test(
      'expand all button loads all terms',
      migratedTo.browser(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx'
      ),
      async ({ page }) => {
        await applyStatusFilter(page, ['Approved']);

        // Click expand all
        const termRes = page.waitForResponse('/api/v1/glossaryTerms?*');
        await page.getByTestId('expand-collapse-all-button').click();
        await termRes;

        await waitForAllLoadersToDisappear(page);

        // Terms should be expanded
        const rowCount = await getRowCount(page);
        expect(rowCount).toBeGreaterThan(0);
      }
    );
  });

  // ==================== EDGE CASES ====================

  test.describe('Edge Cases', () => {
    test(
      'all children have same status different from parent',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        // Filter by Draft - nested children with Draft status should appear in search
        await performSearch(page, 'MultiChild');
        await applyStatusFilter(page, ['Draft']);

        // Only MultiChild2 (Draft) should be visible
        await verifyTermVisible(page, multiChildren[1].data.displayName);
      }
    );

    test(
      'only leaf nodes match filter - parent chain does not',
      migratedTo.split(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx',
        'GlossaryTermResourceIT#test_termsTable_statusFilterAndSearchCoverNestedTermsInScope'
      ),
      async ({ page }) => {
        // Search for the deepest term (Deprecated)
        await performSearch(page, deepTerms[4].data.name);
        await applyStatusFilter(page, ['Deprecated']);

        // Only the leaf term should be visible
        await verifyTermVisible(page, deepTerms[4].data.displayName);

        // Parent chain should NOT be visible (different statuses)
        await verifyTermNotVisible(page, deepTerms[0].data.displayName);
      }
    );
  });

  // ==================== EXPAND ALL REGARDLESS OF STATUS FILTER ====================

  test.describe('Expand All Regardless of Status Filter', () => {
    test(
      'Expand All shows all children regardless of status filter',
      migratedTo.browser(
        'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();

        // All six fixture terms across both hierarchies must show once expanded,
        // regardless of the active status filter.
        const allFixtureTerms = [
          'ApprovedParent',
          'ApprovedChild1',
          'ApprovedChild2',
          'MixedStatusChild',
          'DraftParent',
          'DraftChild',
        ];

        const expectAllTermsVisible = async () => {
          for (const term of allFixtureTerms) {
            await expect(page.getByTestId(term)).toBeVisible();
          }
        };

        // The expand/collapse control is a single stateful toggle, so its internal
        // flag can desync from the tree after a status-filter change. Drive the
        // tree to a fully expanded state by toggling until a known nested child is
        // visible, instead of assuming a fixed expand/collapse parity.
        const ensureExpanded = async () => {
          const sampleChild = page.getByTestId('ApprovedChild1');
          await expect(async () => {
            if (!(await sampleChild.isVisible())) {
              await clickExpandAll(page);
            }
            await expect(sampleChild).toBeVisible({ timeout: 2000 });
          }).toPass({ timeout: 30000 });
        };

        await test.step('Apply Draft filter, expand all, verify every term shown', async () => {
          await applyStatusFilter(page, ['Draft']);
          await ensureExpanded();

          // Expand All must ignore the Draft filter and reveal the full hierarchy,
          // including the Approved parent chain and its non-matching children.
          await expectAllTermsVisible();
        });

        await test.step('Switch to Approved filter, expand all, verify every term shown', async () => {
          await applyStatusFilter(page, ['Approved']);
          await ensureExpanded();

          await expectAllTermsVisible();
        });

        await test.step('Reset to default (All) filter, expand all, verify every term shown', async () => {
          await resetStatusFilter(page);
          await ensureExpanded();

          await expectAllTermsVisible();
        });
      }
    );
  });
});
