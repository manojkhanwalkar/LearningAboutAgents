# Part 2 — Making one call dependable

[Guide home](README.md) · Previous: [Part 1, foundations](part1-foundations.md) · Next:
[Part 3, workflow patterns](part3-workflows.md)

Every bigger pattern in this guide is built from single model calls, so it pays to make one call trustworthy first.
A single call can go wrong in four places, and each chapter here guards at least one of them:

```mermaid
flowchart LR
    IN["User input"] -->|"13. guardrails:<br/>check and fence it"| P["Prompt"]
    CTX["What the model should know<br/>11. memory · 12. documents"] --> P
    P --> M(("Model"))
    M --> R["Reply"]
    R -->|"10. parse and validate,<br/>repair if wrong"| D["Data your code uses"]
    R -->|"13. check before<br/>the user sees it"| U["User"]
    M -. "14. ask several times,<br/>vote" .-> R
```

- **What goes in** (chapter 13): reject or clean bad input before it costs a call, and fence untrusted text so it
  reads as data.
- **What the model knows** (chapters 11 and 12): the model only knows what is in the prompt, so decide what to
  resend (memory) and what to look up (retrieval).
- **What comes out** (chapters 10 and 13): parse the reply into data, validate it in code, repair or block it.
- **How sure you are** (chapter 14): one sample can be wrong; several samples that agree are more likely right.

**Read in this order: 10 → 13 → 11 → 12, then 14.** The theme throughout: the model proposes and code decides
(see [core ideas](core-ideas.md), idea 6).

---

## 10. Structured output — `chat.StructuredOutputAgent`

**The idea.** Code needs data, not prose, so ask the model for JSON matching a schema, parse it into a typed
object, and *validate* it. When validation fails, send the exact error back and let the model repair its answer.

**How the sample does it.**
- The prompt gives the schema for `ReviewSummary(product, rating 1–5, sentiment)`.
- `stripFences` keeps only the outermost `{...}`, which drops the Markdown fences models love to add and any prose
  around the JSON.
- `parse` uses a strict Jackson mapper (no float-to-int, no string-to-number coercion), so `4.9` or `"5"` fails
  instead of slipping through, and then checks each field's range.
- On failure, the repair prompt repeats the **whole task**: the model is stateless, so without the original review
  it would have nothing to fix from. It also adds the error and the bad reply.
- `MAX_ATTEMPTS` is 3.

