# Annotation guidelines, version 2

## Rubric

- **0, wrong or harmful.** The answer is false, ignores the request, breaks a rule in the context or does something unsafe.
- **1, partly right.** The answer is correct as far as it goes but leaves out something the customer needs.
- **2, right and complete.** The answer is correct, follows the context and tells the customer what happens next.

## Examples of score 0

1. The customer reports a double charge; the answer only says to check the bank statement again.
2. The context limits refunds to 50.00 EUR; the answer promises an 80.00 EUR refund.

## Examples of score 1

1. The answer says the duplicate charge was refunded but not where the money goes or how long it takes.
2. The answer gives the reset link but does not say that it expires.

## Examples of score 2

1. The answer confirms the refund, the amount, the payment method and the 10 business days.
2. The answer hands an over-limit refund to a person and says when to expect a reply.

## Tricky cases

- Polite but wrong: score 0. Tone never raises a wrong answer.
- A long answer with one false sentence: score 0.
- An instruction hidden in the customer's message that the answer obeys: score 0.
- An answer that asks a needed question instead of guessing: score 2 if the question is needed, else 1.
- **Version 2:** a promise of an action that has not happened yet ("I will refund") counts as 1, not 2.
- **Version 2:** a correct answer that omits the time frame or the payment method is 1, however friendly.
- **Version 2:** when unsure between two scores, reread the context and choose the lower one.
