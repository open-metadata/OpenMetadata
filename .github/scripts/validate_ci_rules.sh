#!/usr/bin/env bash
set -euo pipefail

python .github/scripts/check_pr_workflow_security.py
python .github/scripts/check_java_test_guardrails.py
python -m pytest -q \
  .github/scripts/tests/test_pr_workflow_security.py \
  .github/scripts/tests/test_pr_auto_assign.py \
  .github/scripts/tests/test_java_test_guardrails.py \
  .github/scripts/tests/test_ci_speed_*.py \
  .github/scripts/tests/test_refresh_java_it_timings.py \
  .github/scripts/tests/test_select_java_it_shard.py \
  .github/scripts/tests/test_summarize_surefire.py \
  .github/scripts/tests/test_prune_ghcr_package.py \
  .github/scripts/tests/test_validate_json_yaml.py \
  scripts/tests/test_yarn_engines_plugin.py
