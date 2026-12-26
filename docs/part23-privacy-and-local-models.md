# Part 23: Privacy and local models

[Guide home](README.md) · Previous: [Part 22, Running agents for many users](part22-running-agents-for-many-users.md)

An agent copies what people tell it into prompts, traces, indexes, caches, memory, eval sets and review queues, and every
copy is a place where personal data can leak or outlive its purpose. This part covers keeping personal data out of
places that do not need it (chapter 115) and finding and removing all of it when a person asks, or when its time is up
(chapter 116). Chapters 117 and 118 on local models follow as their samples are built. Everything runs with scripted
replies and fictional data, and the tests never touch a network.

```mermaid
flowchart LR
    R["115 redacting personal data<br/>detectors, placeholders, vault"] --> I["116 retention, access and deletion<br/>inventory, export, sweep, holds"]
    R -.->|"placeholders and vault mappings<br/>are derived data to delete"| I
    I -.->|"fewer copies means<br/>less to find"| R
```

---

## 115. Redacting personal data — `privacy.PiiRedaction`

```mermaid
flowchart LR
    T["user text"] --> F["working copy<br/>NFKC, ASCII digits, no zero-width,<br/>look-alikes folded"]
    F --> D["rule detectors<br/>email, card + Luhn, IBAN + mod 97,<br/>phone, national ID"]
    T --> L["local model detector<br/>names, addresses (exact substrings only)"]
    D --> S["spans mapped back<br/>to the original text"]
    L --> S
    S --> V["PiiVault<br/>stable placeholders per conversation"]
    V --> M["model prompt, trace, index,<br/>eval case: tokens only"]
    M --> A["model reply with tokens"]
    A --> X{"restore:<br/>owner of the conversation?"}
    X -->|"yes"| U["user sees real values"]
    X -->|"no"| K["tokens stay, denial audited by id"]
```

**The idea.** Most of what an agent stores does not need the real values. A trace needs to show that the same email
appeared twice, not what it was; an eval case needs the shape of the question, not the customer's card. So replace each
personal value with a stable placeholder (`<EMAIL_1>`), keep the mapping in one guarded place, and bring the real value
back only in the reply to the person it belongs to. Everything stored in between holds tokens, so a leak of a trace or an
index leaks nothing, and deleting a person later (chapter 116) has less to find.

**How the sample does it.**
- **Rule detectors** (`PiiRedaction.detect`). Email, phone, card, IBAN and a national ID. A card must pass the **Luhn
  check**, so `4111 1111 1111 1112` is left alone. An IBAN must pass the **mod-97 check**. The national ID is the UK
  National Insurance number format (two letters, six digits, a letter A to D, with the real rules about forbidden
  prefixes such as `BG` and `QQ`); it is an example of how to add a national format, not a claim to cover other countries.
  A phone number is 8 to 15 digits with a plus sign, a separator or at least 10 digits, and ISO dates are left alone.
- **A normalised working copy.** The rules run on a copy of the text in which fullwidth digits and at-signs are ASCII
  (NFKC), digits of other scripts are ASCII digits, every dash is `-`, zero-width and other format characters and
  combining marks are dropped, odd spaces and line separators become spaces and newlines, and a short table of Cyrillic
  and Greek look-alike letters becomes Latin. Each found span is mapped back to offsets in the **original** text, so the
  original, with its odd characters inside, is what is replaced. Card, phone and IBAN values may have up to two spaces,
  dots, dashes, brackets or line breaks between characters, so a value split over two lines is still found.
- **A local-model detector** for names and street addresses, which rules cannot do. It takes a `Function<String, String>`
  (run it on the local model so the text does not leave the machine). Its reply is untrusted: each line must be
  `PERSON|<text>` or `ADDRESS|<text>`, and the text must be an exact, whole-word substring of the input. Anything else
  is ignored and counted (`ignoredModelLines`). If the model fails, the rules still run.
