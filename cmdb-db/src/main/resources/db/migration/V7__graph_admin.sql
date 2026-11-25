-- Graph projection administration (rebuild) is an operator action.
INSERT INTO permission (code, name, resource, action) VALUES
  ('graph:admin', '重建图投影', 'graph', 'admin')
ON CONFLICT (code) DO NOTHING;

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM role r
  JOIN permission p ON p.code = 'graph:admin'
 WHERE r.code = 'admin'
ON CONFLICT DO NOTHING;
