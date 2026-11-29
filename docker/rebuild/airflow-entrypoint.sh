#!/usr/bin/env bash
# Product Airflow entrypoint: start api-server + dag-processor + scheduler
# in one container (LocalExecutor, metadata DB on the shared MySQL), with
# the SimpleAuthManager admin user the server's pipeline client logs in
# as. Clean-room rewrite of the behaviour of the official
# ingestion_dependency.sh (CCL, 对照 only, not copied): same env defaults,
# same export names, same three-process shape, same unconditional
# `airflow db migrate` on every start. Deliberate differences:
#  - the admin default is admin/admin (Bai 2026-11-06 17:18: follow the
#    official defaults exactly);
#  - the password is passed to the inline Python through the environment
#    instead of interpolated into its source, so a password containing a
#    quote cannot break the script (behaviour is identical otherwise);
#  - the logs dir is created explicitly before the servers start (the
#    official script relies on migrate to create it; the mkdir only
#    covers a failed-migrate path so the servers' own error output is
#    still captured instead of failing on the redirect);
#  - official Airflow 3 startup ordering: api-server starts first, and
#    dag-processor + scheduler start only after the execution API on
#    :8080 is listening. Official ingestion_dependency.sh starts all
#    three back-to-back with no wait, which under Airflow 3 can enqueue
#    tasks before Uvicorn accepts connections (Pre Execute SIGKILL).
#    This gate waits for a TCP accept on 127.0.0.1:8080, not the later
#    compose plugin /health check, and is not a product-only
#    last_dag_logs fallback. Container readiness for compose remains
#    `depends_on` mysql healthy plus the airflow healthcheck.
# No `set -e`: like the official script, a failed migrate does not stop
# the later steps. A failed execution-API wait does stop the script
# (`exit 1`) so the scheduler cannot enqueue before the API listens.

DB_HOST=${DB_HOST:-mysql}
DB_PORT=${DB_PORT:-3306}

AIRFLOW_DB=${AIRFLOW_DB:-airflow_db}
DB_USER=${DB_USER:-airflow_user}
DB_SCHEME=${DB_SCHEME:-mysql+mysqldb}
DB_PASSWORD=${DB_PASSWORD:-airflow_pass}
DB_PROPERTIES=${DB_PROPERTIES:-""}

AIRFLOW_ADMIN_USER=${AIRFLOW_ADMIN_USER:-admin}
AIRFLOW_ADMIN_PASSWORD=${AIRFLOW_ADMIN_PASSWORD:-admin}

DB_USER_VAR=`echo "${DB_USER}" | python3 -c "import urllib.parse; print(urllib.parse.quote(input()))"`
DB_PASSWORD_VAR=`echo "${DB_PASSWORD}" | python3 -c "import urllib.parse; print(urllib.parse.quote(input()))"`

DB_CONN=`echo -n "${DB_SCHEME}://${DB_USER_VAR}:${DB_PASSWORD_VAR}@${DB_HOST}:${DB_PORT}/${AIRFLOW_DB}${DB_PROPERTIES}"`

# Airflow 3.x configuration
export AIRFLOW__API__AUTH_BACKENDS=${AIRFLOW__API__AUTH_BACKENDS:-"airflow.api.auth.backend.basic_auth,airflow.api.auth.backend.session"}
export AIRFLOW__API__BASE_URL=${AIRFLOW__API__BASE_URL:-"http://localhost:8080"}

# Enable CSRF for API endpoints (required for production security)
export AIRFLOW__API__ENABLE_CSRF=${AIRFLOW__API__ENABLE_CSRF:-"True"}

# Configure SimpleAuthManager
echo "Configuring SimpleAuthManager (default in Airflow 3.x)"
export AIRFLOW__CORE__SIMPLE_AUTH_MANAGER_USERS="${AIRFLOW_ADMIN_USER}:admin"

AIRFLOW_HOME=${AIRFLOW_HOME:-/opt/airflow}
export AIRFLOW__CORE__SIMPLE_AUTH_MANAGER_PASSWORDS_FILE="${AIRFLOW_HOME}/simple_auth_manager_passwords.json"

