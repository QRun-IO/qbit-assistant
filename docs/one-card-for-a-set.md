# One confirmation for a set, compact answers, and the output ceiling (design)

Status: built. This note is the design the code follows; where they disagree, the code is right and this note is wrong. It changes
decisions recorded in `docs/actions-and-mcp.md` (sections 2.3, 3.4, 4.4 and 4.5); section 6 lists them.

## 1. What was wrong

A person asked the assistant to delete 29 of 34 records of one table.

1. **Three confirmations, or a job nobody could start.** Through a host's own process, the set was on one card, but the confirmed run
   stopped at the process's own form and again at its review, and each stop needed a new card. Through a table's own bulk delete it was
   one card and then a background job created waiting for the person to start it on its job record, which needs access most people do
   not have. The card said the run was done while the job waited, and after two such jobs the application refused the person's next run.
2. **Bloated answers.** Every tool call attached a full record card and a link, with no limit: 29 records, 29 cards.
3. **Work dropped at the output ceiling.** A reply that stopped at the ceiling of one reply was not read for tool calls, so calls the
   model had completely formed never ran, and the turn still ended `COMPLETE`. A row of data could lower the configured ceiling to anything.
4. **A card for what cannot happen.** A change the person is not permitted to make was proposed and then refused on confirmation; and a
   process run kept nothing of what its records were.

## 2. What does not change

- The signed-in person is the permission boundary. Every call the assistant makes for a run is a spec'd `/qqq/v1` operation, made as the
  person with the confirming request's own session and the `assistant` channel. There is no internal path.
- Every change is confirmed on a card, by the person who was shown it, once (`AssistantStore.decidePendingAction`). Nothing switches that
  off, and no tool can confirm: only `AssistantApi.confirmAction`, the person's own request, reaches `ToolCallService.confirm`.
- A process runs only when `ProcessRunnability` allows it (the host's reviewed list, or a table's own bulk edit and bulk delete).
- No answer without a spending limit in force.

## 3. Part A: one confirmation for a set

### 3.1 The card

`run_process` proposes one pending action. Its card shows:

- the process;
- what every screen of the process says (its help texts), not only the first;
- every input of every form with the value it will have: the value given, or the field's default ("its default");
- the records: how many, a few by name (five; by primary key only when a record has no other name), how they were chosen when by a
  filter, and, on the card itself (`records`), every record of the set by name with a link, for the card to list and scroll;
- "Runs: when you confirm, to its end", and that it comes back only if the process would do something the card does not show.

The stored proposal keeps the set **frozen by primary key and by version**: the records are read as the person when the run is proposed
(`POST /table/{tableName}/query`, at most 500), and one SHA-256 digest is kept over all of them as they were read (`setVersion`, also in
the action's `recordVersion`). It also keeps what the records were, the way a change to one record does, bounded: the count, and a sample
of the first **20** records with their values after the exposure rules of `get_record` (for a bulk edit: the fields that change).

### 3.2 The confirmed run

The run goes through the process's own `init` and `step` operations as the person: what the person's own screen calls, so whatever a
host does to a person's own request for a process, it does to this one. Before `init`, the set is read again as the person and compared
with the digest: a record gone, added to the keys, changed in any value, or no longer readable refuses the run with nothing done.

Then each screen the process reaches is **passed for the person only against the record of what their card displayed**
(`ProcessTools.screenDiffers`, `reviewDiffers`). The stored proposal keeps that record (`screens`): for every screen the card displayed, its
texts, its inputs with the value shown for each, and the inputs shown as left empty. Nothing is assumed about what a card shows.

| The screen | Passed when | Otherwise |
|---|---|---|
| Any screen with something to show | It is on the record. A screen the process reaches that the card did not display (a step outside the process's list of steps, such as one of core's optional steps) is not | Stops; the new card shows the screen as the server read it and why it came back |
| A text, a form | It says exactly the texts recorded for it (a text longer than 2,000 characters is not all on a card), every one of its inputs is on the record, and the value the process has for it now, or its default, is the value the card showed (an input shown as left empty must be empty) | Stops |
| A form of fields to change (bulk edit form) | It is the step the run starts at, or the first screen of a table's own bulk edit | Stops |
| Values to read, a list of records | Never: they did not exist when the card was made | Stops |
| A screen the process changed while it ran (the response's `processMetaDataAdjustment`: other components, another text, a field the metadata does not have, another default or requirement, a redefined field) | Never. It is not the screen the metadata describes, so it can be neither compared with the card nor put on a new one | Stops, and does not go on through the assistant |
| Any screen of a process whose steps are a state machine | Never, when it has something to show: the process chooses its screens as it runs | Stops |
| A review | See below | Stops, with nothing stored; the new card shows what the review says and why |

**The review**, in this order, for every shape of process:

1. The card named a set, and the process counts exactly that many records.
2. The lines the review has *now* are judged, before any step is answered: a warning or an error stops the run. A line that only informs is
   passed for a table's own bulk action (it repeats the card's values) and not for any other process.
3. Only then, and only for core's own streamed process (its review, then core's validate step, then core's execute step:
   `ProcessTools.validatesWithoutStoring`), the assistant asks for the full validation the review offers. That step stores nothing and comes
   back to the review, whose lines are judged again. For no other process is a review answered with "validate": what its next step does is
   not known, and it can be the one that stores.
