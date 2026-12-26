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

## Check yourself

Chapter 115:
- Why does the sample detect on a normalised copy but replace in the original text?
- A model detector replies `PERSON|Alex Smith` and the input never contained that name. What happens, and why?
- A user types `<EMAIL_1>` in their message. Why can they not get someone else's email back?
- What is the difference between a denied restore and a restore of an unknown placeholder, and what does the audit hold
  for each?
- Which kinds of encoded personal data does the sample not find, and what would you do about each?
- The rules score precision 1.00 and recall 1.00 on five types. Why is that not evidence they find every real value?
