/*
 *  Copyright 2022 Collate.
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

import athena from '../assets/img/service-icon-athena.webp';
import azuresql from '../assets/img/service-icon-azuresql.webp';
import bigtable from '../assets/img/service-icon-bigtable.webp';
import burstiq from '../assets/img/service-icon-burstiq.webp';
import cassandra from '../assets/img/service-icon-cassandra.webp';
import clickhouse from '../assets/img/service-icon-clickhouse.webp';
import clickzetta from '../assets/img/service-icon-clickzetta.webp';
import cloudberry from '../assets/img/service-icon-cloudberry.png';
import cockroach from '../assets/img/service-icon-cockroach.webp';
import couchbase from '../assets/img/service-icon-couchbase.webp';
import customdashboard from '../assets/img/service-icon-custom-dashboard.webp';
import databasedefault from '../assets/img/service-icon-custom-database.webp';
import customdrivedefault from '../assets/img/service-icon-custom-drive.webp';
import custommessaging from '../assets/img/service-icon-custom-messaging.webp';
import mlmodeldefault from '../assets/img/service-icon-custom-model.webp';
import searchdefault from '../assets/img/service-icon-custom-search.webp';
import storagedefault from '../assets/img/service-icon-custom-storage.webp';
import data360 from '../assets/img/service-icon-data360.webp';
import databend from '../assets/img/service-icon-databend.webp';
import databrick from '../assets/img/service-icon-databrick.webp';
import datalake from '../assets/img/service-icon-datalake.webp';
import dashboarddefault from '../assets/img/service-icon-default-dashboard.webp';
import pipelinedefault from '../assets/img/service-icon-default-pipeline.webp';
import topicdefault from '../assets/img/service-icon-default-topic.webp';
import defaultservice from '../assets/img/service-icon-default.webp';
import doris from '../assets/img/service-icon-doris.webp';
import dremio from '../assets/img/service-icon-dremio.webp';
import druid from '../assets/img/service-icon-druid.webp';
import duckdb from '../assets/img/service-icon-duckdb.webp';
import dynamodb from '../assets/img/service-icon-dynamodb.webp';
import elasticsearch from '../assets/img/service-icon-elasticsearch.webp';
import exasol from '../assets/img/service-icon-exasol.webp';
import glue from '../assets/img/service-icon-glue.webp';
import googledrive from '../assets/img/service-icon-google-drive.webp';
import greenplum from '../assets/img/service-icon-greenplum.webp';
import hive from '../assets/img/service-icon-hive.webp';
import ibmdb2 from '../assets/img/service-icon-ibmdb2.webp';
import impala from '../assets/img/service-icon-impala.webp';
import iomete from '../assets/img/service-icon-iomete.webp';
import openMetadataLogo from '../assets/img/service-icon-logo-monogram-omd.webp';
import mariadb from '../assets/img/service-icon-mariadb.webp';
import mlflow from '../assets/img/service-icon-mlflow.webp';
import mongodb from '../assets/img/service-icon-mongodb.webp';
import mssql from '../assets/img/service-icon-mssql.webp';
import neo4j from '../assets/img/service-icon-neo4j.webp';
import odoo from '../assets/img/service-icon-odoo.svg';
import opensearch from '../assets/img/service-icon-open-search.webp';
import oracle from '../assets/img/service-icon-oracle.webp';
import pinot from '../assets/img/service-icon-pinot.webp';
import postgres from '../assets/img/service-icon-post.webp';
import presto from '../assets/img/service-icon-presto.webp';
import pubsub from '../assets/img/service-icon-pubsub.webp';
import bigquery from '../assets/img/service-icon-query.webp';
import questdb from '../assets/img/service-icon-questdb.webp';
import redshift from '../assets/img/service-icon-redshift.webp';
import restservice from '../assets/img/service-icon-rest-api.webp';
import rill from '../assets/img/service-icon-rill.webp';
import salesforce from '../assets/img/service-icon-salesforce.webp';
import saperp from '../assets/img/service-icon-sap-erp.webp';
import saphana from '../assets/img/service-icon-sap-hana.webp';
import saps4hana from '../assets/img/service-icon-saps4hana.webp';
import sas from '../assets/img/service-icon-sas.webp';
import sftp from '../assets/img/service-icon-sftp.webp';
import singlestore from '../assets/img/service-icon-singlestore.webp';
import snowflake from '../assets/img/service-icon-snowflakes.webp';
import solr from '../assets/img/service-icon-solr.webp';
import mysql from '../assets/img/service-icon-sql.webp';
import sqlite from '../assets/img/service-icon-sqlite.webp';
import starrocks from '../assets/img/service-icon-starrocks.webp';
import teradata from '../assets/img/service-icon-teradata.webp';
import timescale from '../assets/img/service-icon-timescale.webp';
import trino from '../assets/img/service-icon-trino.webp';
import unitycatalog from '../assets/img/service-icon-unitycatalog.webp';
import vertica from '../assets/img/service-icon-vertica.webp';

// Messaging services
import kafka from '../assets/img/service-icon-kafka.webp';
import kinesis from '../assets/img/service-icon-kinesis.webp';
import nats from '../assets/img/service-icon-nats.webp';
import redpanda from '../assets/img/service-icon-redpanda.webp';

// Dashboard services
import domo from '../assets/img/service-icon-domo.webp';
import grafana from '../assets/img/service-icon-grafana.webp';
import hex from '../assets/img/service-icon-hex.webp';
import lightdash from '../assets/img/service-icon-lightdash.webp';
import looker from '../assets/img/service-icon-looker.webp';
import metabase from '../assets/img/service-icon-metabase.webp';
import microstrategy from '../assets/img/service-icon-microstrategy.webp';
import mode from '../assets/img/service-icon-mode.webp';
import omni from '../assets/img/service-icon-omni.webp';
import powerbi from '../assets/img/service-icon-power-bi.webp';
import qliksense from '../assets/img/service-icon-qlik-sense.webp';
import quicksight from '../assets/img/service-icon-quicksight.webp';
import redash from '../assets/img/service-icon-redash.webp';
import sigma from '../assets/img/service-icon-sigma.webp';
import ssrs from '../assets/img/service-icon-ssrs.webp';
import superset from '../assets/img/service-icon-superset.webp';
import tableau from '../assets/img/service-icon-tableau.webp';

// Pipeline services
import airbyte from '../assets/img/Airbyte.webp';
import airflow from '../assets/img/service-icon-airflow.webp';
import dagster from '../assets/img/service-icon-dagster.webp';
import dbt from '../assets/img/service-icon-dbt.webp';
import fivetran from '../assets/img/service-icon-fivetran.webp';
import flink from '../assets/img/service-icon-flink.webp';
import nifi from '../assets/img/service-icon-nifi.webp';
import openlineage from '../assets/img/service-icon-openlineage.webp';
import prefect from '../assets/img/service-icon-prefect.webp';
import spark from '../assets/img/service-icon-spark.webp';
import spline from '../assets/img/service-icon-spline.webp';

// ML Model services
import sagemaker from '../assets/img/service-icon-sagemaker.webp';
import scikit from '../assets/img/service-icon-scikit.webp';

// Storage services
import amazons3 from '../assets/img/service-icon-amazon-s3.webp';
import gcs from '../assets/img/service-icon-gcs.webp';

// Search services

// Metadata services
import alationsink from '../assets/img/service-icon-alation-sink.webp';
import amundsen from '../assets/img/service-icon-amundsen.webp';
import atlas from '../assets/img/service-icon-atlas.webp';
import purview from '../assets/img/service-icon-purview.webp';

// Drive services

// Default icons
import drivedefault from '../assets/img/service-icon-drive-default.webp';
import securitydefault from '../assets/img/service-icon-security-default.webp';
import synapse from '../assets/img/service-icon-synapse.webp';
import brandClassBase from './BrandData/BrandClassBase';

const SERVICE_ICON_LOADERS: Record<string, string> = {
  // Database services
  mysql: mysql,
  sqlite: sqlite,
  mssql: mssql,
  redshift: redshift,
  bigquery: bigquery,
  bigtable: bigtable,
  hive: hive,
  impala: impala,
  postgres: postgres,
  oracle: oracle,
  snowflake: snowflake,
  athena: athena,
  presto: presto,
  trino: trino,
  glue: glue,
  mariadb: mariadb,
  vertica: vertica,
  azuresql: azuresql,
  clickhouse: clickhouse,
  clickzetta: clickzetta,
  databricks: databrick,
  databend: databend,
  unitycatalog: unitycatalog,
  db2: ibmdb2,
  doris: doris,
  dremio: dremio,
  starrocks: starrocks,
  druid: druid,
  duckdb: duckdb,
  dynamodb: dynamodb,
  singlestore: singlestore,
  salesforce: salesforce,
  odoo: odoo,
  data360: data360,
  saphana: saphana,
  saps4hanaapplication: saps4hana,
  saperp: saperp,
  pinotdb: pinot,
  datalake: datalake,
  exasol: exasol,
  mongodb: mongodb,
  cassandra: cassandra,
  couchbase: couchbase,
  greenplum: greenplum,
  cloudberry: cloudberry,
  teradata: teradata,
  cockroach: cockroach,
  timescale: timescale,
  burstiq: burstiq,
  sas: sas,
  iomete: iomete,
  neo4j: neo4j,
  questdb: questdb,
  domodatabase: domo,
  customdatabase: databasedefault,

  // Messaging services
  kafka: kafka,
  pubsub: pubsub,
  redpanda: redpanda,
  kinesis: kinesis,
  nats: nats,
  custommessaging: custommessaging,

  // Dashboard services
  superset: superset,
  looker: looker,
  tableau: tableau,
  redash: redash,
  metabase: metabase,
  powerbi: powerbi,
  sigma: sigma,
  omni: omni,
  mode: mode,
  domodashboard: domo,
  quicksight: quicksight,
  qliksense: qliksense,
  lightdash: lightdash,
  microstrategy: microstrategy,
  grafana: grafana,
  hex: hex,
  rill: rill,
  ssrs: ssrs,
  customdashboard: customdashboard,

  // Pipeline services
  airflow: airflow,
  airbyte: airbyte,
  dagster: dagster,
  dbtcloud: dbt,
  fivetran: fivetran,
  nifi: nifi,
  spark: spark,
  spline: spline,
  flink: flink,
  openlineage: openlineage,
  prefect: prefect,
  domopipeline: domo,
  data360pipeline: data360,
  kafkaconnect: kafka,
  databrickspipeline: databrick,
  gluepipeline: glue,
  custompipeline: pipelinedefault,
  tableaupipeline: tableau,

  // ML Model services
  mlflow: mlflow,
  scikit: scikit,
  sagemaker: sagemaker,
  custommlmodel: mlmodeldefault,

  // Storage services
  s3: amazons3,
  gcs: gcs,

  // Search services
  elasticsearch: elasticsearch,
  opensearch: opensearch,
  solr: solr,

  // Metadata services
  amundsen: amundsen,
  atlas: atlas,
  alationsink: alationsink,
  openmetadata: openMetadataLogo,
  purview: purview,

  // Drive services
  googledrive: googledrive,
  sftp: sftp,
  customdrive: customdrivedefault,

  // API services
  rest: restservice,

  // Default icons
  defaultservice: defaultservice,
  databasedefault: databasedefault,
  databaseservice: databasedefault,
  topicdefault: topicdefault,
  topicservice: topicdefault,
  dashboarddefault: dashboarddefault,
  dashboardservice: dashboarddefault,
  pipelinedefault: pipelinedefault,
  pipelineservice: pipelinedefault,
  mlmodeldefault: mlmodeldefault,
  mlmodelservice: mlmodeldefault,
  storagedefault: storagedefault,
  storageservice: storagedefault,
  drivedefault: drivedefault,
  messagingservice: topicdefault,
  driveservice: drivedefault,
  customdrivedefault: customdrivedefault,
  searchdefault: searchdefault,
  searchservice: searchdefault,
  securitydefault: securitydefault,
  securityservice: securitydefault,
  restservice: restservice,
  // Dynamic logo based on build
  logo: brandClassBase.getMonogram().src,
  synapse: synapse,
};

export const getServiceIcon = (iconKey: string): string => {
  const normalizedKey = iconKey.toLowerCase().replaceAll(/[_-]/g, '');

  return SERVICE_ICON_LOADERS[normalizedKey];
};

// No connector logo needs a dark-mode invert any more: Kafka and Power BI, the only monochrome
// dark artwork, were redrawn to read on both themes. Kept so existing callers stay unchanged.
export const getServiceLogoThemeClass = (_serviceType?: string): string => '';
