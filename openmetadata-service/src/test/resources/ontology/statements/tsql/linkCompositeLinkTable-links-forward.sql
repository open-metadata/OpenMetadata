SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.[tenant] AS k0, t0.[order_no] AS k1, t1.[sku] AS r0
  FROM [shop].[orders] t0
  JOIN [shop].[order_lines] t1 ON t1.[tenant] = t0.[tenant] AND t1.[order_no] = t0.[order_no]
  WHERE t0.[tenant] IS NOT NULL
    AND t0.[order_no] IS NOT NULL
    AND t1.[sku] IS NOT NULL
) k
