-- Governance loop (M2-3): quality issue -> task -> assign -> fix -> verify ->
-- close, plus the event trail used by the console timeline and SLA metrics.
--
-- Task status machine (API design 2.3):
--   open -> assigned -> fixed -> verified -> closed
--     |        |          |          |
--     +--------+----------+----------+-> ignored
--   verified --(review failed)--> open

CREATE TABLE governance_task (
  id          UUID PRIMARY KEY,
  issue_id    UUID REFERENCES quality_issue(id) ON DELETE SET NULL,
  ci_id       UUID,
  title       VARCHAR(256) NOT NULL,
  description TEXT,
  assignee    VARCHAR(128),
  status      VARCHAR(16)  NOT NULL DEFAULT 'open',   -- open/assigned/fixed/verified/closed/ignored
  priority    VARCHAR(8)   NOT NULL DEFAULT 'P2',     -- P0/P1/P2/P3
  due_at      TIMESTAMPTZ,
  closed_at   TIMESTAMPTZ,
  comment     TEXT,
  created_by  VARCHAR(128),
  created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
  CONSTRAINT governance_task_priority_ck CHECK (priority IN ('P0', 'P1', 'P2', 'P3')),
  CONSTRAINT governance_task_status_ck CHECK (
    status IN ('open', 'assigned', 'fixed', 'verified', 'closed', 'ignored'))
);
CREATE INDEX idx_task_assignee ON governance_task(assignee, status);
CREATE INDEX idx_task_status    ON governance_task(status, due_at);
CREATE INDEX idx_task_ci        ON governance_task(ci_id);
-- One *open* task per issue: repeated quality runs or repeated "convert" clicks
-- must not spawn duplicates.
CREATE UNIQUE INDEX uq_task_issue_open ON governance_task(issue_id)
  WHERE issue_id IS NOT NULL AND status NOT IN ('closed', 'ignored');

CREATE TABLE governance_task_event (
  id         BIGSERIAL PRIMARY KEY,
  task_id    UUID        NOT NULL REFERENCES governance_task(id) ON DELETE CASCADE,
  action     VARCHAR(24) NOT NULL,      -- create/assign/fix/verify/close/ignore/reopen
  from_status VARCHAR(16),
  to_status  VARCHAR(16) NOT NULL,
  actor      VARCHAR(128),
  comment    TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_task_event_task ON governance_task_event(task_id, id);

-- Governance endpoints use the quality scopes (design: /governance/tasks ->
-- quality:read, close -> quality:write), so no new permission rows are needed.
-- This migration only documents the intent.

COMMENT ON TABLE governance_task IS
  '治理任务：由质量问题或冲突衍生，按 open->assigned->fixed->verified->closed 流转';
COMMENT ON TABLE governance_task_event IS '治理任务流转事件（时间线 / 审计补充）';