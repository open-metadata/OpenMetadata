"""Keep PR auto-assignment aligned with GitHub's selected reviewer."""

from __future__ import annotations

from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[3]
WORKFLOW = ROOT / ".github/workflows/pr-auto-assign.yml"


def load_workflow() -> dict:
    workflow = yaml.safe_load(WORKFLOW.read_text())
    # PyYAML reads the bare `on:` key as boolean True.
    workflow["on"] = workflow.pop(True, workflow.get("on"))
    return workflow


def github_script() -> str:
    steps = load_workflow()["jobs"]["assign"]["steps"]
    step = next(
        step
        for step in steps
        if step.get("uses", "").startswith("actions/github-script@")
    )
    return step["with"]["script"]


def test_assigns_internal_authors_and_selected_external_reviewers():
    workflow = load_workflow()
    event = workflow["on"]["pull_request_target"]
    script = github_script()

    assert set(event["types"]) == {"opened", "review_requested"}
    assert workflow["concurrency"] == {
        "group": "pr-auto-assign-${{ github.event.pull_request.number }}",
        "cancel-in-progress": False,
    }
    assert "if (action === 'opened')" in script
    assert "keeps its current assignee" in script
    assert "context.payload.requested_reviewer?.login" in script
    assert "github.paginate" in script
    assert "per_page: 100" in script
    assert "reviewerByLogin" in script
    assert "pr.number % assignableReviewers.length" in script
    assert "github.rest.issues.update({" in script
    # Octokit has no `setAssignees`; calling it throws a TypeError.
    assert "setAssignees" not in script
    assert "github.rest.issues.addAssignees" not in script


def test_external_open_does_not_guess_an_assignee_from_codeowners():
    script = github_script()

    assert "action === 'opened'" in script
    assert "github.rest.pulls.listFiles" not in script
    assert "team-config.yml" not in WORKFLOW.read_text()
    assert "ORG_READ_TOKEN" not in WORKFLOW.read_text()
