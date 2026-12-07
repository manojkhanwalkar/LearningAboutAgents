---
id: inc-double-charge
title: Incident: duplicate charges, January 2026
date: 2026-01-27
product: ledger
region: eu
access: restricted
---
## Summary
About 340 Ledger customers were charged twice for their January renewal on 27 January 2026.

## Cause
A retry after a payment-provider timeout sent the charge again without an idempotency key, so the provider treated it as a new payment.

## Follow-ups
Every charge now carries an idempotency key, and the duplicate charges were refunded within 48 hours.
