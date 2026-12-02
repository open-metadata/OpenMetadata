#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TLA_VERSION="${TLA_VERSION:-1.7.4}"
TLA_SHA256="${TLA_SHA256:-936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88}"
CACHE_DIR="${TLA_CACHE_DIR:-${XDG_CACHE_HOME:-$HOME/.cache}/openmetadata-tla}"
TLA_JAR="${TLA2TOOLS_JAR:-$CACHE_DIR/tla2tools-${TLA_VERSION}.jar}"
TLA_URL="https://github.com/tlaplus/tlaplus/releases/download/v${TLA_VERSION}/tla2tools.jar"

SUMMARY_FILE=""
GITHUB_ANNOTATIONS="false"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --summary-file)
      SUMMARY_FILE="$2"
      shift 2
      ;;
    --github-summary)
      SUMMARY_FILE="${GITHUB_STEP_SUMMARY:-}"
      GITHUB_ANNOTATIONS="true"
      shift
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 2
      ;;
  esac
done

verify_sha256() {
  local file="$1"
  local expected="$2"
  local actual
  if command -v sha256sum >/dev/null 2>&1; then
    actual="$(sha256sum "$file" | awk '{print $1}')"
  else
    actual="$(shasum -a 256 "$file" | awk '{print $1}')"
  fi
  if [[ "$actual" != "$expected" ]]; then
    echo "SHA-256 mismatch for $file: expected $expected, got $actual" >&2
    return 1
  fi
}

if [[ ! -f "$TLA_JAR" ]]; then
  mkdir -p "$CACHE_DIR"
  echo "Downloading tla2tools.jar v${TLA_VERSION} to ${TLA_JAR}..."
  curl -fsSL --retry 3 --retry-delay 2 --retry-all-errors -o "${TLA_JAR}.tmp" "$TLA_URL"
  verify_sha256 "${TLA_JAR}.tmp" "$TLA_SHA256"
  mv "${TLA_JAR}.tmp" "$TLA_JAR"
elif [[ -z "${TLA2TOOLS_JAR:-}" ]]; then
  verify_sha256 "$TLA_JAR" "$TLA_SHA256"
fi

CFGS=()
while IFS= read -r cfg; do
  CFGS+=("$cfg")
done < <(find "$ROOT_DIR/specs/tla" -name "*.cfg" | sort)

if [[ ${#CFGS[@]} -eq 0 ]]; then
  echo "No TLA+ .cfg files found under $ROOT_DIR/specs/tla" >&2
  exit 1
fi

REPORT_TMP="$(mktemp)"
FAIL_DETAILS="$(mktemp)"
trap 'rm -f "$REPORT_TMP" "$FAIL_DETAILS"' EXIT

{
  echo "### TLA+ Formal Verification (TLC v${TLA_VERSION})"
  echo ""
  echo "| Specification | Status | States Generated | Distinct States | Depth | Duration |"
  echo "| --- | --- | ---: | ---: | ---: | ---: |"
} > "$REPORT_TMP"

PASSED=0
FAILED=0

for cfg in "${CFGS[@]}"; do
  spec="${cfg%.cfg}.tla"
  rel_spec="${spec#$ROOT_DIR/}"
  work_dir="$(mktemp -d)"
  log_file="$(mktemp)"
  echo "=== Checking ${rel_spec} ==="

  if java -XX:+UseParallelGC -cp "$TLA_JAR" tlc2.TLC \
      -deadlock \
      -workers auto \
      -metadir "$work_dir" \
      -config "$cfg" \
      "$spec" > "$log_file" 2>&1; then
    status_label="PASS"
    PASSED=$((PASSED + 1))
  else
    status_label="FAIL"
    FAILED=$((FAILED + 1))
    if [[ "$GITHUB_ANNOTATIONS" == "true" ]]; then
      first_err="$(grep -m1 -E 'Error:|Invariant .* is violated' "$log_file" || echo 'TLA+ model check failed')"
      echo "::error file=${rel_spec}::${first_err}"
    fi
    {
      echo ""
      echo "<details><summary>Counterexample / failure log: <code>${rel_spec}</code></summary>"
      echo ""
      echo '```text'
      tail -n 80 "$log_file"
      echo '```'
      echo "</details>"
    } >> "$FAIL_DETAILS"
  fi

  cat "$log_file"

  states_line="$(grep -E '^[0-9]+ states generated,' "$log_file" | tail -n 1 || true)"
  generated="$(echo "$states_line" | sed -nE 's/^([0-9]+) states generated.*/\1/p')"
  distinct="$(echo "$states_line" | sed -nE 's/.* ([0-9]+) distinct states found.*/\1/p')"
  depth="$(grep -E 'The depth of the complete state graph search is [0-9]+' "$log_file" | sed -nE 's/.* is ([0-9]+).*/\1/p' | tail -n 1 || true)"
  duration="$(grep -E '^Finished in ' "$log_file" | sed -nE 's/^Finished in (.+) at .*/\1/p' | tail -n 1 || true)"

  echo "| \`${rel_spec}\` | ${status_label} | ${generated:--} | ${distinct:--} | ${depth:--} | ${duration:--} |" >> "$REPORT_TMP"

  rm -rf "$work_dir" "$log_file"
done

{
  echo ""
  echo "**Total:** ${#CFGS[@]} specs checked — ${PASSED} passed, ${FAILED} failed."
  cat "$FAIL_DETAILS"
} >> "$REPORT_TMP"

if [[ -n "$SUMMARY_FILE" ]]; then
  cat "$REPORT_TMP" >> "$SUMMARY_FILE"
fi

if [[ "$FAILED" -gt 0 ]]; then
  echo "TLA+ verification failed: ${FAILED} of ${#CFGS[@]} specifications failed." >&2
  exit 1
fi

echo "All ${#CFGS[@]} TLA+ specifications verified cleanly."
