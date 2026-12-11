\set ON_ERROR_STOP on

CREATE ROLE om_reader LOGIN PASSWORD :'reader_password';
CREATE SCHEMA warehouse;
CREATE TABLE warehouse.events (id int, event_date date, payload jsonb)
    DISTRIBUTED BY (id) PARTITION BY RANGE (event_date);
CREATE TABLE warehouse.events_2026 PARTITION OF warehouse.events
    FOR VALUES FROM ('2026-01-01') TO ('2027-01-01');
CREATE TABLE warehouse.base (id int, amount numeric) DISTRIBUTED BY (id);
INSERT INTO warehouse.base VALUES (1, 10), (2, 20), (3, NULL);
ANALYZE warehouse.base;
COMMENT ON TABLE warehouse.base IS 'Cloudberry source table';
CREATE VIEW warehouse.plain_view AS SELECT id FROM warehouse.base;
CREATE MATERIALIZED VIEW warehouse.mat_view AS
    SELECT id, sum(amount) AS total FROM warehouse.base GROUP BY id;
CREATE EXTERNAL TABLE warehouse.ext_events (id int)
    LOCATION ('gpfdist://localhost:8081/events.csv') FORMAT 'CSV';
CREATE EXTENSION file_fdw;
CREATE SERVER om_files FOREIGN DATA WRAPPER file_fdw;
CREATE FOREIGN TABLE warehouse.foreign_events (id int) SERVER om_files
    OPTIONS (filename '/tmp/events.csv', format 'csv');
GRANT USAGE ON SCHEMA warehouse TO om_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA warehouse TO om_reader;
CREATE DATABASE om_cloudberry_second;
CREATE DATABASE om_cloudberry_no_connect;
REVOKE CONNECT ON DATABASE om_cloudberry_no_connect FROM PUBLIC;

CREATE SCHEMA physical_metadata;
CREATE TABLE physical_metadata.composite_distribution (
    id int, region int, payload text, PRIMARY KEY (region, id)
) DISTRIBUTED BY (region, id);
CREATE TABLE physical_metadata.random_distribution (id int) DISTRIBUTED RANDOMLY;
CREATE TABLE physical_metadata.replicated_distribution (id int) DISTRIBUTED REPLICATED;
CREATE TABLE physical_metadata.compressed_row (id int, payload text)
    USING ao_row WITH (compresstype=zlib, compresslevel=5) DISTRIBUTED BY (id);
CREATE TABLE physical_metadata.compressed_column (id int, payload text)
    USING ao_column WITH (compresstype=zstd, compresslevel=19) DISTRIBUTED BY (id);
CREATE TABLE physical_metadata.uncompressed (id int, payload text)
    USING ao_column WITH (compresstype=none) DISTRIBUTED RANDOMLY;
CREATE TABLE physical_metadata.expression_partition (id int)
    DISTRIBUTED BY (id) PARTITION BY RANGE ((id + 1));
CREATE TABLE physical_metadata.mixed_partition (id int)
    DISTRIBUTED BY (id) PARTITION BY RANGE (id, (id + 1));
GRANT USAGE ON SCHEMA physical_metadata TO om_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA physical_metadata TO om_reader;

CREATE SCHEMA "physical.metadata";
CREATE TABLE "physical.metadata".compressed_row (id int, payload text)
    USING ao_row WITH (compresstype=zstd, compresslevel=3) DISTRIBUTED BY (id);
GRANT USAGE ON SCHEMA "physical.metadata" TO om_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA "physical.metadata" TO om_reader;

CREATE SCHEMA data_quality;
CREATE TABLE data_quality.checks (id int, amount numeric, label text, code text) DISTRIBUTED BY (id);
INSERT INTO data_quality.checks VALUES
    (1, 10, 'alpha', 'same'), (2, 20, 'beta', 'same'),
    (3, NULL, 'bad9', 'third'), (4, 40, NULL, 'fourth');
GRANT USAGE ON SCHEMA data_quality TO om_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA data_quality TO om_reader;

\connect om_cloudberry_second
CREATE SCHEMA physical_metadata;
CREATE TABLE physical_metadata.compressed_row (id int, payload text)
    USING ao_row WITH (compresstype=zstd, compresslevel=3) DISTRIBUTED BY (id);
GRANT USAGE ON SCHEMA physical_metadata TO om_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA physical_metadata TO om_reader;

CREATE SCHEMA data_quality;
CREATE TABLE data_quality.checks (id int, amount numeric, label text, code text)
    USING ao_column DISTRIBUTED BY (id);
INSERT INTO data_quality.checks VALUES (1, 10, 'alpha', 'first'), (2, 20, 'beta', 'second');
GRANT USAGE ON SCHEMA data_quality TO om_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA data_quality TO om_reader;
