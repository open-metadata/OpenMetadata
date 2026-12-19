SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.[id] AS k0, t2.[id] AS r0
  FROM [shop].[customers] t0
  JOIN [shop].[order_details] t1 ON t1.[customer_id] = t0.[id]
  JOIN [shop].[orders] t2 ON t2.[id] = t1.[order_id]
  WHERE t0.[id] IS NOT NULL
    AND t2.[id] IS NOT NULL
    AND t1.[region] = N'eu'
    AND t2.[channel] = N'web'
) k
