# A shape check reaches its table as a proposed test, and the server keeps the proposals and the accepted tests in step

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial) · v2 2026-12-20 (orphan ownership for hard-deleted classes)
- **Deciders:** Ontology Studio maintainers
- **Guard:** `OntologyCheckReconciliationTest` (the decision of the reconcile: every branch, a refused compile, an empty run and a second run), `OntologyCheckReconcilerTest` (class scoping for persisted and hard-deleted concepts), `TestCaseSuggestionTest` (the proposal, its digest and the rules it shares with a table constraint suggestion), `GeneratedTestScopeTest` (the read-only rule), `OntologyShapeCheckProposalIT` (a proposal accepted, rejected and kept in step, a test the reconcile deleted as the governance bot that comes back, a hard delete, and a CSV import that changes a generated test's threshold or its test definition, refused by the dry run and by the real import with the same message, on MySQL and Postgres), `OntologyShapeCheckReadsIT` (the statements per read), `OntologyShapeProposalAskIT` (who is asked, who may approve or reject, and that the owner whose activation filed the task finds it under assigned and not under created), `OntologyCheckReconcileCostIT` (a second run writes nothing) and `TaskResourceIT` (`testListGivesReviewersAndDomainsInTheOrderAGetDoes`: a list of tasks gives the reviewers and domains in the order a GET gives, from a list that asks for both fields, including a task with none, and from a list that asks for `domains` alone and one that asks for `reviewers` alone; `testCreatorWhoIsAlsoAssigneeCannotApprove`: a non-administrator who files a task and is also its assignee is refused when they approve it, while another assignee may approve it)
- **Related:** ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered (the checks that are compiled), ADR:2026-11-26-a-suggestion-task-can-carry-a-table-constraint (the rules a suggestion task of a fixed shape follows)

## Context

The compile of a class's shapes (`GET /v1/ontologyConcepts/{id}/shapeChecks`) says which data quality
tests would count the records that break a part of a constraint, and creates nothing. A test on a
table runs on a schedule, reads every row, costs the owner of the warehouse money and can fail a
pipeline, so it must not appear on a table because a shape was released. The person who owns the
table decides.

A test also goes stale. The statement of a check depends on the release (a bound of a constraint) and
on the table bindings (a row filter, a bound column). Someone who changes either would otherwise have
to find every test they made and change it by hand.

## Decision

**A check is proposed before it is a test.** The server files one suggestion task for each check
(`suggestionType` `TestCase`, `fieldPath` `testCases`), about the table the check belongs to.
Approving it creates the test case as the approver, and rejecting it creates nothing. A resolve of
either kind needs the right to resolve the task, which the assignees, the owners of the table and
the administrators have. As for any task that changes an entity, the server also asks on every
resolve for the right to make the change, here `CreateTests` or `EditAll` on the table
(`TaskRepository.validateUnderlyingEntityPermission`). A denial of `CreateTests` refuses that check
whatever else is allowed (`DefaultAuthorizer.authorizeRequests`). The reconcile assigns the task to
the owners of the table who may create tests on it, and when none of them may, to the owners of the
ontology who may. A team stands for its users. When nobody qualifies, the task is filed with no
assignee, and the server gives it to the owners of the table, as it does any task filed with no
assignee. An owner denied `CreateTests` may then neither approve nor reject it, so an administrator
resolves it. A table with no owner leaves such a task with no assignee, and an administrator
resolves it. Its source is `Ingestion`, because a deterministic compile of a shape wrote it, and no
agent or model did. The governance bot files the task, not the person whose change started the run,
because `TaskAuthorPolicy`, which every user holds through the organization's default role,
refuses a non-administrator's resolve of a task they filed, and that
person is often the owner the task asks. So the task is not among the tasks that person created, and
deleting that person leaves the task in place.

**A test is not kept in a review state.** The runner reads every test case of a suite and no status of
it, so a test that waits for a decision would run. The proposal is the task and the test does not
exist until it is approved.

**What a proposal holds.** The suggested value is a `testCaseProposal` written as JSON: the test case
to create in the shape of a request to create one (the test `tableCustomSQLQuery` on the table's
entity link with the four parameters `sqlExpression`, `strategy` `COUNT`, `operator` `<=` and
`threshold` `0`), the statement that lists the keys of the records in violation, and `generatedBy`.
The statement of the count is passed through as the compile wrote it, with each colon written as a
backslash and a colon. The statement that lists the keys is stored as the test case's
`inspectionQuery`, never passed through a parameter binder, and no runner executes it. A proposal sets
no partition expression and leaves the computation of passed and failed rows off.

**Identity and content.** The identity of a check is the digest the compile gives it. It holds no
test definition and no value of the constraint, so a changed bound keeps it, and a check that once
was offered as another test keeps it too. The content digest is the lowercase hex SHA-256 of the
canonical JSON of the test definition, the entity link and the parameter values, with sorted keys and
the parameters in their order. It decides whether the content changed. `generatedBy` holds the
identity, the shape, the constraint id, the part, the class, the table bindings the check was built
from with their revisions, and the content digest. Only a suggestion that creates the test and the
reconcile set it.

**The reconcile.** A background job compiles the checks of each class in scope, for no caller, so it
reads every shape, property and table and masks nothing (the answer a person gets is a masked view of
the same compile, and a step that creates tests must never read a hidden constraint as absent).
For each check it does the first of these that applies:

| What exists for the check | What the reconcile does |
|---|---|
| A live test case with the identity | Updates it in place when its content digest or its bindings changed, else leaves it alone. Deletes every other live test case of the identity, keeping the one with the lowest id. |
| An open task with the identity | Replaces its suggested value when the content or the bindings changed, else leaves it alone. |
| A rejected task, a test a person deleted, or an approved task whose test a person hard deleted, with the same content digest | Nothing |
| A test the reconcile deleted, and no test a person deleted | Restores the one with the lowest id, then updates it as in the first row |
| None of these | Files a new task |

The reconcile deletes and restores a test as the governance bot, and a later run reads that name in
the test's `updatedBy` to tell its own delete from a person's. So a test it deleted comes back, with
its id and its results, when an older release wants its check again. A hard delete leaves no row,
so the content is compared with the content the task was approved with. A test whose content was
updated after its approval and then hard deleted is proposed once more.

A test whose identity no longer appears is deleted, as a soft delete a person can see. An open task
whose identity no longer appears is closed as `Cancelled` with the reason as its comment. A part that
is now held by the mapping, not mapped or not enforceable counts as not appearing. A second open task
of one identity, or an open task of a check that has a test, is closed too. A rejected task of other
content, or a deleted test of other content, is proposed again.

**A refused compile changes nothing.** The compile of a class can refuse, for example when the walk
up its ancestors passes the bound, or when the bindings change while it reads. The reconcile then
writes nothing for that class, deletes no test and cancels no task, logs the refusal with the class id,
and the next trigger tries again. A refusal is never read as "no checks".

**When it runs.** After the commit of an activation, an older release included, for every class of the
ontology that a shape of the active release targets and every class that has a generated test or an
open proposal. After a write that moves the binding revision of a class, for that class and for every
class whose tests or proposals list a binding of it. A job runs one at a time for each ontology. A
request that arrives while one runs is merged with the others that wait and runs after it.

**Running it twice writes nothing.** Every write follows from a difference between the compile and
what exists, so the state a run leaves has no difference. The reconcile counts its writes and a test
asserts that the second count is zero.

**Read-only.** A test case with `generatedBy` refuses a change to its test definition, entity link,
parameter values or `generatedBy` by anyone but the reconcile, with a 400 that says the test comes
from a shape. A create that sends `generatedBy` is a 400, and so is a patch that changes it. A PUT
keeps the stored `generatedBy`, so a PUT that changes only the description, owners or tags succeeds.
A PUT finds a test by its entity link and name, so a PUT with another entity link creates a separate
test and leaves the generated one as it was. A CSV import runs the same check in its dry run and in
the real import, so the dry run reports a row that changes what the shape freezes. The description,
owners and tags stay editable, and a
person may delete the test. A test a person deleted is not brought back unless the content changes.

**What a test costs and reads.** The test is added to the basic test suite of its table, created if
the table has none. A suite with no pipeline gets one that runs daily at midnight, and the
deployment is best-effort, as for a data contract. Creating the test and the pipeline happens in the
repositories, so the limits that a resource enforces on a request, which a deployment can set per
feature, do not apply to them. OpenMetadata has no way to read the most frequent schedule a
deployment allows, so the schedule stays daily at midnight. A check reads every row of its tables:
the runner executes the statement of a `tableCustomSQLQuery` test with `COUNT` as written, on its
own session, and never through the sampled data set that built-in tests read, whatever sample the
table, its schema, its database or the pipeline sets. A list of tasks reads the reviewers and the
domains of all its tasks together, not task by task, and gives each task the reviewers and domains
that a GET of it gives, sorted by name as a GET
sorts them, deleted reviewers included. Two domains with the same name, which sub-domains
under different parents can have, come in no fixed order in either.

**What a caller reads.** Each check of `GET /v1/ontologyConcepts/{id}/shapeChecks` has a `proposal`:
`none`, `proposed` with the task, `rejected` with the task, or `accepted` with the test case and the
status and time of its latest result. A caller who may not view the task or the test case gets the
state without the reference. A caller who may not view the test case gets no latest result either.
Reading the proposal states of a class takes the same number of statements for one check as for
forty. The proposals do not show in the lists of suggestions that a page of descriptions and tags
reads, because those lists leave out a suggestion type they cannot show.

## Consequences

- A table owner sees a check as a task and accepts or rejects it with the rights they have on the
  table. Nobody has to pass a test to a person who may not create one.
- A bound that changes keeps the test, its id and its results. A check whose statement changes, such
  as one whose row filter changed, is updated without an activation.
- The queue is in memory. A trigger lost with the server is made good by the next one for the
  ontology, because each run derives its writes from the state it reads. A crash in the middle of a
  run leaves some writes made, each complete, and the next run finishes the rest. Two servers can
  run two jobs of one ontology. They can file two open tasks of one check, or create two tests of it
  once both tasks are approved. The next run cancels the second task, or deletes every test of the
  check but the one with the lowest id.
- Finding the generated tests and their tasks reads every test case and every task of the
  deployment, so a reconcile and a read of proposal states take time in proportion to them.
- The compile reads three things after its check of the binding revisions: the holders of the inverse
  of a relation, the classes that share a filtered table, and the tables themselves. A change to
  them that moves no revision listed by a check is not triggered by itself. The holders of an inverse
  only choose between two reasons that are both "no check", so they change no check. A new subclass
  that binds the table of a class a `class` part names, or a change to a table's declared keys or
  columns, is seen by the next activation, the next write to a class of the check, or the next write
  to a class whose checks list the class.
- A check still can abort at run time. A pattern check, on the `Postgres` service type only, can stop
  with `regular expression is too complex`, which the runner reports as a failed run of the test.
- Revisit the queue if more than one server runs the reconcile at once, or if a deployment needs a
  proposal to survive a restart that lost it before it ran.

## Amendment — 2026-12-20: orphan ownership for hard-deleted classes

When a reconcile resolves which classes belong to the ontology being reconciled, persisted concepts
(live or soft-deleted rows still in `ontology_concept_entity`) are matched by their ontology UUID,
so renaming an ontology does not affect its persisted classes.

A hard-deleted class (no longer present in `ontology_concept_entity`) belongs to the ontology named
by the first segment of the FQN recorded in `TestCaseGeneratedBy` (`class_`, falling back to
`shape`), comparing unquoted names on both sides (`FullyQualifiedName.unquoteName`). Orphans whose
recorded FQN has no match — for example after an ontology rename or with no FQN recorded — are
reconciled by no ontology and never cleaned up. This prevents one ontology's reconcile from
soft-deleting orphaned test cases or cancelling tasks belonging to another hard-deleted ontology.
`OntologyCheckReconcilerTest` guards persisted UUID matching, quoted and plain hard-deleted FQN
matching, and exclusion of hard-deleted classes from another ontology or without a recorded FQN.
