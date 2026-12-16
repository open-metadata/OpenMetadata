// Copyright 2026 Collate
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
// http://www.apache.org/licenses/LICENSE-2.0
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

const fs = require('node:fs');

const marker = '<!-- airflow-api-lock -->';

function readReport(path) {
  const file = fs.lstatSync(path);
  if (!file.isFile() || file.size > 16384) {
    throw new Error('Invalid Airflow API lock report file.');
  }
  const report = JSON.parse(fs.readFileSync(path, 'utf8'));
  if (
    !['current', 'stale', 'error'].includes(report?.status) ||
    !Array.isArray(report.changes) ||
    report.changes.length > 30 ||
    report.changes.some(
      (line) => typeof line !== 'string' || !/^[ -~]{1,300}$/.test(line)
    ) ||
    !Number.isSafeInteger(report.omitted) ||
    report.omitted < 0 ||
    (report.status !== 'stale' && (report.changes.length || report.omitted)) ||
    (report.status === 'stale' && !report.changes.length)
  ) {
    throw new Error('Invalid Airflow API lock report contents.');
  }
  return report;
}

function render(report, run, repo) {
  const runUrl = `https://github.com/${repo.owner}/${repo.repo}/actions/runs/${run.id}`;
  const lines = [
    marker,
    `<!-- airflow-api-lock-run:${run.id}:${run.run_attempt} -->`,
    report.status === 'current'
      ? '**Airflow API dependency lock is current.**'
      : '**Airflow API dependency lock is stale.**',
    '',
    `Checked commit \`${run.head_sha.slice(0, 12)}\`. [CI run](${runUrl})`,
  ];
  if (report.status === 'stale') {
    const changes = report.changes
      .join('\n')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/@/g, '&#64;');
    lines.push('', `<pre>${changes}</pre>`);
    if (report.omitted) {
      lines.push('', `${report.omitted} additional changes. Refresh locally to see the full diff.`);
    }
    lines.push(
      '',
      'Refresh and commit `openmetadata-airflow-apis/uv.lock`.',
      '',
      '```bash',
      '"$(python3 scripts/python_tools.py uv-path)" lock --project openmetadata-airflow-apis',
      '```'
    );
  }
  return lines.join('\n');
}

module.exports = async function publish({ github, context, core }) {
  const run = context.payload.workflow_run;
  const repo = context.repo;
  if (
    run.event !== 'pull_request' ||
    !/^[a-f0-9]{40}$/.test(run.head_sha) ||
    !Number.isSafeInteger(run.id) ||
    !Number.isSafeInteger(run.run_attempt)
  ) {
    return;
  }
  const report = readReport(process.env.LOCK_REPORT_PATH);
  if (report.status === 'error') return;

  const attached = run.pull_requests ?? [];
  const candidates = attached.length
    ? attached
    : (
        await github.rest.repos.listPullRequestsAssociatedWithCommit({
          ...repo,
          commit_sha: run.head_sha,
        })
      ).data;
  const matching = candidates.filter(
    (pull) =>
      pull.base?.repo?.id === run.repository.id &&
      pull.head?.sha === run.head_sha
  );
  if (matching.length !== 1) {
    core.notice('The lock report could not be matched to one pull request.');
    return;
  }
  const issue_number = matching[0].number;
  let existing;
  for await (const page of github.paginate.iterator(github.rest.issues.listComments, {
    ...repo,
    issue_number,
    per_page: 100,
  })) {
    existing = page.data.find(
      (comment) =>
        comment.user?.login === 'github-actions[bot]' &&
        comment.body?.startsWith(marker)
    );
    if (existing) break;
  }
  if (!existing && report.status === 'current') return;
  const previous = existing?.body.match(/<!-- airflow-api-lock-run:(\d+):(\d+) -->/);
  if (
    previous &&
    (Number(previous[1]) > run.id ||
      (Number(previous[1]) === run.id && Number(previous[2]) >= run.run_attempt))
  ) {
    return;
  }

  const { data: pull } = await github.rest.pulls.get({ ...repo, pull_number: issue_number });
  if (
    pull.state !== 'open' ||
    pull.head?.sha !== run.head_sha ||
    pull.head.repo?.id !== run.head_repository?.id ||
    pull.base?.repo?.id !== run.repository.id
  ) {
    return;
  }

  const body = render(report, run, repo);
  if (existing) {
    await github.rest.issues.updateComment({ ...repo, comment_id: existing.id, body });
  } else {
    await github.rest.issues.createComment({ ...repo, issue_number, body });
  }
};
