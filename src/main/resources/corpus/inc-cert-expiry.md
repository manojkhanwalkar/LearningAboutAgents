---
id: inc-cert-expiry
title: Incident: expired certificate, April 2026
date: 2026-04-03
product: courier
region: global
access: restricted
---
## Summary
The Courier API rejected connections for 40 minutes on 3 April 2026.

## Cause
The TLS certificate for the API domain expired because it was renewed by hand and the reminder went to a former employee.

## Follow-ups
Certificates are now renewed automatically, and Beacon certificate-expiry checks warn 21 days ahead.
