# Part 18: Processes and documents

[Guide home](README.md) · Previous: [Part 17, Connecting to real systems](part17-real-systems.md) · Next: [Part 19, People in the loop](part19-people-in-the-loop.md)

Real processes run for days, wait on people and other systems, and change things that must be put back if a later step
fails. The chapters in this part read in order. Chapter 99 decides which steps get an LLM at all; chapter 100 undoes
work safely across systems. Chapter 101 turns real files into clean text for an index, and chapter 102 keeps the index
built from them true to its source. The samples in chapters 99 and 100 run against the fake services of
[Part 17](part17-real-systems.md#the-fake-services); chapters 101 and 102 build their own input files.

```mermaid
flowchart LR
    W["99 hybrid workflow<br/>which steps get a model"] --> S["100 sagas<br/>undo across systems"]
    I["101 ingesting documents<br/>files to clean text"] --> X["102 keeping an index fresh"]
```

---

## 99. Hybrid workflow — `workflow.HybridWorkflow`

```mermaid
flowchart LR
    S(["signed offer"]) --> CA["create_accounts<br/>CODE"]
    CA -->|"failed after 3 attempts"| STOP(["stopped, with reason"])
    CA --> OL["order_laptop<br/>CODE"]
    OL --> AW["await_laptop<br/>WAIT (pause)"]
    AW -->|"not shipped"| AW
    AW -.->|"deadline passed, once"| ES["escalate_to_it<br/>LLM drafts, code sends"]
    AW -->|"shipped"| DP["draft_plan<br/>LLM, template fallback"]
    DP --> MR["manager_review<br/>HUMAN (pause)"]
    MR --> AQ["answer_questions<br/>LLM + retrieval"]
    AQ --> E(["done"])
```

**The idea.** In a dependable process most steps are plain code. The LLM is used only where language or judgement is
needed, and the **workflow engine**, not the model, owns state, deadlines and waiting. The sample makes that split
visible: every step is typed as code, LLM, human or wait, in its Javadoc and in the table printed at the end.

**How the sample does it.**
- **The engine.** A LangGraph4j graph with a `FileSystemSaver` (chapter 43). It is compiled with `interruptBefore` on
  the two steps that wait, `await_laptop` and `manager_review`, so the process stops there and is resumed from its
  checkpoint by whoever owns the clock: a tick, an event, a person. The checkpoint holds the state only (names, ids,
  timestamps, the plan); tokens stay in the `Services` record outside the graph.
- **Code steps.** `create_accounts` creates the new hire's account in the calendar and the task tracker (a `409` for a
  known email returns the existing id, so a rerun finds it); `order_laptop` places the equipment order. Every write
  carries an idempotency key built from the hire's email, so a retry or a rerun after a crash creates nothing twice.
  Bodies are written with their fields in a fixed order: `Map.of` iterates differently in each JVM, and a service
  refuses a known key sent with a different body.
  A `5xx` or network error is retried with full-jitter backoff, at most `CODE_ATTEMPTS = 3`; a `429` is retried after
  its `Retry-After` (up to 60 s); any other `4xx` stops at once. A step that runs out of attempts, or a service that
  answers without an id, **stops the process** with its reason (`stopped: create_accounts failed: ...`).
- **The wait and its deadline.** Each tick resumes `await_laptop`, which asks the warehouse whether the laptop shipped.
  At `LAPTOP_DEADLINE = 3 days` after the order, and not a minute before, it escalates to IT, once: the LLM drafts the
  message (a template if the draft is empty or the call fails), cut to the task tracker's 200-character title limit,
  and code sends it as a task for the IT administrator. Sending is a code step: if it fails, the process stops with
  the reason rather than carrying on with IT never told. If the node reruns after a crash and redrafts the message,
  the service answers `422` for the reused key with a new body; that means the task already exists, so nothing is
  sent twice.
- **LLM steps with fallbacks.** `draft_plan` gets the role and the team documents, escaped inside tags, and must
  return `PLAN:` and 3 to 7 day lines within 2,000 characters; anything else, or a failed call, gives the template plan,
  and the process carries on. `answer_questions` retrieves the team document sharing the most words with each question
  and accepts an answer only if it cites that document as `[doc-id]`; otherwise the hire is told to ask their buddy.
