-- Small, realistic demo data set for UI walkthroughs / screenshots.
-- Idempotent for its own prefix (`demo:`); never touches collected or manual data.
--
--   psql "$CMDB_DB_URL" -f scripts/seed-demo.sql

\set ON_ERROR_STOP on
BEGIN;

DELETE FROM relation WHERE src_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%')
    OR dst_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM governance_task WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM reconcile_conflict WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM quality_issue WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM ci_attr_version WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM ci_history      WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM ci_tag          WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM ci_lock         WHERE ci_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');
DELETE FROM ci              WHERE unique_key LIKE 'demo:%';

INSERT INTO ci (id, type_id, name, unique_key, status, env, quality_score, confidence, source,
                attrs, version, created_at, updated_at, created_by, updated_by)
SELECT gen_random_uuid(), t.id, v.name, v.uk, v.status, v.env, v.q, 0.98, v.src,
       v.attrs::jsonb, 1, now() - (v.age || ' days')::interval,
       now() - (v.fresh || ' minutes')::interval, 'demo', 'demo'
  FROM (VALUES
    ('business_line', '电商业务线', 'demo:bl:ecommerce', 'in_use', 'prod', 96, 'manual',
     '{}', 120, 40),
    ('system', '订单中心', 'demo:sys:order', 'in_use', 'prod', 94, 'manual',
     '{}', 110, 35),
    ('system', '支付中心', 'demo:sys:payment', 'in_use', 'prod', 92, 'manual',
     '{}', 100, 120),
    ('module', '订单核心模块', 'demo:mod:order-core', 'in_use', 'prod', 90, 'manual',
     '{"owner":"李四"}', 95, 30),
    ('application', '订单应用', 'demo:app:order', 'in_use', 'prod', 92, 'manual',
     '{"app_code":"order-app","owner":"李四","language":"java"}', 92, 20),
    ('service', '订单服务', 'demo:svc:order', 'in_use', 'prod', 95, 'manual',
     '{"service_code":"order-service","owner":"李四","sla_level":"99.95"}', 90, 12),
    ('service', '支付服务', 'demo:svc:payment', 'in_use', 'prod', 93, 'manual',
     '{"service_code":"payment-service","owner":"王五","sla_level":"99.99"}', 88, 26),
    ('service', '库存服务', 'demo:svc:inventory', 'in_use', 'prod', 90, 'manual',
     '{"service_code":"inventory-service","owner":"赵六","sla_level":"99.9"}', 80, 55),
    ('service', '报表服务', 'demo:svc:report', 'in_use', 'prod', 86, 'manual',
     '{"service_code":"report-service","owner":"孙七","sla_level":"99.9"}', 84, 50),

    ('load_balancer', '订单入口 ELB', 'demo:lb:order', 'in_use', 'prod', 91, 'cloud_api',
     '{"lb_id":"lb-order-01","vip":"49.0.1.10","listeners":[{"protocol":"HTTPS","port":443}]}',
     70, 18),
    ('cloud_host', 'order-api-01', 'demo:host:order-01', 'in_use', 'prod', 94, 'cloud_api',
     '{"instance_id":"i-order-01","spec":"c6.2xlarge.2","image":"img-centos-79","status":"running","private_ip":"10.20.30.11","public_ip":"49.0.0.11","zone":"cn-north-4a"}',
     75, 7),
    ('cloud_host', 'order-api-02', 'demo:host:order-02', 'in_use', 'prod', 92, 'cloud_api',
     '{"instance_id":"i-order-02","spec":"c6.2xlarge.2","image":"img-centos-79","status":"running","private_ip":"10.20.30.12","zone":"cn-north-4b"}',
     75, 9),
    ('cloud_host', 'payment-api-01', 'demo:host:payment-01', 'in_use', 'prod', 91, 'cloud_api',
     '{"instance_id":"i-payment-01","spec":"c6.xlarge.2","image":"img-centos-79","status":"running","private_ip":"10.20.31.11","zone":"cn-north-4a"}',
     72, 31),
    ('cloud_host', 'inventory-api-01', 'demo:host:inventory-01', 'in_use', 'prod', 88, 'cloud_api',
     '{"instance_id":"i-inventory-01","spec":"c6.xlarge.2","image":"img-centos-79","status":"running","private_ip":"10.20.32.11","zone":"cn-north-4c"}',
     68, 240),
    ('cloud_host', 'batch-worker-01', 'demo:host:batch-01', 'offline', 'test', 61, 'cloud_api',
     '{"instance_id":"i-batch-01","spec":"c6.large.2","image":"img-centos-79","status":"stopped","private_ip":"10.20.33.11","zone":"cn-north-4a"}',
     40, 1440),

    ('eip', '订单入口 EIP', 'demo:eip:order', 'in_use', 'prod', 90, 'cloud_api',
     '{"eip_id":"eip-order-01","address":"49.0.1.10","bound_to":"lb-order-01"}', 70, 18),
    ('cloud_disk', 'order-data-volume', 'demo:disk:order-01', 'in_use', 'prod', 85, 'cloud_api',
     '{"disk_id":"vol-order-01","size_gb":200,"disk_type":"ssd","mount_point":"/dev/sdb"}', 70, 18),
    ('rds', 'order-mysql', 'demo:rds:order', 'in_use', 'prod', 96, 'cloud_api',
     '{"instance_id":"rds-order-01","engine":"mysql","engine_version":"8.0","spec":"rds.mysql.c6.xlarge","endpoint":"10.20.40.10","port":3306}',
     60, 22),
    ('redis', 'order-cache', 'demo:redis:order', 'in_use', 'prod', 94, 'cloud_api',
     '{"instance_id":"redis-order-01","engine_version":"6.2","spec":"redis.ha.xlarge","endpoint":"10.20.41.10","port":6379}',
     60, 22),

    ('k8s_cluster', 'prod-cce-cluster', 'demo:k8s:cluster', 'in_use', 'prod', 95, 'cloud_api',
     '{"cluster_id":"cce-prod-01","version":"v1.29.3","network_mode":"overlay","node_count":2}',
     55, 60),
    ('k8s_node', 'cce-node-01', 'demo:k8s:node-01', 'in_use', 'prod', 93, 'agent',
     '{"node_name":"cce-node-01","ip":"10.20.50.11","spec":"c6.4xlarge.2","status":"ready"}',
     50, 8),
    ('k8s_node', 'cce-node-02', 'demo:k8s:node-02', 'in_use', 'prod', 91, 'agent',
     '{"node_name":"cce-node-02","ip":"10.20.50.12","spec":"c6.4xlarge.2","status":"ready"}',
     50, 14),
    ('k8s_workload', 'order-api', 'demo:k8s:wl-order', 'in_use', 'prod', 94, 'agent',
     '{"namespace":"order","kind":"Deployment","replicas":3,"image":"registry/order-api:2.4.1"}',
     48, 6),
    ('k8s_workload', 'payment-api', 'demo:k8s:wl-payment', 'in_use', 'prod', 92, 'agent',
     '{"namespace":"payment","kind":"Deployment","replicas":2,"image":"registry/payment-api:1.9.0"}',
     48, 16),
    ('k8s_pod', 'order-api-7d9f', 'demo:k8s:pod-order-1', 'in_use', 'prod', 90, 'agent',
     '{"pod_uid":"pod-order-1","ip":"10.20.60.21","phase":"Running","node_name":"cce-node-01","namespace":"order","kind":"Deployment"}',
     2, 3),
    ('k8s_pod', 'order-api-7d9g', 'demo:k8s:pod-order-2', 'in_use', 'prod', 90, 'agent',
     '{"pod_uid":"pod-order-2","ip":"10.20.60.22","phase":"Running","node_name":"cce-node-02","namespace":"order","kind":"Deployment"}',
     2, 3),
    ('k8s_pod', 'payment-api-5c2a', 'demo:k8s:pod-payment-1', 'in_use', 'prod', 88, 'agent',
     '{"pod_uid":"pod-payment-1","ip":"10.20.60.31","phase":"Running","node_name":"cce-node-02","namespace":"payment","kind":"Deployment"}',
     2, 8),
    ('k8s_service', 'order-svc', 'demo:k8s:svc-order', 'in_use', 'prod', 90, 'agent',
     '{"namespace":"order","service_name":"order-svc","service_type":"ClusterIP","cluster_ip":"10.20.70.10","ports":[{"port":8080}]}',
     40, 20),
    ('k8s_ingress', 'order-ingress', 'demo:k8s:ing-order', 'in_use', 'prod', 88, 'agent',
     '{"namespace":"order","ingress_name":"order-ingress","hosts":["order.example.com"],"service_name":"order-svc"}',
     40, 20),
    ('k8s_pvc', 'order-data', 'demo:k8s:pvc-order', 'in_use', 'prod', 86, 'agent',
     '{"namespace":"order","pvc_name":"order-data","storage_class":"csi-disk","capacity_gb":100,"phase":"Bound"}',
     38, 20)
  ) AS v(type_code, name, uk, status, env, q, src, attrs, age, fresh)
  JOIN ci_type t ON t.code = v.type_code;

