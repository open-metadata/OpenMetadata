# Provision Auto Classification models

Auto Classification uses spaCy language models to analyze samples. Provision the models while network access is available, then run classification in the restricted environment.

## Install models

Install `openmetadata-ingestion[pii-processor]` in the same Python environment and as the same user that runs the classification workflow. Then run:

```bash
metadata install-classification-models --languages en,es
```

The command does not need a workflow configuration, OpenMetadata server, or Airflow.

## Select languages

Pass a nonempty comma-separated list of lowercase language identifiers that match the workflow, such as `en,es`. Surrounding whitespace is accepted; uppercase, unknown, and empty entries are rejected before installation.

`any` provisions the English model. A workflow using `any` can also initialize recognizers for specific languages. For an air-gapped workflow, provision every recognizer language it uses, for example `any,es,ar`.

## Docker images

Ingestion and Airflow image builds accept the optional `AUTO_CLASSIFICATION_LANGUAGES` build argument:

```bash
docker build -f ingestion/Dockerfile \
  --build-arg INGESTION_DEPENDENCY=postgres,pii-processor \
  --build-arg AUTO_CLASSIFICATION_LANGUAGES=en,es \
  -t ingestion-with-classification:local .

docker build -f ingestion/operators/docker/Dockerfile \
  --build-arg INGESTION_DEPENDENCY=postgres,pii-processor \
  --build-arg AUTO_CLASSIFICATION_LANGUAGES=en,es \
  -t ingestion-runner-with-classification:local .
```

Run these commands from the repository root. The build argument's empty default installs no models. When supplying it, ensure the selected ingestion dependencies include `pii-processor`.

To extend a published ingestion image instead, build a derived image from a release tag that already has the `pii-processor` extra installed:

```dockerfile
FROM docker.getcollate.io/openmetadata/ingestion-base:2.0.0
RUN metadata install-classification-models --languages en,es
```

Replace the example tag with the version used by your deployment. The same provisioning step works with the published Airflow ingestion image (`docker.getcollate.io/openmetadata/ingestion:<release-tag>`). A build argument passed to a derived image does not affect its published base image; run the command in the derived Dockerfile as shown.

## External Python and Airflow environments

Install the ingestion package with the `pii-processor` extra into the Python environment used by the workflow, then provision models there before starting the workflow:

```bash
python -m pip install 'openmetadata-ingestion[pii-processor]'
metadata install-classification-models --languages en,es
```

For an externally managed Airflow deployment, run these commands as the Airflow task's user in its Python environment during environment setup. If Airflow launches a separate ingestion runner, provision the runner image or environment instead. Pin the ingestion package to the OpenMetadata release used by the deployment.

## Re-runs and failures

The command installs the model versions selected by your OpenMetadata release. It reuses a healthy matching model; a different installed version is replaced with the selected version. A broken matching installation fails with repair guidance.

Provisioning stops at the first install or verification failure. Models completed before that failure remain installed, so correct the reported issue and rerun the command.

Provisioning downloads exact upstream wheel URLs. Build or install while connected; a private pip index alone does not redirect those URLs. In a disconnected environment, preinstall matching model wheels and dependencies through your own artifact distribution.

At runtime, OpenMetadata still attempts spaCy's download when a model is missing locally. If a model cannot load, classification is disabled for the rest of that run. Sampling and configured sample writes continue, then the workflow reports failure. Tags already saved and existing manual tags remain; pending tags for the interrupted entity are discarded. The failure identifies the model and repair command. Repair or provision the model in the runner's Python environment, then rerun the workflow to retry classification.

The status file and pipeline state report failure even when the CLI's explicit `workflowConfig.raiseOnError: false` setting suppresses the final exception.

## Use a preinstalled custom spaCy model for a workflow

To override the default spaCy NER model for a specific Auto Classification pipeline without changing other workflows, select a specific **Classification Language** (for example, `en` or `fr`, not `any`) and set the optional **spaCy Model** (`spacyModel`) field alongside it in the Auto Classification UI or pipeline YAML. For example, a French workflow handling uppercase names can set `classificationLanguage: fr` and `spacyModel: en_core_web_trf`.

Leave `spacyModel` blank to keep the release-pinned default model for the selected language. When **Classification Language** is set to `any`, each recognizer language uses its own default model and `spacyModel` cannot be set: the UI keeps the field visible and disabled (warning before save if an existing override will be cleared), while the API and YAML parser reject non-null `spacyModel` values under `any`.

Overrides affect runtime loading for that workflow only:

- The value must be the package name of a spaCy model with an active named-entity component (for example, `en_core_web_trf` or `fr_core_news_lg` — not dependency-only models such as `fr_dep_news_trf`) already installed in the same Python environment and as the same user that runs ingestion (installed with `pip install` or packaged with `spacy package`). Custom entity components should declare `assigns=["doc.ents"]`. Filesystem paths and `blank:` shortcuts are not accepted.
- `spacyModel` requires `tag-pii-processor` (the default Auto Classification processor); the deprecated `pii-processor` rejects `spacyModel` with migration guidance.
- `metadata install-classification-models` and `AUTO_CLASSIFICATION_LANGUAGES` continue to provision the release-pinned OpenMetadata models, not custom overrides.
- OpenMetadata never downloads a configured `spacyModel` override at runtime. If the package is missing, fails to load (including missing dependencies such as `spacy-transformers`), or has no active entity-producing component, classification follows the normal failure behavior (`configured_model_load`) after sampling completes and instructs operators to install a compatible package in the ingestion runner environment.
