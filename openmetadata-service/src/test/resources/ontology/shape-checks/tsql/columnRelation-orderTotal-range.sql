SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.[id] AS k0
  FROM [shop].[orders] t0
  WHERE t0.[id] IS NOT NULL
    AND (t0.[total] < 0 OR t0.[total] > 100.50)
) c
