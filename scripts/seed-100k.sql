-- M1 performance seed: 100,000 CIs and 1,000,000 active relations.
--
--   psql "$CMDB_DB_URL" -f scripts/seed-100k.sql
--
-- The script is idempotent for its own data set: rows are keyed by the
-- `perf:host:<n>` prefix and removed first. It does not touch business data.
-- Run it on a dedicated performance database; ANALYZE is part of the script.

\set ON_ERROR_STOP on

BEGIN;
SET LOCAL synchronous_commit = off;

-- Cleanup of a previous run (relations first: no FK, but keep it tidy).
DELETE FROM relation
 WHERE src_id IN (SELECT id FROM ci WHERE unique_key LIKE 'perf:%')
    OR dst_id IN (SELECT id FROM ci WHERE unique_key LIKE 'perf:%');
DELETE FROM ci_attr_version WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'perf:%');
DELETE FROM ci_history      WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'perf:%');
DELETE FROM ci_tag          WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'perf:%');
DELETE FROM ci_lock         WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'perf:%');
DELETE FROM ci              WHERE unique_key LIKE 'perf:%';

-- 100k cloud hosts, 10k per availability zone, spread over the last 30 days.
INSERT INTO ci (id, tenant_id, type_id, name, unique_key, status, env, owner_id, org_unit_id,
                quality_score, confidence, source, attrs, version, created_at, updated_at,
                created_by, updated_by)
SELECT gen_random_uuid(),
       'default',
       t.id,
       'perf-host-' || lpad(i::text, 6, '0'),
       'perf:host:' || i,
       'in_use',
       CASE WHEN i % 5 = 0 THEN 'test' ELSE 'prod' END,
       (i % 500) + 1,
       (i % 20) + 1,
       (60 + (i % 40)),
       1.00,
       'cloud_api',
       jsonb_build_object(
         'instance_id', 'i-' || lpad(i::text, 7, '0'),
         'spec',        'c6.' || (2 + i % 8) || 'xlarge.' || (1 + i % 4),
         'image',       'img-centos-79',
         'status',      'running',
         'private_ip',  '10.' || (i / 65536) % 256 || '.' || (i / 256) % 256 || '.' || i % 256,
         'zone',        'cn-north-4' || chr(97 + i % 3)),
       1,
       now() - ((i % 30) || ' days')::interval,
       now() - ((i % 720) || ' minutes')::interval,
       'seed',
       'seed'
  FROM generate_series(1, 100000) AS i
  CROSS JOIN (SELECT id FROM ci_type WHERE code = 'cloud_host') AS t;

-- 1M CONNECTS_TO edges: 10 outgoing edges per host, no duplicate (type, src, dst).
INSERT INTO relation (id, tenant_id, type_id, src_id, dst_id, source, confidence, props,
                      valid_from, valid_to, created_by, created_at)
SELECT gen_random_uuid(),
       'default',
       rt.id,
       src.id,
       dst.id,
       'cloud_api',
       0.99,
       '{}'::jsonb,
       now(),
       NULL,
       'seed',
       now()
  FROM generate_series(1, 100000) AS i
  CROSS JOIN generate_series(1, 10) AS k
  JOIN ci src ON src.unique_key = 'perf:host:' || i
  JOIN ci dst ON dst.unique_key = 'perf:host:' || (((i * 7 + k - 1) % 100000) + 1)
  CROSS JOIN (SELECT id FROM rel_type WHERE code = 'CONNECTS_TO') AS rt;

-- Same tag on every 100th host keeps tag filters selective enough to be meaningful.
INSERT INTO ci_tag (ci_id, key, value)
SELECT id, 'system', 'perf-svc-' || (row_number() OVER (ORDER BY unique_key) % 100)
  FROM ci WHERE unique_key LIKE 'perf:%';

ANALYZE ci;
ANALYZE relation;
ANALYZE ci_tag;
COMMIT;

SELECT 'cis' AS metric, count(*) FROM ci WHERE unique_key LIKE 'perf:%'
UNION ALL
SELECT 'relations', count(*) FROM relation
 WHERE src_id IN (SELECT id FROM ci WHERE unique_key LIKE 'perf:%');