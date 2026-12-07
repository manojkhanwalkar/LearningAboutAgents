---
id: inc-beacon-false-alerts
title: Incident: Beacon false alerts, September 2025
date: 2025-09-22
product: beacon
region: global
access: restricted
---
## Summary
About 1,200 Beacon customers received false downtime alerts over 25 minutes on 22 September 2025.

## Cause
One probe location lost network connectivity, and a bug skipped the second-location confirmation for TCP checks.

## Follow-ups
The confirmation step now applies to every check type, and probe locations are monitored from outside their own network.