INSERT INTO ci_tag (ci_id, key, value)
SELECT c.id, v.key, v.value
  FROM (VALUES
    ('demo:sys:order', 'system', 'order-center'),
    ('demo:sys:order', 'owner', 'li.si'),
    ('demo:sys:payment', 'system', 'payment-center'),
    ('demo:svc:order', 'service', 'order-service'),
    ('demo:svc:order', 'env', 'prod'),
    ('demo:svc:payment', 'service', 'payment-service'),
    ('demo:svc:payment', 'env', 'prod'),
    ('demo:svc:inventory', 'service', 'inventory-service'),
    ('demo:svc:inventory', 'env', 'prod'),
    ('demo:host:order-01', 'service', 'order-service'),
    ('demo:host:order-01', 'env', 'prod'),
    ('demo:host:order-02', 'service', 'order-service'),
    ('demo:host:order-02', 'env', 'prod'),
    ('demo:host:payment-01', 'service', 'payment-service'),
    ('demo:host:payment-01', 'env', 'prod'),
    ('demo:host:inventory-01', 'service', 'inventory-service'),
    ('demo:host:inventory-01', 'env', 'prod'),
    ('demo:host:batch-01', 'service', 'order-service'),
    ('demo:host:batch-01', 'env', 'test'),
    ('demo:rds:order', 'service', 'order-service'),
    ('demo:rds:order', 'env', 'prod'),
    ('demo:redis:order', 'service', 'order-service'),
    ('demo:redis:order', 'env', 'prod'),
    ('demo:k8s:wl-order', 'service', 'order-service'),
    ('demo:k8s:wl-order', 'env', 'prod'),
    ('demo:k8s:pod-order-1', 'service', 'order-service'),
    ('demo:k8s:pod-order-1', 'env', 'prod'),
    ('demo:k8s:pod-order-2', 'service', 'order-service'),
    ('demo:k8s:pod-order-2', 'env', 'prod'),
    ('demo:k8s:wl-payment', 'service', 'payment-service'),
    ('demo:k8s:wl-payment', 'env', 'prod'),
    ('demo:k8s:pod-payment-1', 'service', 'payment-service'),
    ('demo:k8s:pod-payment-1', 'env', 'prod'),
    ('demo:k8s:svc-order', 'service', 'order-service'),
    ('demo:k8s:svc-order', 'env', 'prod'),
    ('demo:k8s:ing-order', 'service', 'order-service'),
    ('demo:k8s:ing-order', 'env', 'prod'),
    ('demo:k8s:pvc-order', 'service', 'order-service'),
    ('demo:k8s:pvc-order', 'env', 'prod')
  ) AS v(uk, key, value)
  JOIN ci c ON c.unique_key = v.uk;