- **The human step.** `manager_review` reads a decision set from outside (`approve`, or `edit: <plan>`); with no
  decision it pauses again. `review` refuses any other decision, and refuses one while no plan is waiting: a decision
  recorded early would approve a plan nobody has read.

**The flow, step by step.** A scripted run (`./mvnw exec:java -Dexec.mainClass=com.learning.agents.workflow.HybridWorkflow`).
The calendar answers `503` once, simulated days pass, the program restarts on day 2 (a new graph reads the
checkpoint directory), and the supplier ships on day 4:

```
Day 0: waiting for the laptop
Day 1: waiting for the laptop
Day 2: the program restarts; a new graph reads the checkpoint
Day 2: waiting for the laptop
Day 3: waiting for the laptop (IT was told)
Day 4: the supplier ships the laptop
Day 4: waiting for the manager (IT was told)
Plan (llm):
  PLAN:
  - Monday: accounts, laptop, meet Morgan and your buddy
  - Tuesday: set up the ledger repository and run ./mvnw verify
  - Wednesday: pair on Ledger Sync; join stand-up at 09:30
  - Thursday: pick a small change with your buddy
  - Friday: ship the change and review the week
The manager approves the plan (simulated)
  Q: What time is stand-up?
  A: Stand-up is at 09:30 [platform-handbook].
  Q: How do I get VPN access?
  A: Ask IT for VPN access after cloning the repository [dev-setup].
  Q: When do I join the on-call rota?
  A: You join the on-call rota after your first month, shadowing first [on-call].
IT tasks: 1
Status: done
  step               kind    duration retries  outcome
  create_accounts    CODE       0 min       1  accounts [calendar=u1, tasks=u1]
  order_laptop       CODE       0 min       0  ordered
  escalate_to_it     LLM        0 min       0  drafted by llm, sent by code to Riley Shaw
  await_laptop       WAIT       4.0 d       0  shipped (after escalation)
  draft_plan         LLM        0 min       0  llm
  manager_review     HUMAN      0 min       0  approved
  answer_questions   LLM        0 min       0  3 answered from documents, 0 fallback
```

**Going deeper.**
- *Who owns time.* The model never decides that three days have passed or that it is time to escalate; the engine reads
  its clock and the deadline is a comparison in code. An LLM asked "is the laptop late?" would be right most of the time,
  which is not good enough for a deadline.
- *Two kinds of failure.* A broken LLM step degrades: a template plan is worse than a tailored one, but the hire still
  gets a plan. A broken code step stops: an account that was not created cannot be papered over, and carrying on would
  hide the problem.
- *Resuming is replaying a node.* After a restart LangGraph4j reruns the node it was about to run. That is why every
  write in a node carries a key: the escalation task, for example, is keyed by the order id.
- *Limits.* Durations of the human and code steps are not measured (they show 0); the step that resumes a wait does not
  handle a process stuck forever (a real engine adds an overall timeout); retrieval is word overlap, not chapter 12's
  index.

**What to look for.** `retries 1` on `create_accounts` (the injected 503); day 2's restart changing nothing; the
escalation on day 3 and not before; `WAIT 4.0 d` in the table; every kind of step in one process.

**Try this.**
- Make the LLM throw and see the template plan and the fallback answers.
- Inject three 503s on `/users` and read the stop reason.
- Ship the laptop on day 2 and see that no escalation is sent.

**In production.** Use a workflow engine with durable timers (Temporal, a database-backed scheduler or LangGraph's
platform), keep the step-kind table as a design document, measure each LLM step against its template, and page a person
when a code step stops the process.

---

## 100. Sagas and compensation — `workflow.SagaWorkflow`

```mermaid
flowchart LR
    R["reserve_stock<br/>undo: release"] --> C["charge_card<br/>undo: refund"]
    C --> B["book_shipping<br/>undo: cancel"]
    B --> M["send_confirmation<br/>(nothing to undo)"]
    M --> OK(["COMPLETED"])
    B -->|"fails"| A{"agent: TRY one<br/>allowed option?<br/>(at most 2)"}
    A -->|"allowed, untried"| B
    A -->|"refused, gave up, limit"| U["compensate in reverse"]
    U -->|"each undo: 3 attempts, backoff"| CP(["COMPENSATED"])
    U -->|"an undo still fails"| NA(["NEEDS_ATTENTION<br/>summary for a person"])
    LOG[("saga log on disk<br/>every transition, synced")] -.- R
    LOG -.- U
```

