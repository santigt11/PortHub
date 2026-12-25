-- One row for each report. body: the cleaned fields as JSON; empty once it was deleted or replaced.
CREATE TABLE reports (
  id TEXT PRIMARY KEY, kind TEXT NOT NULL, port TEXT NOT NULL, model TEXT NOT NULL, made INTEGER NOT NULL,
  state TEXT NOT NULL, -- waiting, deleted, replaced
  body TEXT, sender TEXT, problem TEXT
) WITHOUT ROWID;
CREATE INDEX reports_made ON reports (made);
CREATE INDEX reports_problem ON reports (problem, made);
CREATE INDEX reports_sender ON reports (sender);

-- The same problem from any number of players.
CREATE TABLE problems (
  id TEXT PRIMARY KEY, port TEXT NOT NULL, title TEXT NOT NULL, about TEXT NOT NULL, count INTEGER NOT NULL, first INTEGER NOT NULL, last INTEGER NOT NULL,
  state TEXT NOT NULL DEFAULT 'open', -- open, closed (on GitHub), gone (its issue was deleted there)
  issue INTEGER, trying INTEGER, written_count INTEGER NOT NULL DEFAULT 0, written_at INTEGER NOT NULL DEFAULT 0, closed_at INTEGER, came_back INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;
CREATE INDEX problems_issue ON problems (issue, count);

CREATE TABLE problem_versions (
  problem TEXT NOT NULL, release TEXT NOT NULL, app TEXT NOT NULL, android TEXT NOT NULL, count INTEGER NOT NULL, first INTEGER NOT NULL,
  PRIMARY KEY (problem, release, app, android)
) WITHOUT ROWID;

-- How much one sender sent in an hour. sender: a scrambled network address that's different every day. Deleted after a day.
CREATE TABLE senders (sender TEXT NOT NULL, hour INTEGER NOT NULL, count INTEGER NOT NULL, PRIMARY KEY (sender, hour)) WITHOUT ROWID;
CREATE TABLE days (day TEXT PRIMARY KEY, accepted INTEGER NOT NULL DEFAULT 0, refused INTEGER NOT NULL DEFAULT 0, issues INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID;

-- open: 'yes' takes reports; anything else is the off switch. A new database starts switched off.
CREATE TABLE settings (name TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
INSERT INTO settings (name, value) VALUES ('open', 'no'), ('lease', '0'), ('pause', '0'), ('alerted', '0'), ('trouble', '');
