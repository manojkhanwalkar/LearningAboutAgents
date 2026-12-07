---
id: inc-backup-restore
title: Incident: slow backup restore, July 2026
date: 2026-07-08
product: ledger
region: us
access: restricted
---
## Summary
Restoring one US customer's deleted invoices from backup took 19 hours instead of the expected two.

## Cause
The restore tool copied the whole database instead of a single customer's records, because per-customer restore had never been tested in the US region.

## Follow-ups
Per-customer restores are now part of the quarterly restore test in every region.
