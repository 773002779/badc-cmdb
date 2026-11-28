-- Service catalogue permissions (M2-4).
INSERT INTO permission (code, name, resource, action) VALUES
  ('svc:read',  '查看服务', 'service', 'read'),
  ('svc:write', '维护服务', 'service', 'write')
ON CONFLICT (code) DO NOTHING;

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM role r
  JOIN permission p ON p.code IN ('svc:read', 'svc:write')
 WHERE r.code = 'admin'
    OR (r.code = 'maintainer' AND p.code IN ('svc:read', 'svc:write'))
    OR (r.code = 'viewer' AND p.code = 'svc:read')
ON CONFLICT DO NOTHING;
