SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.[id] AS k0
  FROM [shop].[parties] t0
  WHERE t0.[id] IS NOT NULL
    AND t0.[kind] = N'person'
    AND t0.[name] NOT IN (N'a', N'b')
) c