4. The review is passed only on evidence: lines that are fine and count all of the card's records. A review with no lines says nothing of
   what will happen to the records and is the person's to read.

**A review is a screen too.** Before a review is passed, and before it is answered with "validate", what the review screen has of its own
is held to the same record of what the card displayed as any other screen (`ProcessTools.screenDiffers`): a text the card did not
display, an input the card did not show or whose value is no longer the one the card showed (the process changed an option after the card
was made), a value to read, or records it lists, stops the run with nothing stored. The card to go on with shows the review's inputs with
the values the process holds now and its values to read. The records a review lists are the card's own only for a table's bulk edit or
bulk delete. A count and lines that agree with the card say nothing of an option; they do not pass a review by themselves.

A run whose card named no records always stops at a review: there is nothing on the card the review could be the same as. A card that
validates every record ("validate fully") stops at the review again, as it says.

The values sent are the card's and nothing else: `ProcessControlNames` still refuses any name the process keeps for itself, at the proposal
and again at the confirmation; the review's own switch (`doFullValidation`) is the only value the assistant adds.

**What the card guarantees, and what it does not.** The records of the card are what the process is *sent* (their primary keys), as they
were when the card was made. That the process works on exactly those records rests on the process honouring the keys it is sent: core's
bulk actions do, and a host's own process is on the reviewed list because the host reviewed it. The count at the review is a check on that
(a process that counts other records comes back), not a proof that the same number of records are the same records. Where a review gives no
evidence at all that the run matches the card (no count, or no lines), the run stops. The names a card shows first are in the order the
application returned the records, also when the model named them: which few of a set are named is not the model's to choose. A released
panel draws the card's lines (five names); the whole set is in `records`, which the panel must draw for the person to see every name.

### 3.3 Background jobs

The assistant no longer creates a job (`POST /processes/{processName}/jobs` is not called), and still starts none. When the application
itself hands the work to a durable job (core diverts the storing step of a streamed process over its threshold, 1,000 rows by default, or of
an always-durable process), core creates that job from the person's own request: **the person who confirmed the card is its launcher and
owner.** The run then waits for the job like any working step (15 seconds by default) and reads it as the person (`GET /jobs/{jobId}`):

| The job | The card says | Action |
|---|---|---|
| Finished | "finished as background job N: R rows done" | `EXECUTED` |
| Finished with errors | the same, "with errors", rows done and failed, and the summary's error lines (why) | `EXECUTED` |
| Failed, cancelled | "failed" or "was cancelled", with rows and reasons | `FAILED` |
| Still working after the wait | "was started as background job N and has not finished (running, R rows done)"; never "finished" | `EXECUTED`; `get_run_status` with the job id reads how it ended |
| Created waiting (`AWAITING_CONFIRMATION`) | "did not run", why, and that the job was cancelled and nothing changed | `FAILED` |
| Not readable (the application refuses the person the job, or does not answer), or in a state this version does not know | "was handed to background job N, and its outcome could not be read ... It may be waiting to be started, running or ended"; who can look. Never "running", never "done" | `FAILED` |

