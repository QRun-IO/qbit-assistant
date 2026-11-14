-- liquibase formatted sql

-- qbit-assistant: writes follow the signed-in person's own permissions.
--
-- From this release the assistant may propose any change the signed-in person
-- may make themselves, on every table, with no settings row: that default is
-- declared in code (AssistantQBitConfig.withDefaultTableAccess, READ_WRITE),
-- and an assistant_data_access row can only narrow it. A READ row therefore
-- now means "the assistant never proposes a change to this table".
--
-- The retired table action "Add rows for every table" wrote the OLD default
-- out as rows: one READ row per table that had none. Left in place, every one
-- of them would now be read as an administrator's restriction and writes would
-- stay off on those tables. This changeset removes those rows, and only those:
-- rows of type TABLE, mode READ, that still carry the action's fixed note and
-- were never changed after the action wrote them.
--
-- Include it from the host's master changelog, once, after the changesets that
-- create the assistant_* tables:
--
--   - include: { file: db/liquibase/qbit-assistant/assistant-data-access-follow-user.changelog.sql }
--
-- What it never touches:
--   * a row an administrator wrote (no note, or another note);
--   * a row an administrator changed after the action wrote it (its mode, its
--     note, or anything else: its modify date moved);
--   * a NONE or READ_WRITE row, and every PROCESS row.
-- Every row it leaves keeps its meaning and now reads as a restriction. The
-- direction of any mistake is the safe one: a row wrongly kept leaves a table
-- read-only for the assistant, which an administrator can see on
-- Assistant > Data Access and delete.
--
-- "Never changed" is read from the dates: the application sets a row's create
-- date and modify date in the same insert, a few microseconds apart, and moves
-- the modify date on every later save. A row whose modify date is less than one
-- second after its create date was not edited by a person.
--
-- Rules for this file, as for the starter defaults:
--   * rollback is empty: a deleted row carried no decision of an administrator,
--     and restoring it would switch writes off again;
--   * portable SQL (PostgreSQL and H2);
--   * a precondition on the table, so a host that has not created it yet simply
--     skips the changeset (MARK_RAN).
-- DataAccessFollowUserChangelogTest runs this file twice against a fresh schema
-- and against a schema that holds written-out and hand-written rows.

-- changeset qbit-assistant:data-access-follow-user-1
-- preconditions onFail:MARK_RAN onError:MARK_RAN
-- precondition-sql-check expectedResult:0 SELECT COUNT(*) FROM assistant_data_access WHERE 1 = 0
-- comment: Remove the unedited READ rows written by the retired action "Add rows for every table", so tables follow the code default (the signed-in person's own permissions). Rows an administrator wrote or changed are kept and now read as restrictions.
DELETE FROM assistant_data_access
WHERE object_type = 'TABLE'
  AND mode = 'READ'
  AND notes = 'Added by ''Add rows for every table'': the assistant''s default for this table. The user''s own permissions still apply.'
  AND create_date IS NOT NULL
  AND modify_date IS NOT NULL
  AND modify_date < create_date + INTERVAL '1' SECOND;
-- rollback empty
