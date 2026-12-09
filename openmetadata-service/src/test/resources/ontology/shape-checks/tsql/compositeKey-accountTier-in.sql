SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.[tenant_id] AS k0, t0.[customer_id] AS k1
  FROM [shop].[crm_customers] t0
  JOIN [shop].[crm_customer_profile] t1 ON t1.[tenant] = t0.[tenant_id] AND t1.[customer] = t0.[customer_id]
  WHERE t0.[tenant_id] IS NOT NULL
    AND t0.[customer_id] IS NOT NULL
    AND t1.[tier] NOT IN (N'a', N'b')
) c