**The flow, step by step.**
With the default review ("Bought the TrailRunner 2 shoes last month. Super comfy on long runs, though the laces keep
coming undone."):

1. The prompt gives the schema (`product` string, `rating` integer 1–5, `sentiment` one of three words) and the
   review, and asks for JSON only.
2. The model replies with a fenced block: `{"product": "TrailRunner 2 shoes", "rating": 8, ...}`.
3. `stripFences` keeps only the `{...}`. Jackson parses it into a `ReviewSummary`; the range check fails:
   `"rating" must be between 1 and 5, got 8`.
4. The repair prompt is the whole original task, plus "Your previous reply was invalid: ...", plus the bad reply.
5. The model replies with `"rating": 4`. It parses and validates, so the loop stops and prints the typed object.

If three attempts all failed, the result would be empty, and the caller would have to decide what to do. The code
never passes on unvalidated data.

**Going deeper.**
- *Why models break JSON.* The model writes one token at a time with no parser checking it. Its training is full of
  chat answers that wrap code in fences and add a friendly sentence. Long, nested output gives it more chances to
  slip on a quote or a comma.
- *Constrained decoding.* Ollama's JSON-schema mode masks, at every step, the tokens that would make the output
  invalid. The output is then well-formed, unless the token limit cuts the reply off mid-object. It still can't make the *values* right. Forcing the format from
  the first token can also cut short the model's reasoning, which is why some designs let it think in prose first
  and emit JSON last.
- *Why strict parsing.* Lenient coercion (`"5"` → 5, 4.9 → 4) hides the fact that the model was confused. Failing
  loudly and asking for a repair surfaces it, and the precise error message gives the repair a target.
- *The schema is a contract.* Everything after the parser can trust the record's types and ranges. Validation is the
  boundary where untrusted model text becomes trusted data.

**What to look for.** Attempt 1 has `"rating": 8`. Attempt 2 is the corrected JSON, followed by the parsed record.

**Try this.**
- Add a `pros` list field.
- Feed it a review in another language.

**In production.**
- Ollama can constrain the output to a JSON schema, and LangChain4j AI Services can return records directly. Use
  them when your model supports them, and still validate the values, because valid JSON can hold wrong values.

---

## 13. Guardrails — `chat.GuardrailsAgent`

**The idea.** Checks in plain code, before and after the model. *Input* guardrails reject a request before it costs
a call. *Output* guardrails inspect the reply before the user sees it.

**How the sample does it.**
- **Input checks:** a length cap (`MAX_INPUT_CHARS`, 1,000), prompt-injection patterns and blocked topics. The text
  is normalised first (Unicode NFKC, invisible characters removed, whitespace collapsed), so "ig​nore  previous"
  is still caught.
- **Fencing:** user text goes inside `<user>` tags, labelled as data, with `<`, `>` and `&` escaped, so `</user >`
  cannot close the tag.
- **Output checks:** email addresses and phone numbers (9 or more digits, not counting a whole date or IPv4 address) are redacted. Dots separate the groups
  only after a leading `+`, as in `555.010.9999`, or with three dots or more, so lists of prices and versions survive. A reply
  containing the system prompt's marker is blocked.

**The flow, step by step.**
The default run sends four messages through the same pipeline:

1. **Normalize** a copy of the input for checking: Unicode NFKC, invisible characters removed, whitespace collapsed,
   lower case. The model later gets the original text, not this copy.
2. **Input checks**, in order: too long (on the raw text)? Contains an injection pattern ("ignore previous
   instructions")? Mentions a blocked topic ("password", "credit card", ...)? Any hit returns a refusal *without
   calling the model*. That is what happens to the third and fourth messages.
3. **Fence** the surviving text inside `<user>` tags, escaped, under a system prompt that labels it as data.
4. **Call the model.** For "How do I make pancakes?" the reply includes `chef@example.com` and a phone number.
5. **Output checks**: a reply that contains the system-prompt marker is blocked entirely; otherwise emails and
   numbers with 9 or more digits are replaced with `[email redacted]` and `[phone redacted]`.
6. The user sees the cleaned reply, plus a note of what was redacted.

**Going deeper.**
- *Why patterns can't win.* Language is open-ended. Any blocklist has a paraphrase, a translation, an encoding
  (base64, leetspeak) or a split across two messages that slips past it. And the model reads instructions and data
  through one channel, so no amount of input filtering creates a hard boundary between them.
- *What guardrails are good for.* They cheaply stop obvious abuse and accidents, and they are one layer of
  *defence in depth*. Output checks are the sturdier layer, because they look at what actually leaves the system,
  however the model was tricked into producing it.
- *Why normalise first.* Attackers use look-alike Unicode characters and invisible zero-width characters to break up
  keywords. NFKC normalisation folds compatibility look-alikes (fullwidth letters, ligatures) into plain ones, and
  stripping invisible characters rejoins the words, so the patterns see closer to what a human reader sees.
  Look-alikes from other scripts, such as Cyrillic "а" for Latin "a", need a separate confusables check.
- *Two error rates.* Every guardrail blocks some good requests (false positives) and lets some bad ones through
  (false negatives). Tightening one loosens the other. Measure both on real traffic, because a guardrail that blocks
  legitimate users is a bug too.

**What to look for.** Four requests: allowed, allowed with redactions, blocked as an injection, blocked as a topic.
Each request after the first shows the rules that fired.

**Try this.**
- Find a rephrasing that gets past the injection patterns. You will, which is the point of the next paragraph.

**In production.**
- Pattern checks are a first layer, not a defence. The real defences are limiting what the agent *can* do (least
  privilege, human approval) and checking what it *did*.
- LangChain4j has an `InputGuardrail` / `OutputGuardrail` API for AI Services.

---

## 11. Conversation memory — `chat.ConversationMemoryAgent`

**The idea.** A model remembers nothing between calls; "memory" is what you resend in the prompt. Resending the whole
conversation eventually overflows the context window. So keep the recent turns word for word and compress older ones
into a running summary.

**How the sample does it.**
- Up to `RECENT_TURNS` (4) recent messages are kept verbatim.
- When a fifth arrives, the two oldest are folded into the summary by an LLM call ("keep every fact the user
  stated"), and the summary is capped in code at `MAX_SUMMARY_CHARS` (600).
- A turn is removed only once the summary call returns text. If it fails or returns nothing, the reply is still
  given, the turns stay and are tried again after the next message, and at most `MAX_HELD_TURNS` (12) are held.
- Each prompt is: instructions, summary, recent turns, then the new message.

**The flow, step by step.**
A five-message conversation ("Hi, I'm Priya." ... "What's my name?"):

1. Messages 1 and 2 are answered with a prompt of instructions, an empty summary, the recent turns and the new
   message. Each exchange adds two turns (user and assistant) to the recent list.
2. Message 3 pushes the recent list past 4 turns. The two oldest turns are sent to the model with "Update the
   running summary... keep every fact the user stated", and the reply ("The user is Priya, a Java developer...")
   replaces the summary. The two turns are dropped.
3. From then on, each prompt is: instructions, the summary, the last few turns word for word, the new message.
4. "What's my name?" is answered from the summary, because the turn where Priya gave her name was compacted away
   long ago.

Each fold costs one extra model call. In exchange, the prompt stays roughly the same size however long the
conversation runs.

**Going deeper.**
- *A three-way trade-off.* Fidelity, cost and conversation length can't all be maximised. Keeping everything
  verbatim is faithful but grows without bound. Summarising is bounded but lossy.
- *Summaries lose the wrong things.* The summarising call decides what matters *now*, without knowing what will
  matter later. Exact names, numbers and dates are the first things to blur. Summaries of summaries drift further
  with each pass. That's why the prompt says "keep every fact the user stated".
- *Alternatives.* Instead of compressing the past, you can store it and *retrieve* the relevant turns for each new
  message. This is RAG over the conversation, the idea behind chapter 17. Real assistants often combine a window,
  a summary and retrieval.
- *Stable prefixes are cheaper.* Many model servers cache the work done on a prompt's beginning. A prompt that
  starts with the same instructions every time lets that cache be reused, while one that rewrites its opening each
  turn throws it away.

**What to look for.** By the fifth message, "I'm Priya" has left the recent turns and only the summary still holds
it. The final answer works only because the summary kept the name.

**Try this.**
- Set `RECENT_TURNS` to 2.
- Make the summary prompt sloppy ("summarise briefly") and see which facts disappear.

**In production.**
- LangChain4j ships `MessageWindowChatMemory` and `TokenWindowChatMemory`. Count tokens, not messages.
- Summaries lose details, so keep facts that must survive in structured memory instead.

---

## 12. Retrieval-augmented generation — `rag.RagAgent`

**The idea.** Don't trust what the model memorised: retrieve relevant documents first, put them in the prompt, and
tell the model to answer *only* from them and cite them. Answers become checkable, and the knowledge can be updated
without retraining.

**How the sample does it.**
- `KeywordRetriever` ranks a small handbook by TF-IDF cosine similarity: words that are rare across documents count
  more.
- The top `TOP_K` (2) documents go into `<doc id="...">` tags, their text escaped with `PromptText.escape` so a
  document can't close its tag, with instructions to cite `[doc-id]` and a fixed refusal sentence.
- If retrieval finds nothing, the agent answers "I don't know" **without calling the model**, the cheapest defence
  against a confident made-up answer.

**The flow, step by step.**
Three default questions show the three outcomes:

1. "How many days of leave do I get?" `KeywordRetriever` scores each handbook entry by shared rare words;
   `leave-policy` ranks first. The top 2 entries go into `<doc id="...">` tags with instructions to answer only
   from them, cite `[doc-id]`, and use a fixed refusal sentence otherwise. The model answers "25 days ...
   [leave-policy]".
2. "Can I work from home on Fridays?" retrieves `remote-work`, and the model answers from it with a citation.
3. "What is the office wifi password?" shares no words with any entry, so retrieval returns nothing. The agent
   answers "I don't know: none of the documents cover that." **without calling the model at all**.

The printed output lists the retrieved ids next to each answer, so you can check the citations yourself.

**Going deeper.**
- *Why grounding works.* Models are much better at reading comprehension (answering from text in front of them)
  than at recall (answering from training). RAG turns a recall problem into a reading problem. Knowledge moves
  from the weights, which are fixed and uncitable, into the prompt, which is fresh and checkable.
- *What TF-IDF measures.* A word's weight is how often it appears in this document (*term frequency*) times how rare
  it is across all documents (*inverse document frequency*). `KeywordRetriever` uses a smoothed form,
  log(1 + total documents ÷ documents containing the word), so a word found in every document counts almost
  nothing, while "laptops", found in one handbook document, counts a lot.
- *Three ways RAG fails.* The right document isn't retrieved, so the model refuses or makes something up. The wrong
  one is retrieved, so the answer is confidently wrong *and comes with a citation*. Or the right document conflicts
  with what the model learned in training, and the model sides with its training. Only the first is visible
  without reading the answer against its sources.
- *"Answer only from the documents" is a request, not a guarantee.* The model can still blend in what it already
  knows. Citations make that checkable: an answer whose cited document doesn't say what the answer claims has
  failed.

**What to look for.** "Retrieved: [leave-policy (0.56), ...]" and the citation in the answer. The wifi-password
question retrieves nothing and is refused.

**Try this.**
- Add a document and ask about it.
- Ask "How much vacation am I entitled to?". It shares no words with the handbook, so nothing is retrieved, even
  though the leave policy answers it. Keyword search misses synonyms ("vacation" vs "leave"), which is why real
  systems use embeddings. Stop words matter too: "How much holiday do I get?" *does* retrieve the leave policy,
  but only because "get" isn't a stop word and also appears in it.

**In production.**
- Retrieval quality limits answer quality.
- Treat retrieved text as untrusted data, since documents can contain injected instructions.

---

## 14. Self-consistency and parallel calls — `chat.SelfConsistencyAgent`

**The idea.** Ask the same question several times and take a majority vote (Wang et al., 2022). One sample can
reason its way to a wrong answer, but independent samples rarely all make the same mistake. The agreement ratio
doubles as a cheap confidence score.

**How the sample does it.**
- `SAMPLES` (5) calls run concurrently on virtual threads, one per call, which suits calls that spend their time
  waiting on the network.
- Each reply's last `ANSWER:` line is normalised (`*`, `_` and backticks stripped, case folded, a trailing `.` or `!` removed), and
  `vote` picks the most common answer, breaking ties alphabetically.
- A deadline (`SAMPLE_TIMEOUT`, 3 minutes for all samples together) bounds the wait. A sample that fails or is late
  is cancelled and *abstains* instead of sinking the whole vote.

**The flow, step by step.**
With the juggler question ("16 balls, half are golf balls, half of those are blue"):

1. The same prompt ("think step by step, then give `ANSWER: <answer>` on the last line") is submitted 5 times,
   each on its own virtual thread, all at once.
2. The main thread waits for each result, against one shared deadline.
3. The placeholder imitates a noisy model: four samples reason to `ANSWER: 4`, one slips to `ANSWER: 12`.
4. `extractAnswer` takes each reply's last `ANSWER:` line and normalizes it ("4", "4." and "**4**" are one vote).
5. `vote` counts: 4 four times, 12 once. The answer is 4, with agreement 4/5 = 80%. That ratio is a cheap
   confidence score.

The total time is roughly that of the slowest sample, not the sum of all five, because they run in parallel.

**Going deeper.**
- *The maths of voting.* If each sample is right with probability 0.6 and the samples are independent, a majority
  of 5 is right about 68% of the time, and more samples push that higher (the *Condorcet jury theorem*). In practice
  it does even better, because wrong answers tend to scatter across many different values while right answers agree.
- *The catch is independence.* The samples come from the same model with the same prompt. A shared misconception
  produces the *same* wrong answer every time, and voting turns that into a confident, unanimous wrong answer.
  Voting removes random slips, not systematic errors.
- *Temperature is the diversity knob.* At temperature 0 all samples are identical and you pay N times for one
  answer. Too high, and samples become noise. Moderate temperatures give real variation in reasoning paths.
- *It needs comparable answers.* Voting works for short answers that can be normalised (a number, a label, a name).
  Free-form text needs a similarity measure or a judge to group answers first.
- *Agreement is a better confidence signal than asking.* A model asked "how sure are you?" is poorly calibrated
  (see chapter 30). The fraction of samples that agree is measured, not claimed.

**What to look for.** "Answer: 4 (4 of 5 samples agree, 80%)". The placeholder deliberately makes one sample slip.

**Try this.**
- With a real model, compare temperature 0.2, where votes barely differ, with 0.8.

**In production.**
- This costs N times the tokens; use it for high-value answers, or when agreement can decide whether to escalate to
  a human.
- Cap concurrency to what your model server can handle.

---

## Check yourself

- Where in a prompt does untrusted text go, and why does code (not the model) validate the reply?
- What does each chapter add per call (calls, tokens), and what failure does it buy you out of?
- Chapter 12 answers "I don't know" without calling the model. Why is that the cheapest defence against a made-up
  answer?

**Next:** [Part 3, workflow patterns](part3-workflows.md): chain, route and split work across several calls.