- **`PiiVault`** keeps the mapping per conversation. The same value gets the same placeholder inside a conversation and a
  different one in another. Restoring runs an **access check** first (by default only the conversation's owner); a denied
  request gets the text back unchanged, and the audit holds the conversation id, the requester id and a count, never a
  value. Only placeholders the vault issued for that conversation are restored. A user who types `<EMAIL_1>` gets
  nothing, because typed look-alikes are rewritten to `&lt;EMAIL_1&gt;` on the way in, and a token from another
  conversation is unknown here. The vault is bounded (1,000 conversations, 200 values each, 1,000 audit entries); past a
  cap the value is still removed from the text, as `<EMAIL_UNSTORED>`, which cannot be restored.
- **Placement.** `redact` is what you call before a model prompt, `traceEntry` stores only redacted text,
  and `evalFeedback` builds a `FeedbackToEvals.Feedback` (chapter 109) from redacted text, so a case file never holds a raw
  value. Index the redacted text too.
- **Measurement** (`PiiEvaluation`). 30 labelled sentences; a detection is correct if its type and exact text equal a
  label. Precision is correct detections over all detections, recall is correct detections over all labels, and both are 0
  when the denominator is 0.

**Run it.** The detector replies below are scripted (one name is missed on purpose and one word is flagged by mistake),
so this is a demonstration of the arithmetic, not a measurement of any model:

```bash
./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.privacy.PiiRedaction
```

```
PII redaction (scripted detector replies, not a measurement of any model)

The user wrote:  Hi, I am Priya Raman. My email is priya.raman@fernhill.example and card 4111 1111 1111 1111 was charged twice. I live at 14 Elm Street, Leeds.
The model saw:   Hi, I am <PERSON_1>. My email is <EMAIL_1> and card <CARD_1> was charged twice. I live at <ADDRESS_1>.
The trace holds: Hi, I am <PERSON_1>. My email is <EMAIL_1> and card <CARD_1> was charged twice. I live at <ADDRESS_1>.
The user sees:   Thanks Priya Raman. I will refund the card ending 1111 and write to priya.raman@fernhill.example.
Another user:    Thanks <PERSON_1>. I will refund the card ending 1111 and write to <EMAIL_1>.
Vault audit:     2 entries (ids and counts)

Rules only, on 30 labelled sentences:
type         precision  recall
EMAIL             1.00    1.00
PHONE             1.00    1.00
CARD              1.00    1.00
IBAN              1.00    1.00
NATIONAL_ID       1.00    1.00
PERSON            0.00    0.00
ADDRESS           0.00    0.00
  #20 PERSON missed: Priya Raman
  ...

Rules plus the scripted model detector:
type         precision  recall
...
PERSON            0.83    0.83
ADDRESS           1.00    1.00
  #23 PERSON missed: Wei Ling Soo
  #24 PERSON false alarm: Mercury
```

(The listing is shortened; the real run prints every miss.) The rules score 1.00 on the five formats because the
sentences were written for them; that says the rules do what they are written to do, not that they find every real
value. Names and addresses are where rules fail (recall 0.00), and the model detector gets them back at the price of a
miss and a false alarm, which is why it is a second layer and not a replacement.

**Going deeper.**
- *Why detect on a normalised copy and redact the original.* If you normalise the text and redact the copy, the stored
  text has silently changed. Mapping spans back keeps the user's text as written and still catches `4111` written with a
  zero-width space in the middle.
- *Why the model's reply is checked against the input.* A model told to "list the names" can invent one, or follow an
  instruction hidden in the message. A value that is not a whole-word substring of the input is ignored, so the worst a
  model can do is redact a word that is not a name or miss one.
- *Why a typed placeholder is neutralised.* Otherwise a user could type `<EMAIL_1>` and have the restore step turn it
  into whatever the conversation's first email was. The access check and the per-conversation lookup are two more locks.
- *Why input over 20,000 characters is refused.* Scanning part of a text and storing the rest unredacted would be worse
  than saying no. The hand-written digit and IBAN scanners and the bounded patterns keep the work linear.
- *Limits.* Values in words ("four one one one"), spelled out ("alice at example dot com"), URL-encoded (`%40`) or in
  base64 are not detected; decode before redacting if your inputs can contain them. The look-alike table is short. A
  Luhn-valid 13 to 19 digit number is treated as a card even when it is an order number. An 8 or 9 digit run with no
  separator is not a phone. Only one national ID format is covered. Two numbers separated by a single space can merge into
  one long run; the scanner tries the longest valid card prefix first, but a number that is not valid as a card stays.
  The vault is in memory; a real one is an encrypted store with its own retention.

**What to look for.** The same text three ways: the model and the trace see only tokens, the owner sees real values, and
another user gets tokens back; rules at 1.00 on the formats they were written for and 0.00 on names; and one miss and
one false alarm from the scripted model that keep its numbers below 1.00.

**Try this.**
- Add a sentence with a card number split over two lines and see it detected; then put a `%` escape in the middle and
  see the limit.
- Make the access check accept a `privacy-officer` role and look at the audit lines.
- Change the scripted model so it replies with a name that is not in the text and watch `ignoredModelLines` count it.

**In production.** Redact at the edge, before anything is written, and keep the vault in its own store with its own
access log and retention. Test with the nastiest inputs you can find, because attackers and careless users produce them.
Run the evaluation on real, labelled, consented samples and watch recall, not only precision: a missed value is the
expensive error.

---

## 116. Retention, access and deletion — `privacy.RetentionAndDeletion`

```mermaid
flowchart LR
    I["data inventory<br/>store, finder, retention"] --> X["access request<br/>one JSON file by store"]
    I --> D["deletion request<br/>every store, derived copies too"]
    H["legal hold<br/>per record, with a reason"] -.->|"pauses"| D
    H -.->|"pauses"| R
    D --> S["verification sweep<br/>identifiers, normalised forms,<br/>placeholders, unregistered copies"]
    I --> R["retention job<br/>injected clock"]
    D --> A["audit trail<br/>ids, counts, reasons, no content"]
    R --> A
    X --> A
```

**The idea.** When someone asks "what do you hold about me?" or "delete me", the hard part is not the delete call. It is
knowing every place the data went. An agent copies a message into a session, a trace, an embedding row, a cache entry, a
memory fact, an eval case, a review item, a recorded cassette and, with chapter 115, a placeholder mapping. A store that
nobody wrote down is a store nobody deletes from. So each store registers in a **data inventory**: what it is, how it
finds one person's records, and how long it may keep them. The same inventory drives the access request, the deletion
request and the scheduled clean-up, and a **sweep** afterwards checks that the promise held.

**How the sample does it.**
- **`DataStore`** is the interface every store implements: `name`, `retention` (empty means until deleted), `derived`,
  `find(userId)`, `all()` and `delete(recordId)`. Two stores are real classes behind thin adapters: `SessionDataStore`
  wraps the `SessionStore` of example 78 (its own `find` and `delete`) and `VaultDataStore` wraps chapter 115's `PiiVault`
  (find by owner, delete a conversation's mapping). The others are `StandInStore`s that say which earlier example they
  stand for (the vector index of example 70, the semantic cache of chapter 32, memory facts, eval cases, review items,
  cassettes), because those classes keep records inside and have no per-user find or delete method. Retention periods:
  sessions 90 days, traces 30, embedding rows 90 (a choice: they follow their source documents), cache 7, review items 1
  year, cassettes 30, vault mappings 90 (a choice, like sessions), memory facts and eval cases until deleted.
- **Access request** (`export`). One JSON file, `export-<userId>.json`, grouped by store. The user id must match
  `[a-z0-9][a-z0-9_-]{1,39}`, so no path ever comes from user input; the file is written to a temporary file and moved
  into place atomically under a fixed root, and a symbolic link at the target is refused. Each record shows its id, kind,
  time, whether a legal hold keeps it, and its text (cut at 2,000 characters; at most 10,000 records per store, with a
  `truncated` flag).
- **Deletion request** (`delete`). Delete the user's records from every store, then sweep. The sweep searches every
  store, and any unregistered copy you pass in, for the identifiers you give (an email, a phone number, a name), for the
  real values behind the user's placeholders (read from the vault before it is deleted), for **normalised forms** of each
  (NFKC, case, spaces, dots and dashes, zero-width characters, so `A.L.I.C.E @ x . y` still matches) and for the user's
  **placeholders**, which count only in records of the user's own conversation, because `<EMAIL_1>` is a different value in
  every conversation. An identifier with fewer than 4 letters or digits is refused: it would match everything. The sweep
  cannot delete an unregistered copy, only report it; that is its job.
- **Legal hold** (`placeHold`). A hold on one record pauses its deletion, by a request and by the retention job alike, and
  the hold's reason goes in the audit. A held record is reported as kept, not as a leftover, and the person is not reported
  gone (`nothingLeft` is false) until it is released. The reason must be plain text, so an email address or a name cannot
  be smuggled into the audit through it.
- **Retention job** (`runRetention`). On an injected clock, delete every record whose age is at least its store's
  retention: a record exactly 7 days old is deleted from a 7-day cache, one second younger is kept. At most 10,000
  records per store are looked at in one run, and the rest are counted.
- **Audit trail.** Every export, deletion, hold and retention run writes an entry with the time, the action, the store, the
  record ids, a count and the reason, and never the deleted content (the test searches the audit for the email, the name
  and the card number). Record ids are checked to be plain ids so they cannot carry content. Deleting twice is harmless:
  the second request finds nothing, says so and writes nothing.

**Run it.** There is no model in this sample, so there is no placeholder LLM: the data is seeded and the run is about
stores, not replies. Session ids are random, so that one id changes from run to run:

```bash
./mvnw -q exec:java -Dexec.mainClass=com.learning.agents.privacy.RetentionAndDeletion
```

```

Data inventory (store, retention, kind, stands for)
  sessions         90 days        primary  SessionStore (example 78)
  traces           30 days        primary  ConfigRollout traces (example 80)
  vector-index     90 days        derived  IncrementalIndexer rows (example 70)
  memory-facts     until deleted  derived  FactStore (example 60)
  semantic-cache   7 days         derived  SemanticCache (chapter 32)
  eval-cases       until deleted  derived  FeedbackToEvals (example 77)
  review-items     365 days       primary  ReviewQueue (example 75)
  cassettes        30 days        derived  RecordReplayLlm (example 10)
  pii-vault        90 days        derived  PiiVault (example 83)

Access request: 1726 bytes written to export-alice.json
Legal hold placed on review-items/review-1

Deletion for alice: 8 records deleted
  sessions: 1
  traces: 1
  vector-index: 1
  memory-facts: 1
  semantic-cache: 1
  eval-cases: 1
  review-items: 0
  cassettes: 1
  pii-vault: 1
Kept by legal hold: [review-items/review-1]
Sweep leftovers:
  backup-copy/row-7 (identifier)
Second request: 0 deleted, held [review-items/review-1]

Retention after 31 days: {sessions=0, traces=1, vector-index=0, semantic-cache=0, review-items=0, cassettes=0, pii-vault=0}, held []

Audit trail (ids and counts, no content):
  AuditEntry[at=2026-03-02T09:00:00Z, action=export, store=-, userId=alice, recordIds=[], count=9, reason=access-request]
  AuditEntry[at=2026-03-02T09:00:00Z, action=hold-placed, store=review-items, userId=-, recordIds=[review-1], count=1, reason=Open dispute 4471 under legal review]
  AuditEntry[at=2026-03-02T09:00:00Z, action=delete, store=sessions, userId=alice, recordIds=[d0ca9db1f58488e42d0e49c05e01502c], count=1, reason=user-request]
  ... (one "delete" line per store, then "kept-by-hold" lines)
  AuditEntry[at=2026-03-02T09:00:00Z, action=kept-by-hold, store=review-items, userId=alice, recordIds=[review-1], count=1, reason=Open dispute 4471 under legal review]
  AuditEntry[at=2026-04-02T09:00:00Z, action=retention-delete, store=traces, userId=-, recordIds=[trace-2], count=1, reason=retention]
```

**Going deeper.**
- *Why derived data is the hard part.* The session is easy to find. The embedding row, the cache entry and the eval case
  hold a copy or a transform of the same words under another key. Chapter 115 helps twice: derived stores that hold
  placeholders hold nothing to leak, and the vault's own mappings are what let the sweep search for the values.
- *Why the sweep is separate from the delete.* Deleting what the inventory finds proves nothing about what the inventory
  missed. The planted `backup-copy` is not registered, so only the sweep can see it, and in the run it does.
- *Why holds are checked inside the service.* If the retention job and the deletion request each tested holds on their
  own, the next job added would forget to. Both go through one private check, and a test shows a held record surviving
  both. Stores can still be called directly, so a hold binds the code that goes through the service, not a person with
  database access.
- *Why the audit stores ids.* An audit trail that quotes what it deleted is itself a copy of the data. Ids and counts are
  enough to show that a deletion happened and what was touched.
- *Limits.* The stand-in stores are in memory and have none of the real classes' behaviour. Backups, logs and anything
  outside the inventory are out of reach, and the sweep only finds what its identifiers describe: a person written
  about by name only, or an identifier you did not give, is not found. Normalisation covers case, width, separators and
  invisible characters, not typos or other spellings of a name. A real service also needs to prove who is asking (service
  authentication is outside this sample), to answer within a legal deadline, and to tell downstream processors.

**What to look for.** `review-items: 0` with `Kept by legal hold` naming the one record the hold kept; the second request
deleting nothing; the sweep listing `backup-copy/row-7`, the one copy the inventory did not know; the retention run
deleting only the 30-day trace of another user after 31 days; and no email, name or card number anywhere in the audit.

**Try this.**
- Remove the hold line from `main` and see `review-items: 1` and an empty `Kept by legal hold`.
- Register the backup as a store and delete again: its row has no user id, so `find` returns nothing and only the sweep
  reports it. What would have to be true of a store for the deletion itself to reach that row?
- Change a retention period to 1 day and watch which records the job deletes.

**In production.** Put the inventory in code review: a new store that does not register is a failed review. Give every
store a deletion that is tested against a seeded person, and run the sweep as a scheduled job as well as after each
deletion. Keep the audit in append-only storage, tell the person what you could not delete and why, and decide in advance
who may place and lift a hold.

---

## Check yourself

Chapter 115:
- Why does the sample detect on a normalised copy but replace in the original text?
- A model detector replies `PERSON|Alex Smith` and the input never contained that name. What happens, and why?
- A user types `<EMAIL_1>` in their message. Why can they not get someone else's email back?
- What is the difference between a denied restore and a restore of an unknown placeholder, and what does the audit hold
  for each?
- Which kinds of encoded personal data does the sample not find, and what would you do about each?
- The rules score precision 1.00 and recall 1.00 on five types. Why is that not evidence they find every real value?

Chapter 116:
- Why does each store register a way to find a user's records, and what happens to a store that is not registered?
- Which stores hold derived copies in the sample, and how does chapter 115's vault help the sweep find them?
- A record is exactly as old as its store's retention. Is it deleted, and why does the boundary matter?
- A legal hold is on one record and a deletion request arrives. What does the report say, what does the audit hold, and
  can the retention job delete the record anyway?
- Why is a placeholder such as `<EMAIL_1>` only searched for in the user's own conversations?
- What would you search for if the person asked you to delete everything and gave only a name, and what is the limit?

