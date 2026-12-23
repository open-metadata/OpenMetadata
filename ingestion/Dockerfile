ARG BASE_IMAGE=apache/airflow:3.4.0-python3.12
FROM mysql:8.4.13 AS mysql

# Rebuilds the Go library bundled in adbc-driver-flightsql against patched modules;
# see ingestion/scripts/rebuild_adbc_flightsql.sh. Cross-compiled on the build host,
# and on bookworm so the library needs no newer glibc than any of these images ship.
FROM --platform=$BUILDPLATFORM golang:1.26.12-bookworm AS adbc-flightsql
ARG TARGETARCH
RUN --mount=type=bind,source=ingestion/scripts/rebuild_adbc_flightsql.sh,target=/rebuild.sh \
    bash /rebuild.sh build /out

FROM ${BASE_IMAGE}

# gRPC ships a separate CA bundle that can lag behind OS distrust updates.
ENV GRPC_DEFAULT_SSL_ROOTS_FILE_PATH=/etc/ssl/certs/ca-certificates.crt
USER root
# The Airflow base adds MariaDB's apt repo. Each MariaDB mirror fails on its own now and then, so
# apt_update_mariadb_fallback.sh runs `apt-get update` against one mirror after another.
# Keep the MariaDB repo rather than switching to Debian's MariaDB packages: the base pins
# o=MariaDB at 999, so that switch would need forced purges and a downgrade.
RUN --mount=type=bind,source=ingestion/scripts/apt_update_mariadb_fallback.sh,target=/tmp/apt_update_mariadb_fallback.sh \
    bash /tmp/apt_update_mariadb_fallback.sh \
  && apt-get -qq install -y --no-install-recommends ca-certificates \
  && rm -rf /var/lib/apt/lists/*
COPY ingestion/airflow-constraints-3.4.0.txt /opt/openmetadata/python-tls/airflow-constraints.txt
RUN --mount=type=bind,source=ingestion/scripts/patch_python_seeds.py,target=/tmp/patch_python_seeds.py \
    /usr/local/bin/python -m pip download --no-cache-dir --no-deps --dest /tmp/python-pip "pip @ https://files.pythonhosted.org/packages/3f/06/3e4420302363fbb71be3c7f35ce042f54bfca330e3e66b3a2e3c4cca579f/pip-26.2.2-py3-none-any.whl#sha256=fd7f4dfa8190e014013b9f08f3e973f4e4c26ffd179a204895533a7254813a70" \
    && /usr/local/bin/python -m pip install --no-cache-dir --upgrade /tmp/python-pip/*.whl \
    && /usr/local/bin/python -m pip install --no-cache-dir --upgrade "certifi>=2026.10.19" "uv>=0.13.4" \
    && /usr/local/bin/python /tmp/patch_python_seeds.py /tmp/python-pip/pip-26.2.2-py3-none-any.whl \
    && rm -rf /tmp/python-pip
# The Airflow base already configures Microsoft's Debian 13 repo (mssql-release.list) with
# the 2025 signing key, which keys/microsoft.asc does not contain, so it is not rewritten here.

# Install Dependencies (listed in alphabetical order)
ENV DEBIAN_FRONTEND=noninteractive
# The Airflow 3.4.0 base installed Docker Hardened Images packages under DHI's older version
# suffix (`+dhiN`). dhi.io now serves rebuilds of the same Debian versions as `+deb13uX+dhiN`,
# which sort lower, and the base pins dhi.io at 999, which never downgrades. -dev packages that
# need their library's exact version (libsasl2-dev; nettle-dev through librdkafka-dev) then
# cannot be installed. Pinning just those old-suffix packages to dhi.io at 1001, for this step
# only, lets apt move them to the builds the repo serves. The base's MariaDB and PGDG pins
# still win for every other package.
# dhi.io and Debian security also take turns being ahead on OpenSSL: dhi.io served a curl
# rebuild needing libssl3t64 >= 3.5.10 while its own newest OpenSSL was 3.5.9. Every
# src:openssl package is pinned at 1001 from both archives for this step, so apt takes the
# newest build of the whole set from whichever one has it. Pinning it to Debian alone breaks
# once dhi.io catches up: libssl3t64 matches the old-suffix pattern above (its version has
# ~deb13uN) and would follow dhi.io, while libssl-dev, which needs the exact same version,
# stayed on Debian.
RUN --mount=type=bind,source=ingestion/scripts/apt_update_mariadb_fallback.sh,target=/tmp/apt_update_mariadb_fallback.sh \
    bash /tmp/apt_update_mariadb_fallback.sh \
  && dhi_old="$(dpkg-query -W -f '${Package} ${Version}\n' | awk '$2 ~ /[+]dhi[0-9]+$/ && $2 !~ /[+]deb[0-9]+u[0-9]+[+]dhi[0-9]+$/ {print $1}' | xargs)" \
  && printf 'Package: src:openssl\nPin: release o=Debian\nPin-Priority: 1001\n\nPackage: src:openssl\nPin: origin "dhi.io"\nPin-Priority: 1001\n\n' > /etc/apt/preferences.d/zz-dhi-resync \
  && if [ -n "$dhi_old" ]; then printf 'Package: %s\nPin: origin "dhi.io"\nPin-Priority: 1001\n' "$dhi_old" >> /etc/apt/preferences.d/zz-dhi-resync; fi \
  && apt-get -qq install -y --allow-downgrades \
  build-essential \
  default-libmysqlclient-dev \
  freetds-dev \
  gcc \
  gnupg \
  # Renamed by Debian 13's 64-bit time_t transition; libaio1 no longer exists.
  libaio1t64 \
  libevent-dev \
  libffi-dev \
  libpq-dev \
  librdkafka-dev \
  libsasl2-dev \
  libsasl2-2 \
  libsasl2-modules \
  libsasl2-modules-gssapi-mit \
  libssl-dev \
  libxml2 \
  libkrb5-dev \
  default-jre-headless \
  openssl \
  odbcinst \
  tdsodbc \
  unixodbc \
  unixodbc-dev \
  unzip \
  git \
  wget --no-install-recommends \
  # Accept MSSQL ODBC License
  && ACCEPT_EULA=Y apt-get install -y --allow-downgrades msodbcsql18 \
  # Pull trixie-security fixes newer than the base image for packages we or our
  # dependencies pull in. linux-libc-dev (source pkg "linux") holds the kernel headers
  # libc6-dev pulls in for build-essential; a container runs the host kernel, so the
  # kernel CVEs scanners report against them are not reachable at runtime. Debian 13
  # ships Perl 5.40, so perl-modules-5.36/libperl5.36 do not exist.
  # --only-upgrade is a no-op for packages not present in the base image.
  && apt-get -qq install -y --allow-downgrades --only-upgrade \
       libgnutls30 libcap2 libcap2-bin openssh-client rsync sudo \
       libpam0g libpam-modules libpam-modules-bin libpam-runtime \
       curl libcurl4 libcurl3-gnutls libmariadb3 wget \
       perl perl-base libnss3 linux-libc-dev zlib1g zlib1g-dev \
  # docker-ce-cli comes from the airflow base and nothing in this image runs it:
  # Airflow's DockerOperator and the ingestion test helpers both drive the daemon
  # through the docker-py SDK over the socket, never the binary. It is a Go
  # executable, so it reports the go/stdlib CVE set against every build.
  # Nothing installed depends on it -- verified with apt-get -s purge.
  && apt-get -qq purge -y \
       'imagemagick*' 'libmagick*' 'graphicsmagick*' docker-ce-cli \
  && apt-get -qq autoremove -y --purge \
  && rm -f /etc/apt/preferences.d/zz-dhi-resync \
  && rm -rf /var/lib/apt/lists/*
COPY --from=mysql /usr/bin/mysqldump /usr/bin/mysqldump

RUN arch="$(uname -m)"; \
    if [ "$arch" = "arm64" ] || [ "$arch" = "aarch64" ]; \
  then \
  wget -q https://download.oracle.com/otn_software/linux/instantclient/191000/instantclient-basic-linux.arm64-19.10.0.0.0dbru.zip -O /oracle-instantclient.zip && \
  unzip -qq -d /instantclient -j /oracle-instantclient.zip && rm -f /oracle-instantclient.zip; \
  else \
  wget -q https://download.oracle.com/otn_software/linux/instantclient/1917000/instantclient-basic-linux.x64-19.17.0.0.0dbru.zip -O /oracle-instantclient.zip && \
  unzip -qq -d /instantclient -j /oracle-instantclient.zip && rm -f /oracle-instantclient.zip; \
  fi

ENV LD_LIBRARY_PATH=/instantclient

# Oracle Instant Client 19.x links libaio.so.1, which Debian 13 ships as libaio.so.1t64.
# Without the legacy soname, python-oracledb thick mode fails at runtime with DPI-1047.
RUN set -eu; \
    lib="$(find /usr/lib -name 'libaio.so.1t64' -print -quit)"; \
    test -n "$lib"; \
    ln -sf "$lib" "$(dirname "$lib")/libaio.so.1"

# Install DB2 iAccess Driver
# Mirrored on cdn.getcollate.io to decouple builds from IBM's CDN availability.
# Use dpkg --force-depends because the .deb declares old Debian package names
# (libodbc1, odbcinst1debian2) that don't exist in Debian 12; the actual
# libraries (unixodbc, odbcinst) are installed earlier. SHA256 pinned to v29.
RUN if [ $(uname -m) = "x86_64" ]; then \
  wget -q https://cdn.getcollate.io/deps/ingestion/ibm/ibm-iaccess-1.1.0.29-1.0.amd64.deb -O /tmp/ibm-iaccess.deb \
  && echo "e60e968d2cee96b2851964456f5b31ab990b1aa47d8f2399607809f7d4514f58  /tmp/ibm-iaccess.deb" | sha256sum -c - \
  && dpkg -i --force-depends /tmp/ibm-iaccess.deb \
  && apt-get install -f -y --no-install-recommends \
  && rm -f /tmp/ibm-iaccess.deb; \
  fi

# Bake the Informix JDBC driver into the image.
# sqlalchemy-jdbcapi otherwise fetches it from Maven Central on the first
# Informix connection. An air-gapped or egress-filtered deployment cannot do
# that, and the failure lands at Test Connection as a Maven URL error naming
# neither Informix nor the network policy. Checksums are pinned in the script;
# the library verifies nothing it downloads.
# The directory is read-only at runtime by design -- no driver should be
# fetched mid-ingestion. A future JDBC connector belongs in the script too.
COPY ingestion/scripts/fetch_informix_jdbc.sh /tmp/fetch_informix_jdbc.sh
RUN bash /tmp/fetch_informix_jdbc.sh /opt/jdbc-drivers \
  && chmod -R a+rX /opt/jdbc-drivers \
  && rm -f /tmp/fetch_informix_jdbc.sh
ENV SQLALCHEMY_JDBCAPI_DRIVER_CACHE=/opt/jdbc-drivers

# Required for Starting Ingestion Container in Docker Compose
COPY --chown=airflow:0 --chmod=775 ingestion/ingestion_dependency.sh /opt/airflow
# Required for Ingesting Sample Data
COPY --chown=airflow:0 ingestion/examples/sample_data /home/airflow/ingestion/examples/sample_data
# Required for Airflow DAGs of Sample Data
COPY --chown=airflow:0 ingestion/examples/airflow/dags /opt/airflow/dags

USER airflow
# Argument to provide for Ingestion Dependencies to install. Defaults to all
ARG INGESTION_DEPENDENCY="all"

# Disable pip cache dir
# https://pip.pypa.io/en/stable/topics/caching/#avoiding-caching
ENV PIP_NO_CACHE_DIR=1
# Make pip silent
ENV PIP_QUIET=1
ARG RI_VERSION="2.0.0.0.dev0"
RUN python -m pip install --no-cache-dir --upgrade "pip @ https://files.pythonhosted.org/packages/3f/06/3e4420302363fbb71be3c7f35ce042f54bfca330e3e66b3a2e3c4cca579f/pip-26.2.2-py3-none-any.whl#sha256=fd7f4dfa8190e014013b9f08f3e973f4e4c26ffd179a204895533a7254813a70" \
    && python -m pip install --no-cache-dir --upgrade "certifi>=2026.10.19" "uv>=0.13.4" \
    && pip install --upgrade "setuptools>=83"
# The base ships cncf-kubernetes 10.x; 11.0.0 fixes CVE-2026-120353.
RUN pip install "openmetadata-managed-apis~=${RI_VERSION}" "apache-airflow-providers-cncf-kubernetes>=11.0.0" \
    --constraint /opt/openmetadata/python-tls/airflow-constraints.txt
RUN pip install "openmetadata-ingestion[${INGESTION_DEPENDENCY}]~=${RI_VERSION}"


# Temporary workaround for https://github.com/open-metadata/OpenMetadata/issues/9593
RUN [ $(uname -m) = "x86_64" ] \
  && pip install "openmetadata-ingestion[db2]~=${RI_VERSION}" \
  || echo "DB2 not supported on ARM architectures."

# Ship py-spy so a hung worker can be sampled in place
# (`py-spy dump --pid <pid>`) without first installing anything in the pod.
# Container-only — kept out of setup.py to avoid forcing a native binary on
# dev laptops / CI / non-container installs.
RUN pip install "py-spy>=0.3.14"

# bump python-daemon for https://github.com/apache/airflow/pull/29916
RUN pip install "python-daemon>=3.0.0"
# Keep SMTP and standard providers required by Airflow core, alongside our runtime providers.
RUN pip freeze | grep "apache-airflow-providers" | grep --invert-match -E "docker|http|cncf|fab|common|standard|smtp" | xargs pip uninstall -y
# The removed Amazon provider was the only consumer of this driver.
RUN pip uninstall -y redshift-connector
# The removed Google provider was the only consumer of ray, whose ray_dist.jar bundles a
# vulnerable jackson-databind; the removed SFTP/SSH providers were the only consumers of
# asyncssh; nothing requires litellm. All three carry scanner findings.
RUN pip uninstall -y ray litellm asyncssh
# Uninstalling psycopg2-binary and installing psycopg2 instead
# because the psycopg2-binary generates a architecture specific error
# while authenticating connection with the airflow, psycopg2 solves this error
RUN pip uninstall psycopg2-binary -y
RUN pip install psycopg2 mysqlclient==2.1.1


# Models are opt-in so the default image remains unchanged. Run this after the
# package installs and before the spaCy cleanup below, while using the runtime user.
ARG AUTO_CLASSIFICATION_LANGUAGES=""
RUN if [ -n "$AUTO_CLASSIFICATION_LANGUAGES" ]; then \
      metadata install-classification-models --languages "$AUTO_CLASSIFICATION_LANGUAGES"; \
    fi

# Strip spaCy's bundled test fixture, which scanners misreport as an installed black.
# See ingestion/scripts/strip_spacy_test_fixture.sh for the rationale. Must run after the
# final pip install, or a later install restores the fixture.
COPY --chown=airflow:0 ingestion/scripts/strip_spacy_test_fixture.sh /tmp/strip_spacy_test_fixture.sh
RUN bash /tmp/strip_spacy_test_fixture.sh && rm -f /tmp/strip_spacy_test_fixture.sh

# Drop the teradatasql driver libraries this platform cannot load. The wheel ships
# all ten platform builds (337 MB of Go shared objects); only the two this
# architecture can load are kept, taking the package to 48 MB (arm64) / 70 MB (amd64);
# see ingestion/scripts/strip_teradatasql_arch_libs.sh. Same placement rule as the
# spaCy strip -- after the final pip install, or a later install restores them.
COPY --chown=airflow:0 ingestion/scripts/strip_teradatasql_arch_libs.sh /tmp/strip_teradatasql_arch_libs.sh
RUN bash /tmp/strip_teradatasql_arch_libs.sh && rm -f /tmp/strip_teradatasql_arch_libs.sh

# Swap in the rebuilt FlightSQL driver. Must run after the final pip install, or a
# later install restores the wheel's library.
RUN --mount=type=bind,source=ingestion/scripts/rebuild_adbc_flightsql.sh,target=/tmp/rebuild_adbc_flightsql.sh \
    --mount=type=bind,from=adbc-flightsql,source=/out,target=/tmp/adbc-flightsql \
    bash /tmp/rebuild_adbc_flightsql.sh install /tmp/adbc-flightsql

# Native Python extensions still need their shared libraries after header/tool cleanup.
USER root
RUN apt-mark manual libpq5 libmariadb3 mariadb-common libgcc-s1 libstdc++6 libgomp1 xz-utils bzip2 make \
  && apt-get -qq purge -y --autoremove build-essential gcc default-libmysqlclient-dev libpq-dev freetds-bin \
  && rm -rf /var/lib/apt/lists/*
USER airflow
RUN python -c "import MySQLdb, psycopg2"

# Make required folders for openmetadata-airflow-apis
RUN mkdir -p /opt/airflow/dag_generated_configs
# This is required as it's responsible to create airflow.cfg file
RUN airflow db migrate && rm -f /opt/airflow/airflow.db
# Airflow's isolated prek environment carries another uv binary and CA bundle.
ENV PREK_NATIVE_TLS=true
RUN python -m pip --python /home/airflow/.local/share/uv/tools/prek/bin/python install --upgrade "uv>=0.13.4"
RUN --mount=type=bind,source=ingestion/scripts/patch_python_seeds.py,target=/tmp/patch_python_seeds.py \
    python -m pip install --no-cache-dir --upgrade "virtualenv>=21.14.12" \
    && python /tmp/patch_python_seeds.py
