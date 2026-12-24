# Security policy

This repository is a learning sandbox. It runs only against a local Ollama server, uses no cloud
API keys, and is not deployed anywhere. Some samples (red teaming, prompt injection, code
execution) deliberately show attacks and weak defences; those are teaching material, not
vulnerabilities, and each chapter states what its defence cannot see.

## Reporting a vulnerability

Please report a real problem (for example a committed secret, a vulnerable dependency, or a flaw in
CI or in the build) privately through GitHub:
**Security tab > Report a vulnerability** on this repository. Please do not open a public issue.

You can expect an acknowledgement within a week. This is a personal project maintained on a
best-effort basis, so there is no fixed fix time.

## Supported versions

Only the latest commit on `main` is supported.

## What this repository does for security

- CodeQL code scanning and GitHub secret scanning run on every pull request.
- Dependabot opens weekly update pull requests for Maven and GitHub Actions.
- `main` is protected: changes arrive by pull request with passing CI.
