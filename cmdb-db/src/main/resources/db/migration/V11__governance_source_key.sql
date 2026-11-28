-- Governance task dedupe for reconciliation discrepancies (M2-3).
-- Tasks derived from quality issues already dedupe on issue_id; reconcile
-- differences have no issue and are keyed by account/region/type/resource/kind
-- so a daily reconcile does not spawn a task per run.

ALTER TABLE governance_task ADD COLUMN source_key VARCHAR(192);

CREATE UNIQUE INDEX uq_task_source_open ON governance_task(source_key)
  WHERE source_key IS NOT NULL AND status NOT IN ('closed', 'ignored');

COMMENT ON COLUMN governance_task.source_key IS
  '外部去重键，如 reconcile:<account>:<region>:<type>:<resource>:<missing|extra>';