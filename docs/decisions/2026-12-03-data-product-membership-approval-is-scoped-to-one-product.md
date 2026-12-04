# A data product membership approval is scoped to one product

- **Status:** Proposed
- **Revisions:** v1 2026-12-03 (initial)
- **Guard:** `ChangeRequestImportAndBulkIT` (owner assignment and independent decisions)
- **Related:** [Data product port approval](2026-10-19-a-data-product-port-change-is-held-as-a-list-field-of-the-data-product.md)

## Context

The Assets tab changes each asset's `dataProducts` relationships through the asset's normal
authorized PATCH. An Enforce workflow can hold that patch and assign it to the asset's owners.
An intercepted change request ordinarily groups edits by asset and requester. A second product
proposal could therefore join the first approval, or replace its approval task.

## Decision

- A gated membership edit must contain exactly one product reference addition or removal. It is
  scoped to the product ID as well as the asset and requester. Other change requests keep the
  previous scope. This preserves the existing approval engine, decision and audit records.
- An approval task for an intercepted change can replace only an earlier task for the same
  request. Independently pending tasks for other requests on the asset remain actionable.
- The product's approval list requires product visibility and checks asset visibility and approval
  participation for each candidate. Pending rows are not product members and are not indexed as such.
- Pending and History page independently, newest first by last update and request ID. Each page
  bounds the number of candidates checked; a page can be short or empty and still have a continuation.
  Clients use the opaque `after` token, not row count, to decide whether to continue. Tokens are sealed
  and scoped to the viewer, product, and status group so a boundary on an unreadable request does not
  disclose that request's identifier. A private shared Fernet key lets replicas read the same tokens;
  without one, paging tokens are local to the serving process. The drawer shows an exact Pending
  count only when the first response has no continuation.
- The drawer uses the standard Button components rather than the shared NextPrevious control,
  which displays “Page X of Y” even when a cursor response carries no total. The drawer displays
  the page number alone and keeps forward navigation on empty pages with a continuation.
  Refresh discards a rejected cursor and reloads the first page of the selected tab.

## Opt-in owner review

An administrator can enable the built-in membership approval under Data Asset Rules. An unset
setting is off. When enabled, new memberships go through the normal authorized asset write
admission. An authorized, active human owner acting as themselves (including a member of an owning
team) gives consent by making the addition. This is checked per asset against stored ownership, not
proposed ownership, and does not create an approval task. It does not bypass a custom approval
workflow. Additions requested by non-owners, bots, workflows, or by impersonating an owner still
require an owner's review. Applying an already-approved revision does not open another review.
Only a current eligible non-bot asset owner other than the requester (including an
eligible member of an owning team) can decide a built-in membership request. Administrators do not
have an override for these requests; an administrator who qualifies as an asset owner can decide as
an owner. When effective ownership or an owning team's membership changes, the recovery job updates
the existing pending task's assignees to the current eligible owners in bounded batches. This
preserves the request, task, and active revision. If none qualify, the task remains open and
unassigned; no approval occurs. A decision still checks live ownership before applying anything.
Without an eligible owner the proposal fails rather than publishing. Asset creation
and membership are separate writes in this mode. The switch does not review removals, apply
pending requests, or deploy, modify, or suspend user-configured workflows. If a custom workflow
and this rule both require a review for an addition, the write fails rather than silently
dropping either review.

## Limits

This design does not create a proposal-only permission. The initial proposer must be authorized
for the existing asset PATCH; approval never grants consumer access. Configure owner assignment
on the asset workflow and prefer waiting over an unrelated fallback if owner consent is required.
This change does not gate publication or retroactively classify old, unscoped requests.
