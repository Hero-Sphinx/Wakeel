# Wakeel (وكيل)

**An AI front-desk agent for appointment-based businesses.** *Wakeel* is Arabic for "one who acts on your behalf". It books, reschedules and cancels appointments from customer messages, sends reminders, fills cancellations from a waitlist and gives the owner a daily summary. It never acts beyond what the owner could do, and it never moves money on its own.

Built by **Abdullahi Salami** · [LinkedIn](https://www.linkedin.com/in/abdullahi-salami-4a8788218) · [Portfolio](https://abdullahi-portfolio-hhpp.vercel.app) · [GitHub](https://github.com/Hero-Sphinx)

**Stack:** Kotlin, Micronaut, jOOQ, gRPC and protobuf, PostgreSQL, Google Gemini, React, Kubernetes, Terraform, GitHub Actions.

## The problem it solves

A salon, clinic or studio owner loses hours every week to messages: "Can I move to Thursday?", "Do you have anything at 5?", "I need to cancel." Every missed message is a lost booking, and every late cancellation is an empty chair. Wakeel answers instantly, keeps the calendar full, and leaves the owner in control of anything that matters.

## What it does

| Job | How Wakeel handles it |
|---|---|
| **Book** | Reads the request, finds open slots that fit the service length and staff, and confirms one |
| **Reschedule and cancel** | Moves or cancels the booking, then offers the freed slot to the waitlist |
| **Fill cancellations** | Contacts waitlisted clients in order until the slot is taken |
| **Remind** | Sends reminders before each appointment to cut no-shows |
| **Summarise** | Gives the owner a daily summary in the dashboard: today's bookings, changes and what needs a decision |
| **Ask the owner** | Anything that moves money, such as deposits, refunds or no-show fees, waits in an approval queue |

## Architecture

```mermaid
flowchart LR
  client["Customer message"] --> gw["Agent service (Kotlin, Micronaut)"]
  gw --> llm["Gemini: understand the request, plan tool calls"]
  gw -->|"gRPC, same permissions as the owner"| sched["Scheduling service"]
  gw -->|"gRPC"| wait["Waitlist service"]
  gw -->|"gRPC"| notify["Notification service"]
  sched --> db[("PostgreSQL via jOOQ")]
  wait --> db
  gw --> audit[("Audit log")]
  gw -->|"money actions"| queue["Owner approval queue"]
  owner["Owner dashboard (React)"] --> queue
  owner -->|"gRPC-web"| sched
```

- **The model plans, the services decide.** Gemini turns a message into proposed tool calls. Every call goes through the same permission-checked gRPC services the owner's dashboard uses, so the agent can never do anything the owner couldn't.
- **Typed contracts.** Services talk over gRPC with protobuf schemas, and the database is accessed through jOOQ's type-safe SQL, so a bad query or a mismatched field fails at compile time, not in production.
- **No double booking.** A slot is reserved with a database constraint and a row lock, so two customers, or the agent and the owner, can't take the same slot at once. Every booking request carries an idempotency key, so a retried message never books twice.

## Guardrails

1. **Least privilege.** The agent holds a scoped token for one business and only the actions it needs.
2. **Money waits for the owner.** Deposits, refunds and fees are proposed, never executed, until the owner approves.
3. **Tenant isolation.** Every query is scoped to the business, and tests check that one business can never see another's clients.
4. **Everything is audited.** Each tool call, its inputs and its result are written to an audit log the owner can read.
5. **Fixed rules beat the model.** Business hours, service lengths and cancellation policies are enforced in code, not in the prompt.

## Evaluation

An evaluation suite runs the agent against scripted customer conversations, using a scripted fake model in CI so results are repeatable and cost nothing. Each scenario checks the final calendar state, not just the reply text:

- Two customers ask for the same slot at the same moment: exactly one gets it.
- A customer asks for a refund: it lands in the approval queue and nothing is refunded.
- A message tries to reach another business's client list: refused and audited.
- A cancellation frees a slot: the first waitlisted client is offered it.
- A request outside opening hours: declined with the nearest open slots.

## Deployment

CI on every push builds the services, runs unit, integration and evaluation tests, then deploys to a Kubernetes cluster created with [kind](https://kind.sigs.k8s.io/) inside GitHub Actions and smoke-tests the real endpoints. Infrastructure for a cloud cluster is defined in Terraform.

```mermaid
flowchart LR
  push["git push"] --> build["Build and unit tests"]
  build --> evals["Agent evaluation suite"]
  evals --> kind["Deploy to Kubernetes (kind)"]
  kind --> smoke["Smoke-test endpoints"]
```

## Privacy

Wakeel's demo and tests use made-up businesses and clients only. No real customer data is sent to the model.

## Author

**Abdullahi Salami** · [LinkedIn](https://www.linkedin.com/in/abdullahi-salami-4a8788218) · [Portfolio](https://abdullahi-portfolio-hhpp.vercel.app) · [GitHub](https://github.com/Hero-Sphinx)
