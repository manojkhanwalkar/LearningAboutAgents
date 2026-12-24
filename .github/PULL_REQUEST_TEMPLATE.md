## Summary

<!-- What changes and why. One or two sentences per area. -->

## Test plan

- [ ] `./mvnw verify` passes (tests, JaCoCo 95% gate, Spotless, Checkstyle, Error Prone)
- [ ] New behaviour has a test that fails without it
- [ ] No test needs a running Ollama server

## Review

- [ ] Size: under 250 changed lines (self-review) or 250 and over (independent review)
- [ ] Findings table posted for any Critical, High or Medium finding, with fixes and tests
- [ ] New samples are listed in `README.md` and have a chapter in the matching `docs/part*.md` file and in `docs/README.md`

## Safety

- [ ] No secrets, `target/` output or IDE files committed
- [ ] Untrusted text (model output, files, tool results) is fenced and escaped, and prompt or reply text is never logged
