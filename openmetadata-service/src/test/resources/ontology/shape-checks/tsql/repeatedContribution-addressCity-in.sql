SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.[id] AS k0
  FROM [shop].[customers] t0
  JOIN [shop].[customer_addresses] t1 ON t1.[customer_id] = t0.[id]
  WHERE t0.[id] IS NOT NULL
    AND t1.[city] NOT IN (N'a', N'b')
) c
