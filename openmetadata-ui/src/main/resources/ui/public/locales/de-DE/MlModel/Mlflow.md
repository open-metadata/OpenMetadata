# MLflow

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des MLflow-Konnektors. Die vollständige Dokumentation zu MLflow finden Sie <a href="https://docs.open-metadata.org/connectors/ml-model/mlflow" target="_blank">hier</a>.

## Requirements
Für die Extraktion der Metadaten braucht OpenMetadata zwei Angaben:
- **Tracking URI**: Adresse des lokalen oder entfernten Tracking-Servers. Weitere Informationen finden Sie in der Dokumentation von MLFlow <a href="https://www.mlflow.org/docs/latest/tracking.html#where-runs-are-recorded" target="_blank">hier</a>
- **Registry URI**: Adresse des lokalen oder entfernten Servers der Model Registry.

Weitere Informationen zum MLflow-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/ml-model/mlflow" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Tracking URI $(id="trackingUri")
Tracking-URI für Mlflow-Experimente, z. B. `http://localhost:5000`
$$

$$section
### Registry URI $(id="registryUri")
Backend der Mlflow Model Registry, z. B. `mysql+pymysql://mlflow:password@localhost:3307/experiments`
$$