Core asks for the read permission of the jobs table on every jobs operation, so a person without it can neither read nor cancel their own
job. The assistant then knows nothing of the job and says exactly that. It does not cancel a job it could not read: the job may be doing the
work the person confirmed. A status check (`get_run_status`) reads only: it reports a job that waits as waiting and cancels nothing.

Whether a job that came through the assistant starts by itself is core's decision, from the host's `assistantAutoStartMaxRows` (0 by
default: never). A job created waiting is not what the person confirmed, and left waiting it counts against the jobs core lets the
assistant have for a person (`assistantMaxActiveJobs`), so two of them block the person. The assistant therefore cancels it, as the person
(`POST /jobs/{jobId}/cancel`, the one job control core allows from this channel, and only to the job's owner), and reports the run as not
done. With core's defaults no run through the assistant is diverted at all: a set is at most 500 records, under the 1,000-row threshold.

Of a job only its state, its counts and its summary lines (status, count, message, redacted, inside the data envelope) are passed on;
never its rows.

### 3.4 Safety argument

The run does at most what the card showed, as the person, or it does nothing:

1. **Who.** Only the person's own confirm request starts a run; the stored action is theirs, claimed once. Every operation is made with
   that request's session, so the application decides each one with the person's permissions as they are then.
2. **Which records.** The run is sent the primary keys of the card, never a filter. The digest over the records makes "the set changed"
   a refusal before anything starts. A proposal without the digest is not run.
3. **Which values.** Only inputs the card showed are sent; names the process keeps for itself are refused twice. A screen whose values
   differ from the card stops the run.
4. **What the process would do.** The review is passed only when it says what the card said, after full validation. Any difference
   returns to the person with nothing stored.
5. **What is passed.** Passing a screen never widens anything: the person's own screen would let them press the same button. The
   assistant presses it only where the card already showed the person everything that button's screen shows.
6. **What is never assumed.** A screen is compared with the record of what the card displayed; a review's lines are judged before any
   step is answered; a job that was not read is not described. Each of these was an assumption in the first version of this change, and an
   independent review proved a run past each (`ProcessCardRecordTest`, `ProcessJobPathTest`).
7. **What cannot be known.** A stored proposal whose card showed less (made before this version) is not run. A change between the last
   read and the process's own write is not detected; the same holds for a change to one record (the UI API has no conditional write).

What the model can do is unchanged: it can only propose. The reversal of "a process that may run as a job is never run through `init`"
removes one defence in depth (core refusing to start an assistant-created job) for the runs a person confirmed; what stands in its place
is that the confirmation is the person's own request and that core still refuses any job start from this channel.

## 4. Part B: no card for what cannot happen

Before a change is proposed, the application is asked, as the person, what it tells their own screens about the table
(`GET /metaData/table/{tableName}`): `insertPermission`, `editPermission`, `deletePermission` and the table's capabilities
(`TablePermissions`). When it says the person may not make that kind of change, nothing is proposed, there is no card, and the person is
told so in plain words. That holds for `create_record`, `update_record`, `delete_record` and for a table's own bulk edit and bulk delete.
A process the person may not run was already never proposed (`hasPermission` of their own process metadata). A record the person cannot
read is refused when an update or a delete is proposed, as before.

The check refuses only what the application says it will refuse. It grants nothing: the confirmed change is still decided by the UI API.

**Not covered, and why.** A record lock of scope WRITE (a person may read the record and not change it) cannot be asked beforehand: core
decides it from the stored record's lock values, which a person's view of the record may not hold, and no `/qqq/v1` operation answers "may
this person change these records" without changing them. Such a change still gets a card and is refused on confirmation (a single
record), or comes back at the review (a set: core validates locks when it validates the records). What core would need is in section 7.

## 5. Parts C and D

### 5.1 Compact output (C)

