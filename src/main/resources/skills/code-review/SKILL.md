---
name: code-review
description: Review a code change for bugs, security issues and readability.
---
# Code review

Review in this order and stop to report anything critical:
1. Correctness: off-by-one errors, null handling, error paths, concurrency.
2. Security: injection, secrets in code, missing authorisation checks, unsafe deserialisation.
3. Tests: is every behaviour change covered by a test that fails without it?
4. Readability: names, function length, comments that explain why rather than what.
Write findings as a table with severity (Critical, High, Medium, Low), file and line, and a suggested fix.
Do not comment on formatting the formatter already enforces.
