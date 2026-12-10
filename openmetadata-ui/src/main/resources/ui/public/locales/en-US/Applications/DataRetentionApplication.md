# Retention Configuration

Configure retention policies for each entity.

$$section
### Change Event Retention Period (days) $(id="changeEventRetentionPeriod")

Enter the retention period for change event records in days (e.g., 7 for one week, 30 for one month).

$$

$$section
### Activity Threads Retention Period (days) $(id="activityThreadsRetentionPeriod")

Enter the retention period for Activity Threads of type = 'Conversation' records in days (e.g., 30 for one month, 60 for two months).

$$

$$section
### Activity Comments Retention Period (days) $(id="activityCommentsRetentionPeriod")

Enter the retention period for comments on Activity Events in days. Use 0 to retain activity comments forever.

$$

$$section
### Activity Stream Retention Period (days) $(id="activityStreamRetentionPeriod")

Enter the retention period in days for activity stream events: the entity change entries shown in the activity feed. Events older than this are deleted, except those with comments, which stay until the Activity Comments retention removes their comments. Use 0 to retain them forever.

$$

$$section
### Test Case Results Retention Period (days) $(id="testCaseResultsRetentionPeriod")

Enter the retention period for Test Case Results in days (e.g., 30 for one month, 60 for two months).

$$

$$section
### Profile Data Retention Period (days) $(id="profileDataRetentionPeriod")

Enter the retention period for Profile Data in days (e.g., 30 for one month, 60 for two months).

$$

$$section
### Audit Log Retention Period (days) $(id="auditLogRetentionPeriod")

Enter the retention period for Audit Log entries in days (e.g., 90 for three months).

$$

$$section
### Automation Workflow Retention Period (days) $(id="workflowRetentionPeriod")

Enter the retention period in days for automation Workflows: the short-lived records left behind by test connection, query runner and reverse ingestion runs. Use 0 to retain them forever.

$$

$$section
### Governance Workflow Run History Retention Period (days) $(id="workflowInstanceRetentionPeriod")

Enter the retention period in days for the run history of governance workflows. A finished run older than this is deleted with its stages, but the latest run of each workflow for every entity is always kept. Use 0 to retain the history forever.

$$

$$section
### Extension Retention Periods (days) $(id="extensions")

Retention periods for cleanups contributed by distributions built on OpenMetadata, keyed by the extension's name. Leave a key out to use whatever default that extension defines.

$$