- An answer shows a record once and at most `maxRecordCardsPerTurn` (3) cards of single records and `maxRecordChipsPerTurn` (8) record
  links; further ones are left out, each step is still listed, and a list of records stays one table. A card that asks for a confirmation
  is never left out. The first time something is left out, the model is told that the answer is full.
- A set is named by label; a primary key is written only when a record has no other name.
- The model's instructions say the same (rules 16 to 19 of the system prompt): one proposal for a set, how many and at most five by name,
  never every record, no ids unless asked, no `get_record` per record of a set.
- The full list is on the confirmation card (`records`), and the person can ask for it.

### 5.2 The output ceiling (D)

- A reply that stopped at the ceiling is read like any other. Its tool calls run, except the ones that cannot be known to be complete:
  the call that is the reply's last part (the model was writing it when it was stopped; a provider can hand it over looking complete) and
  any call whose input a provider could not read. Those never run: each gets an error result that says it was cut off and must be issued
  again, so every call of the reply has its result, in order, and the provider's own state of the reply stays valid.
- The turn then goes on with the next model call, at most `maxOutputContinuations` (2) times per answer. A reply cut off in its text is
  given back to the model with an instruction to go on from where it stopped. Each is a model call like any other: the spending limit,
  the kill switch and the answer's time limit apply.
- When it may not go on, the answer ends `INCOMPLETE`, never `COMPLETE` (the complete calls of the last reply still ran): the person is
  told how many steps were done, how many were cut off and not run, and to say "continue". The unfinished answer stays in the
  conversation, so "continue" goes on from it.
- The ceiling of one reply is what the host configured in code (`models.mainMaxOutputTokens`). A provider's row may lower it, never raise
  it, and never below `minOutputTokensPerRequest` (4,096), or below the configured ceiling when that is lower. The model's row ("Max
  output tokens") follows the same rule. A model that cannot write that much is refused by its provider, visibly, instead of having every
  answer with a tool call cut off; a host that wants such a model lowers the floor in code.

## 6. Decisions of `docs/actions-and-mcp.md` this changes

| There | Now |
|---|---|
| 2.3: a process run is confirmed before it starts and again at a review step | Once, when the review says what the card said; again only when it does not |
| 3.4: several records are one card each; a delete is one record at a time | One card for a set, through the table's bulk action; single-record tools unchanged |
| 4.4 path A, 4.5: a durable-eligible process is created as a job that waits; never run through `init` | Every process runs through `init` and `step`; the assistant creates no job; a job core diverts to is waited for; a waiting one is cancelled |
| 4.5: a run stops at every later screen that has something to show | Only at a screen that shows something the card did not |
| 4.5: the records of a run are fixed by primary key | By primary key and by version |

## 7. What is needed elsewhere

- **Core, for part B:** a spec'd operation that answers, as the person and without writing, whether they may update or delete given
  records (table permission and WRITE-scope record locks, evaluated on the stored records as `ValidateRecordSecurityLockHelper` does).
  Until then a WRITE-scope lock is found at the confirmation or the review, not before the card.
- **A host whose application diverts runs of 500 records or fewer to a job** (a lowered `durableThresholdRows`, or `alwaysDurable` on a
  process the assistant may run): set `DurableJobsMetaData.withAssistantAutoStartMaxRows` to at least the size it wants to run on one
  confirmation. Without it such a run ends as "did not run" (the waiting job is cancelled). No other host needs to change anything.
- **The panel:** a released panel draws the card's lines. Listing `records` on the card (scrolling) and drawing `recordsBefore` is the
  panel's to add; the data is sent.

## 8. Not built

- **The final outcome of a run that was still working when the confirmation stopped waiting is not recorded on its card.** The card says
  "was started and has not finished", never "done". How it ended lives in the memory of the server that started it (a run) or in the job
  (a job), behind `get_run_status`. Recording it on the card needs three things this change does not have: a place on the pending action
  for a reference to the run or the job (a column, so a schema change); a way to read the outcome as the person without their request (a
  later read of the card by the person is the natural moment: the card's read would ask the application as them and store what it
  answered once the run ended); and, for a run in memory, a run that survives a restart, which is core's (a durable job does).

- Not offering `run_process` for a set to a person whose WRITE-scope lock will refuse it (section 7).
