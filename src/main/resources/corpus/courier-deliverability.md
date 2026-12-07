---
id: courier-deliverability
title: Courier: deliverability
date: 2025-12-02
product: courier
region: global
access: public
---
## Authentication
Courier signs every email with DKIM and asks customers to publish SPF and DMARC records for their domains.

## Bounces and complaints
Addresses that hard-bounce or mark mail as spam are suppressed automatically, so the sender's reputation stays healthy.

## Warm-up
New dedicated IPs are warmed up over 30 days by gradually increasing daily volume.
