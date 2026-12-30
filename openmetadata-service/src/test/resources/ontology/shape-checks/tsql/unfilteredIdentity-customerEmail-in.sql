SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.[id] AS k0
  FROM [shop].[customers] t0
  WHERE t0.[id] IS NOT NULL
    AND t0.[email] NOT IN (N'a', N'b')
) c