**The idea.** When a step fails after earlier steps changed other systems, there is no transaction to roll back across
a warehouse, a payment provider and a carrier. A **saga** pairs each step with a **compensating action** and, on
failure, runs the compensations of the finished steps in reverse. Before giving up, the agent may try a bounded
recovery (another carrier), chosen from a list the code allows.

**How the sample does it.**
- **Steps and their undo** (`Step`). Order fulfilment against the fakes: reserve stock (undo: release it), charge the
  card (undo: refund the charge), book shipping with a carrier (undo: cancel the booking), send the confirmation
  (nothing to undo; it is the last step). Every step's key is `<saga id>-<step>[-<option>]` and every compensation's is
  `<saga id>-undo-<step>`, and the fakes treat a repeated key, a second release and a second refund as no-ops, so any
  step or compensation can run twice safely.
- **The saga log** (`SagaLog`). One JSON line per transition (`STARTED`, `DONE` with the resource id, `FAILED`,
  `UNKNOWN`, `RECOVERY`, `COMPENSATING`, `COMPENSATED`, `COMPENSATION_FAILED`, and the saga's own status), appended
  with `SYNC` before the saga moves on. `run()` reads it first: finished steps are skipped, an interrupted step reruns
  with the option and key it had, an interrupted compensation carries on from where it stopped, and a saga that already
  ended just reports. A last line without its newline is a write torn by a crash and is cut off; any other line that is
  not JSON, or a log over 500 lines or 1 MiB, is refused as corrupt.
- **A step that may have happened.** A timeout, a dropped connection, a 5xx other than 503 or a reply that cannot be
  read does not prove the step failed: the charge may have gone through. The step is logged `UNKNOWN`, the saga tries
  no other option (that could book twice) and compensates; compensation first replays the step with the same key, so
  the service returns the first outcome (or does it now), and then undoes it. A replay that is turned away before the
  service looks at its key (401, 403, 408, 425, 429, 503, or a key reused with another body) proves nothing about the
  first run, so it is retried too; only the service's own answer (404, 409, 400 ...) says the step did not happen.
  The same holds for a step rerun after a crash. If the outcome stays unknown after three attempts, the saga stops in
  `NEEDS_ATTENTION` with the step as an open item. The request bodies keep their field order, so a rerun by a new
  process sends the same body under the same key. A step with no undo (the confirmation email) is replayed at once
  instead: if that answers, the saga carries on, and if it still cannot be told, the compensated saga lists it as an
  open item.
- **Bounded recovery by the agent.** When a step with options fails, the model sees the step, the allowed options, what
  was tried and the failure message (flattened to one line, escaped, cut to 200 characters, fenced) and replies `TRY: <option>` or `GIVE UP`. Code
  accepts only an untried option from the list; anything else is **refused** and logged. Each proposal, refused or not,
  counts towards `MAX_RECOVERIES = 2`; then the saga compensates. A step with one option, or none, compensates at once.
- **Compensation that fails.** Each compensation is tried `COMPENSATION_ATTEMPTS = 3` times with full-jitter backoff.
  If it still fails, the saga stops in `NEEDS_ATTENTION` and the result lists the open items for a person: each step
  that is still done or half undone, with its resource id.

**The flow, step by step.** A scripted run (`./mvnw exec:java -Dexec.mainClass=com.learning.agents.workflow.SagaWorkflow`).
The scripted model proposes carrier B when carrier A fails, `drone-express` (not on the list) when carrier B fails, and
gives up otherwise. Run 4 allows carrier C only and makes the refund fail three times:

```
Run 1: everything works
  reserve_stock STARTED
  reserve_stock DONE rsv_1
  charge_card STARTED
  charge_card DONE ch_1
  book_shipping STARTED [carrier-a]
  book_shipping DONE shp_1 [carrier-a]
  send_confirmation STARTED
  send_confirmation DONE msg_1
  saga completed
  => COMPLETED, recoveries 0
Run 2: carrier A is down; the agent proposes carrier B
  reserve_stock STARTED
  reserve_stock DONE rsv_2
  charge_card STARTED
  charge_card DONE ch_2
  book_shipping STARTED [carrier-a]
  book_shipping FAILED [carrier-a]
  book_shipping failed: /shipments answered 503: carrier-a is not taking bookings
  the agent proposes carrier-b
  book_shipping STARTED [carrier-b]
  book_shipping DONE shp_2 [carrier-b]
  send_confirmation STARTED
  send_confirmation DONE msg_2
  saga completed
  => COMPLETED, recoveries 1
Run 3: carriers A and B are down; a proposal outside the list is refused, so the saga compensates
  reserve_stock STARTED
  reserve_stock DONE rsv_3
  charge_card STARTED
  charge_card DONE ch_3
  book_shipping STARTED [carrier-a]
  book_shipping FAILED [carrier-a]
  book_shipping failed: /shipments answered 503: carrier-a is not taking bookings
  the agent proposes carrier-b
  book_shipping STARTED [carrier-b]
  book_shipping FAILED [carrier-b]
  book_shipping failed: /shipments answered 503: carrier-b is not taking bookings
  refused proposal drone-express: not an untried allowed option [carrier-a, carrier-b, carrier-c]
  compensating in reverse
  charge_card COMPENSATING ch_3
  charge_card COMPENSATED ch_3
  reserve_stock COMPENSATING rsv_3
  reserve_stock COMPENSATED rsv_3
  saga compensated
  => COMPENSATED, recoveries 2
Run 4: carrier C is down with no alternative, and the refund fails during compensation
  reserve_stock STARTED
  reserve_stock DONE rsv_4
  charge_card STARTED
  charge_card DONE ch_4
  book_shipping STARTED [carrier-c]
  book_shipping FAILED [carrier-c]
  book_shipping failed: /shipments answered 503: carrier-c is not taking bookings
  compensating in reverse
  charge_card COMPENSATING ch_4
  charge_card COMPENSATION_FAILED ch_4
  compensation of charge_card failed: /charges/ch_4/refund answered 503: try again later (attempt 3 of 3)
  => NEEDS_ATTENTION, recoveries 0
  OPEN: reserve_stock (rsv_4) is done: undo it by hand
  OPEN: charge_card (ch_4) is compensation failed: undo it by hand
Stock FS-LEDGER 97 (of 100: two orders shipped, one still reserved)
Shipments {shp_1=booked, shp_2=booked}
```

**Going deeper.**
- *Why reverse order.* Later steps often depend on earlier ones: you cancel the shipment before refunding the money,
  and release stock last, so a person reading the log mid-way sees a consistent picture.
- *Compensation is not undo.* A refund is a new transaction, not the charge disappearing; the customer sees both.
  Some steps cannot be compensated at all (an email sent), which is why the confirmation is last: the pivot after
  which the saga only goes forward.
- *Why the model's choice is checked.* The failure message comes from another system and could say anything. The
  model may only pick from options the code already trusts; a proposal outside them is refused, not attempted.
- *Limits.* The log is a local file and one process runs a saga at a time (no lock against two runners). Recoveries
  apply to the step that failed, not to earlier steps. The open-item summary is text for a person, not a ticket.

**What to look for.** Run 2's single recovery; run 3's refused proposal and the compensations in reverse; run 4's three
attempts at the refund and the two open items; stock 97 at the end: two orders shipped and one reservation still held,
waiting for the person.

**Try this.**
- Pass `crashAfterCompensations = 1` and run the saga again with a new object: the refund is not repeated.
- Raise `MAX_RECOVERIES` to 3 with all carriers down and count the bookings tried.
- Make the model propose `carrier-a` again after it failed and read why it is refused.

**In production.** Keep the saga log in the database of the service that runs it, with a lock per saga; give each
compensation a human runbook entry; alert on `NEEDS_ATTENTION`; and make every step's API accept idempotency keys before
you put it in a saga.

---

## 101. Ingesting real documents — `ingest.DocumentIngestion`

```mermaid
flowchart LR
    F["files in one folder<br/>(untrusted)"] --> G{"caps: count, size,<br/>regular file, inside root"}
    G -->|"refused"| R[("report")]
    G --> D{"detect type<br/>content, then name"}
    D -->|"unclear"| L["LLM labels it<br/>(list of 3, else rules)"]
    D --> X["extractor per type<br/>PDF / email / Markdown / HTML"]
    L --> X
    X -->|"scan page"| O["OCR if installed,<br/>else flag"]
    X --> C["clean: headers and footers,<br/>quotes, signatures, tags"]
    C --> T["no title? LLM titles it<br/>(flattened, 80 chars)"]
    T --> U{"duplicate?<br/>hash, then shingles"}
    U -->|"yes"| R
    U -->|"no"| I(["indexable documents"])
    I --> R
```

**The idea.** Most RAG quality problems start before the index. A table flattened into one line, a page footer repeated
on every page, a scan that yields no text, or the quoted history of a reply copied into every message all end up as
chunks that match queries and mean nothing. Ingestion is the step that decides what text a document really holds, keeps
the structure that gives it meaning (pages, headings, tables, thread order) and says out loud what it could not handle.

**How the sample does it.**
- **Input and caps** (`Limits`, `DocumentIngestion.ingest`). Every file is untrusted. Only regular files directly under
  the input folder are read: a symbolic link, a directory or a name with a separator is refused, never followed. The
  file count, the size per file (checked before parsing, and the read stops one byte past the cap), the PDF page count
  and the extracted characters are all capped, and each cap shows up in the report instead of silently dropping data.
  A PDF is a compression format too: its streams are inflated in small chunks, once from the raw bytes before the
  parser runs (it decodes some streams while loading) and again before any page is read, and a file whose streams
  decode to more than 64 MB is refused, as is one with a filter chain that cannot be measured (only Flate, with or
  without an ASCII layer before it, can). Streams that claim to be images may decode to four times that. PDFBox's own decoder keeps the whole result in memory, so it cannot be the
  one to measure. An extractor that still runs out of memory or stack refuses that one file, not the batch.
- **One extractor per type** (`Extractor`, `ParsedDocument`). A PDF, an email, a Markdown file and an HTML page each have
  an extractor that returns sections (with page numbers), a table count, metadata (title, author, date) and issues.
- **PDF** (`PdfExtractor`). Text is read page by page. A line among the first or last two lines of more than half the
  pages is a header or footer and is removed (page numbers count as the same line: digits are folded before comparing).
  Table rows are never removed this way: once digits are folded, rows such as `2024 | 120 | 110` look alike on every
  page.
  A wide gap between words marks a table cell, and consecutive tab-separated lines become Markdown rows. When a table
  runs on to the next page, that page's rows get the header row again, so a chunk from page 2 still says what its
  columns are. A page with no text but with an image is marked "needs OCR" and skipped; if a `tesseract` binary is on
  the PATH it is used (fixed arguments, no shell, a timeout that destroys the process and an output cap), otherwise the
  report says so and the page is not rendered at all. A page is rendered within 25 million pixels: a 511-byte PDF can
  declare a page 200 inches square, which at 150 DPI is a 3.6 GB image. The
  difference between "scan" and "blank page" is whether the page holds an image.
- **Email** (`EmailExtractor`). Headers are parsed (folded lines too); quoted lines, the "On ... wrote:" line, the
  signature after `-- ` and "Sent from my phone" are dropped. The subject minus `Re:` and `Fwd:` is the thread key, and
  the thread's files are ordered by their `Date` header, not their file names. At most 500 header lines are read; the
  rest are skipped and reported.
- **Markdown and HTML.** Markdown keeps its front matter and headings (a `#` inside a code fence is not a heading) and
  counts tables. HTML is read as text: tags are stripped, `script`, `style` and comments are dropped with their content
  and links are never fetched. A heading or title that never ends keeps its text and is reported.
- **Where the LLM is used** (`classify`, `title`). Only where rules fail. A file whose type the name and content do not
  show goes to the model with an escaped, fenced, capped one-line excerpt, and its answer must be one of `EMAIL`,
  `MARKDOWN`, `HTML`, else the rules decide. A document with no title gets a model title, flattened and cut to 80
  characters; a failed or empty reply falls back to the first line of text. Both are noted in the report.
- **Duplicates** (`Similarity`). The normalized text (lower case, punctuation folded) is hashed for exact copies; word
  shingles of three words and their overlap (Jaccard, 0.8 or more) find near-duplicates. The later file is flagged and
  not indexed.
- **The report** lists per file the type, pages, characters, tables, whether it was indexed and the issues, then the
  email threads and the totals.

**Run it.**

```bash
./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.ingest.DocumentIngestion
```

The run generates its input into a temporary folder with PDFBox (no binaries in the repository): a three-page report PDF
with a running header and footer and a table split across pages 1 and 2, a two-column PDF, a PDF whose page is an image,
three emails of one thread, a Markdown handbook and a copy with one word changed, a file named `export.dat`, and an
HTML page with no title. The model is scripted (`placeholder()`), so the output is a scripted run, not a measurement.

```

file                 type      pages   chars tables  indexed issues
annual-report.pdf    pdf           3     446      1  yes     -
export.dat           markdown      0      91      0  yes     type from model: markdown
handbook.md          markdown      0     455      1  yes     -
handbook_v2.md       markdown      0     454      1  no      near-duplicate of handbook.md (0.92)
lab-question.eml     email         0      30      0  yes     -
move-notice.eml      email         0      97      0  yes     -
page.html            html          0      76      0  yes     title from model
scan.pdf             pdf           1       0      0  no      needs OCR: page 1 has no text layer (skipped)
thanks.eml           email         0      39      0  yes     -
two-column.pdf       pdf           1     230      0  yes     -
thread "Office move": move-notice.eml -> lab-question.eml -> thanks.eml
8 of 10 files indexed; OCR engine: none
```

**Going deeper.**
- *Why headers go by "most pages".* A line on every page is page furniture; a line on one page is content. With only
  one text page nothing can be called repeated, so nothing is removed. Only the first and last two lines count, so a
  repeated sentence in the middle of the text survives.
- *Why the header row is repeated.* A retrieval chunk is often one page. Without the header, page 2's rows are numbers
  with no column names. The repeat is added only when the page starts with table rows after a table ended the previous
  page, and not twice when the PDF already repeats it.
- *Scans are a decision, not an error.* Indexing an empty string for a scan makes the document look ingested; flagging
  it lets a person or an OCR job pick it up. The OCR engine is injected, so tests never start a process.
- *Why the model's type label is checked.* A file can say anything, including "TYPE: PDF" or instructions to the model.
  Only a label from the fixed list is used; anything else is replaced by the rules, so the file cannot pick its own
  extractor.
- *Limits.* Two-column PDFs are read in the order the file draws them, which is the reading order for most generated
  PDFs and wrong for some; table detection needs clear gaps and misses tables drawn as ruled boxes with tight text.
  Emails are not MIME-decoded (no attachments or encodings), quoting is recognised by `>` and common attribution
  lines only, and duplicate checks compare against files already kept in this run, not an existing index. The extracted
  character cap is applied after a page is read, and a hostile PDF can still cost CPU within the size cap.

**What to look for.** `annual-report.pdf` has 1 table although it spans two pages, and its text holds neither the
running header nor the "Confidential - Page n" footer; `scan.pdf` is reported as needing OCR and is not indexed;
`handbook_v2.md` is flagged as a near-duplicate with a score of 0.92; the thread lists the emails in date order even
though `lab-question.eml` sorts first by name; and only `export.dat` and `page.html` caused model calls.

**Try this.**
- Pass a `Limits` with `maxPages = 2` and read the page-cap issue for the report PDF.
- Pass an `Ocr` that returns text and watch `scan.pdf` become indexable, with an "OCR used" note.
- Change the model's classify reply to `TYPE: PDF` and see the rules take over.
- Lower the near-duplicate threshold in `Similarity` to 0.3 and see which unrelated files get flagged.

**In production.** Run ingestion as a separate job with its own memory and time limit, per-tenant file caps and a quarantine
folder for refused files; keep the report with the index so a missing answer can be traced to a skipped page; run a real
OCR service for scans; keep the chunk's source, page and heading as metadata so answers can cite them.

---

## 102. Keeping an index fresh — `ingest.IncrementalIndexer`

```mermaid
flowchart LR
    SRC[("source folder<br/>.md files")] --> SC["scan<br/>regular files, caps, hash"]
    SC --> PL{"compare with<br/>the manifest"}
    MF[("manifest.json<br/>doc hash, chunk hash + id,<br/>tombstones")] --> PL
    PL -->|"new"| EM["embed"]
    PL -->|"changed chunk"| EM
    PL -->|"same chunk hash"| RE["reuse embedding"]
    PL -->|"renamed, same content"| RE
    PL -->|"deleted"| TB["drop every chunk,<br/>leave a tombstone"]
    EM --> ST[("vector store<br/>by chunk id")]
    RE --> ST
    TB --> ST
    ST --> CK["check<br/>orphans, missing, staleness"]
    SC --> CK
```

**The idea.** An index is a copy of the source, and copies go stale. If a policy changes from 30 to 14 days and the
index still holds the old text, the agent answers confidently and wrongly. The cure is not a nightly full rebuild (it
re-embeds everything, and most of it did not change): keep a **manifest** that records a **content hash** of each
document and a hash and id for each chunk, and on each run do only the work the change needs.

**How the sample does it.**
- **Manifest** (`Manifest`, `DocEntry`, `ChunkEntry`). Per document the SHA-256 of its normalized text (line endings
  and trailing spaces do not count as edits), and per chunk its hash and id (`<document>#<n>`). It is JSON under a
  fixed state folder, written to a temporary file and moved into place atomically, and loaded with a size cap. A
  manifest that is oversize, not JSON or fails validation (bad hashes, ids that do not belong to the document, too many
  chunks, a tombstone without a valid time) is not trusted: the run re-indexes everything and says why in `RunReport.fullReindexReason`.
- **Chunks** are the frontmatter and each `##` section, each prefixed with the document title. A changed document is
  re-chunked and each new chunk takes the embedding of an old chunk with the same hash, so editing one section embeds
  one chunk (`chunksEmbedded`), not the whole file.
- **Deletes and renames.** A document that disappears loses every chunk and leaves a **tombstone** (its hash and the
  time). A new file whose content hash equals a vanished file's is a rename: the chunks are re-keyed to the new id with
  their embeddings and no embedding call happens. Tombstones are capped at 500, the oldest dropped first.
- **Savings** are counted against a full re-index: `saved() = fullReindexCost - chunksEmbedded`, so the first run
  saves nothing and a one-section edit saves almost everything. A wrapping model (`CountingEmbeddings`) counts calls
  and segments independently, so the tests do not trust the indexer's own counts.
- **All embedding happens before anything is changed.** If the model fails halfway the store and manifest stay as they
  were, and the next run repeats the work.
- **Consistency check** (`check()`). Orphan chunks are in the store but not in the manifest; missing chunks are in the
  manifest but not the store, or stored with another text or hash (those are not served, and the next run repairs them); documents missing from the index exist only in the source; documents missing from the
  source are indexed but gone. Answers retrieve only chunks the manifest lists, so an orphan can never be served.
- **Freshness** (`staleFor`). For each document whose source differs from the index, the time since a check first saw
  the difference, from an injected `Clock` (the tests advance a `ManualClock`; nothing sleeps).
- **Safe reading.** Only regular `.md` files under the real source root are read: symlinks, names outside a safe
  pattern and files over 64 KiB are refused (read at most the cap plus one byte), at most 200 files, 50 chunks per
  document and 2000 chunks in all. A refused file is reported by name and reason and is not indexed: an earlier version
  of it is removed, so the index fails closed rather than keeping text nobody can verify. A folder with more than 1000
  entries is refused as a whole (the run throws and changes nothing): files past a listing cap would go unseen, and
  their documents would be deleted without a word.
- **Untrusted text in the prompt.** Retrieved chunks and the question are flattened (control characters), capped,
  escaped with `PromptText.escape` and fenced in `<doc>` tags, and the reply must carry an `ANSWER:` line.

**Run it** (a scripted run on the placeholder model and a hashing-based concept embedding, not a measurement; the demo
copies the shared corpus of 30 documents into a temporary folder):

```text
1. First run: added 30, changed 0, renamed 0, deleted 0, unchanged 0, repaired 0 | embedded 120 chunks in 4 calls, reused 0 | a full re-index would embed 120, saved 0
   Q: How many days do customers have to request a refund?
   A: 30 days from the date of purchase (annual plans).
2. The refund policy file was edited. Stale for: {p-refunds.md=PT2H}
   Before the incremental run: 30 days from the date of purchase (annual plans).
3. Incremental run: added 0, changed 1, renamed 0, deleted 0, unchanged 29, repaired 0 | embedded 1 chunks in 1 calls, reused 3 | a full re-index would embed 120, saved 119
   After: 14 days from the date of purchase (annual plans).
4. Renamed p-travel.md: added 0, changed 0, renamed 1, deleted 0, unchanged 29, repaired 0 | embedded 0 chunks in 0 calls, reused 4 | a full re-index would embed 120, saved 120
   Embedding calls for the rename: 0
5. Deleted p-leave.md: added 0, changed 0, renamed 0, deleted 1, unchanged 29, repaired 0 | embedded 0 chunks in 0 calls, reused 0 | a full re-index would embed 116, saved 116
   Chunks in the store: 120 -> 116; chunks left for p-leave.md: 0; tombstone: true
6. After a leftover chunk was planted: orphans [p-leave.md#0]
```

**Going deeper.**
- *Why hashes of chunks and not just of documents.* A document hash tells you something changed; the chunk hashes tell
  you what, and embedding is the cost that matters (a call to a model per chunk, or a paid API).
- *Why a rename is a special case.* Without it, a renamed file looks like one deletion and one new document, and every
  chunk is embedded again; with it, the same content keeps its vectors. Two copies of one file are not a rename of each
  other: each vanished file pairs with at most one new file.
- *Deletes need a tombstone.* Without one, nothing records that a document used to exist, and an index restored from a
  backup quietly brings a deleted policy back. Here the tombstone is a record in the manifest.
- *Limits.* The vector store is in memory, so after a restart the manifest says what should be there and the first run
  re-embeds every chunk (`repaired` counts the documents). Staleness is measured from the first check that saw the
  difference, not from the moment the file changed, so a rare check under-reports. One process runs the indexer: there
  is no lock against two. The chunker is a simple section splitter, and a chunk that did not change but whose
  neighbour's meaning did (a new "except" clause) is not re-embedded.

**What to look for.** Step 2: the edited policy file is stale for two hours, and the question is still answered with
30 days. Step 3: one chunk embedded, three reused, 119 embeddings saved, and the answer is now 14 days. Step 4: the
rename costs zero embedding calls. Step 5: the deleted document's four chunks leave the store and its tombstone stays.
Step 6: the planted leftover chunk is the only thing the check reports.

**Try this.**
- Edit a second section of the refund policy and check that two chunks are embedded.
- Truncate `manifest.json` in the state folder and read the reason on the next run.
- Replace a file with a symlink to a file outside the source folder and read the refusal.

**In production.** Run the indexer on a schedule and on change events, keep the vector store in a database with the
manifest in the same transaction, alert on `staleFor` over your freshness target and on any orphan, and re-key the
whole index when the embedding model or chunker changes (the hashes then no longer mean the same thing).

---

## Check yourself

Chapter 99:
- Which steps of the onboarding process are code, which LLM, which human and which wait, and why is the deadline check
  not an LLM call?
- What happens when the plan draft is unusable, and what happens when account creation fails three times?
- The program restarts while it waits for the laptop. What carries over, and why is nothing created twice?
- When exactly does the escalation fire, and what stops it firing every day after?

Chapter 100:
- In which order are the compensations run, and why that order?
- The process dies after the refund but before the stock is released. What does the next run do, and why is the refund
  not repeated?
- The model replies `TRY: drone-express`. What happens, and does it count towards the limit?
- The refund fails three times. What state does the saga end in, and what does the person get?

Chapter 101:
- Which lines does the PDF extractor treat as headers and footers, and why does a single-page PDF keep all its lines?
- A table starts on page 1 and ends on page 2. What does the page 2 section look like, and how many tables are counted?
- How does the pipeline tell a scanned page from a blank one, and what happens to each?
- What makes the model's type label usable, and what happens when it answers `TYPE: PDF`?
- Which caps protect the pipeline from a hostile file, and where does each one show up?


Chapter 102:
- A policy file changes one section. What is embedded, what is reused, and what does the agent answer before the run?
- A file is renamed without changing a byte. What happens to its chunks, and how many embedding calls are made?
- A document is deleted. What is left in the store, what is left in the manifest, and why?
- The manifest file is corrupt. What does the next run do, and how do you find out?
- What is an orphan chunk, why can it never be served, and what does the check report for one?

Chapters 99 to 102 together:
- Which steps should never be an LLM call, and how do you undo a step in another system?

**Next:** [Part 19, People in the loop](part19-people-in-the-loop.md): handing work to people and learning from what they decide.
