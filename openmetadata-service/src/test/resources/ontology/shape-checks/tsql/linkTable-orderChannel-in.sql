SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.[id] AS k0
  FROM [shop].[orders] t0
  WHERE t0.[id] IS NOT NULL
    AND t0.[channel] NOT IN (N'web', N'store')
) c
