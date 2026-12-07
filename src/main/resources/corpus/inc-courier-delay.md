---
id: inc-courier-delay
title: Incident: Courier delivery delays, June 2025
date: 2025-06-09
product: courier
region: us
access: restricted
---
## Summary
Courier emails from the Oregon data centre were delayed by up to two hours on 9 June 2025.

## Cause
A queue consumer crashed after a configuration change and was not restarted automatically, so messages piled up.

## Follow-ups
Consumers now restart automatically, and an alert fires when queue age passes five minutes.