INSERT INTO relation (id, type_id, src_id, dst_id, source, confidence, props, created_by)
SELECT gen_random_uuid(), rt.id, src.id, dst.id, 'demo', 0.99, '{}'::jsonb, 'demo'
  FROM (VALUES
    ('CONTAINS', 'demo:bl:ecommerce', 'demo:sys:order'),
    ('CONTAINS', 'demo:bl:ecommerce', 'demo:sys:payment'),
    ('CONTAINS', 'demo:sys:order', 'demo:mod:order-core'),
    ('CONTAINS', 'demo:mod:order-core', 'demo:app:order'),
    ('CONTAINS', 'demo:app:order', 'demo:svc:order'),
    ('CONTAINS', 'demo:sys:order', 'demo:svc:order'),
    ('CONTAINS', 'demo:sys:order', 'demo:svc:inventory'),
    ('CONTAINS', 'demo:sys:payment', 'demo:svc:payment'),
    ('CONNECTS_TO', 'demo:lb:order', 'demo:host:order-01'),
    ('CONNECTS_TO', 'demo:lb:order', 'demo:host:order-02'),
    ('CONNECTS_TO', 'demo:eip:order', 'demo:lb:order'),
    ('DEPENDS_ON', 'demo:svc:order', 'demo:rds:order'),
    ('DEPENDS_ON', 'demo:svc:order', 'demo:redis:order'),
    ('DEPENDS_ON', 'demo:svc:payment', 'demo:svc:order'),
    ('DEPENDS_ON', 'demo:svc:inventory', 'demo:rds:order'),
    ('RUNS_ON', 'demo:svc:order', 'demo:host:order-01'),
    ('RUNS_ON', 'demo:svc:order', 'demo:host:order-02'),
    ('RUNS_ON', 'demo:svc:payment', 'demo:host:payment-01'),
    ('RUNS_ON', 'demo:svc:inventory', 'demo:host:inventory-01'),
    ('MOUNTS', 'demo:host:order-01', 'demo:disk:order-01'),
    ('CONTAINS', 'demo:k8s:cluster', 'demo:k8s:node-01'),
    ('CONTAINS', 'demo:k8s:cluster', 'demo:k8s:node-02'),
    ('DEPLOYS', 'demo:k8s:wl-order', 'demo:k8s:pod-order-1'),
    ('DEPLOYS', 'demo:k8s:wl-order', 'demo:k8s:pod-order-2'),
    ('DEPLOYS', 'demo:k8s:wl-payment', 'demo:k8s:pod-payment-1'),
    ('RUNS_ON', 'demo:k8s:pod-order-1', 'demo:k8s:node-01'),
    ('RUNS_ON', 'demo:k8s:pod-order-2', 'demo:k8s:node-02'),
    ('RUNS_ON', 'demo:k8s:pod-payment-1', 'demo:k8s:node-02'),
    ('CONNECTS_TO', 'demo:k8s:svc-order', 'demo:k8s:wl-order'),
    ('CONNECTS_TO', 'demo:k8s:ing-order', 'demo:k8s:svc-order'),
    ('MOUNTS', 'demo:k8s:pod-order-1', 'demo:k8s:pvc-order'),
    ('CONNECTS_TO', 'demo:k8s:wl-order', 'demo:rds:order'),
    ('CONNECTS_TO', 'demo:svc:order', 'demo:k8s:svc-order')
  ) AS v(rel_code, src_uk, dst_uk)
  JOIN rel_type rt ON rt.code = v.rel_code
  JOIN ci src ON src.unique_key = v.src_uk
  JOIN ci dst ON dst.unique_key = v.dst_uk;

-- One open field-level conflict so the arbitration console has demo data:
-- two sources disagree on order-api-02's private IP.
INSERT INTO reconcile_conflict (id, ci_id, attr_code, candidates, status)
SELECT gen_random_uuid(), c.id, 'private_ip',
       ('[{"source":"cloud_api","value":"10.20.30.12","confidence":0.95},'
        || '{"source":"agent","value":"10.20.30.212","confidence":0.80}]')::jsonb,
       'open'
  FROM ci c WHERE c.unique_key = 'demo:host:order-02';

ANALYZE ci;
ANALYZE relation;
ANALYZE ci_tag;
COMMIT;

SELECT 'demo_cis' AS metric, count(*) FROM ci WHERE unique_key LIKE 'demo:%'
UNION ALL
SELECT 'demo_relations', count(*) FROM relation
 WHERE src_id IN (SELECT id FROM ci WHERE unique_key LIKE 'demo:%');