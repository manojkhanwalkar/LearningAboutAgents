---
id: inc-eu-latency
title: Incident: EU latency, November 2025
date: 2025-11-14
product: all
region: eu
access: restricted
---
## Summary
All products were slow for EU customers for three hours on 14 November 2025, with page loads above ten seconds.

## Cause
A load balancer in Frankfurt was sized for the old traffic level and ran out of connections after a marketing campaign.

## Follow-ups
Load balancers now scale automatically, and the Growth team warns Platform before large campaigns.
