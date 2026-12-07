SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.[sku] AS k0, t2.[tenant] AS r0, t2.[order_no] AS r1
  FROM [shop].[products] t0
  JOIN [shop].[order_lines] t1 ON t1.[sku] = t0.[sku]
  JOIN [shop].[orders] t2 ON t2.[tenant] = t1.[tenant] AND t2.[order_no] = t1.[order_no]
  WHERE t0.[sku] IS NOT NULL
    AND t2.[tenant] IS NOT NULL
    AND t2.[order_no] IS NOT NULL
) k