# Airflow 3.x uses [database] section for SQL Alchemy connection
export AIRFLOW__DATABASE__SQL_ALCHEMY_CONN=${AIRFLOW__DATABASE__SQL_ALCHEMY_CONN:-$DB_CONN}

airflow db migrate

# Create users for SimpleAuthManager
echo "SimpleAuthManager configured - user: ${AIRFLOW_ADMIN_USER}:admin"

PASSWORD_FILE="${AIRFLOW_HOME}/simple_auth_manager_passwords.json"

echo "Setting password for ${AIRFLOW_ADMIN_USER} in ${PASSWORD_FILE}..."
mkdir -p "${AIRFLOW_HOME}"

export SM_AIRFLOW_PASSWORD_FILE="${PASSWORD_FILE}"
export SM_AIRFLOW_ADMIN_USER="${AIRFLOW_ADMIN_USER}"
export SM_AIRFLOW_ADMIN_PASSWORD="${AIRFLOW_ADMIN_PASSWORD}"

python3 -c "
import json
import os
from pathlib import Path

password_file = Path(os.environ['SM_AIRFLOW_PASSWORD_FILE'])
passwords = {}

if password_file.exists():
    try:
        with open(password_file, 'r') as f:
            passwords = json.load(f)
    except Exception:
        pass

passwords[os.environ['SM_AIRFLOW_ADMIN_USER']] = os.environ['SM_AIRFLOW_ADMIN_PASSWORD']

with open(password_file, 'w') as f:
    json.dump(passwords, f, indent=2)

print('Password set for ' + os.environ['SM_AIRFLOW_ADMIN_USER'])
"

echo "SimpleAuthManager user created with custom password"

rm -f "${AIRFLOW_HOME}/airflow-webserver-monitor.pid"

# The logs dir is normally created by `airflow db migrate` above; make it
# explicitly so a failed migrate still leaves the servers' own error
# output in the log files instead of failing on the redirect itself.
mkdir -p "${AIRFLOW_HOME}/logs"

# Official Airflow 3 startup ordering: the scheduler must not enqueue
# work until the execution API (api-server on :8080) is listening.
echo "Starting Airflow 3.x api-server (execution API on :8080)..."
nohup airflow api-server --port 8080 > "${AIRFLOW_HOME}/logs/api-server.log" 2>&1 &

export AIRFLOW_EXECUTION_API_HOST="${AIRFLOW_EXECUTION_API_HOST:-127.0.0.1}"
export AIRFLOW_EXECUTION_API_PORT="${AIRFLOW_EXECUTION_API_PORT:-8080}"
export AIRFLOW_EXECUTION_API_WAIT_SECONDS="${AIRFLOW_EXECUTION_API_WAIT_SECONDS:-120}"
echo "Waiting up to ${AIRFLOW_EXECUTION_API_WAIT_SECONDS}s for the execution API to listen on ${AIRFLOW_EXECUTION_API_HOST}:${AIRFLOW_EXECUTION_API_PORT}..."
python3 -c "
import os, socket, sys, time

host = os.environ.get('AIRFLOW_EXECUTION_API_HOST', '127.0.0.1')
port = int(os.environ.get('AIRFLOW_EXECUTION_API_PORT', '8080'))
deadline = time.time() + int(os.environ.get('AIRFLOW_EXECUTION_API_WAIT_SECONDS', '120'))
while time.time() < deadline:
    try:
        with socket.create_connection((host, port), timeout=1):
            print('Airflow execution API is listening on %s:%s' % (host, port))
            sys.exit(0)
    except OSError:
        time.sleep(0.5)
print('Timed out waiting for Airflow execution API on %s:%s' % (host, port), file=sys.stderr)
sys.exit(1)
" || exit 1

echo "Starting Airflow 3.x dag-processor and scheduler..."
nohup airflow dag-processor > "${AIRFLOW_HOME}/logs/dag-processor.log" 2>&1 &
airflow scheduler
