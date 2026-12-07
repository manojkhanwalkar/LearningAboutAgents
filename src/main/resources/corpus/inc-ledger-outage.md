---
id: inc-ledger-outage
title: Incident: Ledger outage, March 2025
date: 2025-03-18
product: ledger
region: eu
access: restricted
---
## Summary
Ledger was unavailable for EU customers for 47 minutes on 18 March 2025.

## Cause
A database migration locked the invoices table during peak hours, so every request that touched invoices timed out.

## Follow-ups
Migrations now run behind an online schema-change tool, and a migration review is required before any change to large tables.
