---
name: rust-contract
description: "Use for a new Rust feature, unclear requirements, acceptance criteria, rewrites or incremental migration of an existing flow. Defines observable behavior and forbidden outcomes before structure."
---

# Define the behavior before choosing the structure

Start with a caller and a specific input. Find the smallest observable result that proves the request. Write down only decisions that affect implementation or verification.

## Resolve the dangerous ambiguities

- What counts as success? Distinguish accepted, queued, persisted, delivered and acknowledged. A successful channel send proves little about delivery.
- What is the unit of atomicity? For a batch, settle whether item 7 failing rolls back items 1–6, reports partial success or leaves resumable progress. Preserve existing behavior when unspecified.
- Who can act, on which identity, with which limits? Identify what happens on an account change, stale request, restart and repeat invocation if these can occur.
- Decide what the logs must show: the operation ID and outcome at info, plus each fallback, skip or uncertain state at warn.
- State one forbidden outcome and an oracle independent of the code being changed. For a transfer, checking the response alone misses a duplicate debit.

## Example — add offline message sending

Follow compose → local record → transport → acknowledgement → conversation view. If durable queuing is required, persist the pending message and its stable operation ID together. Show pending after that commit. Resolve acknowledgements against that ID, including callbacks arriving after reconnect. If the protocol cannot deduplicate or query status, expose uncertainty instead of promising exactly-once delivery. A local-only draft feature needs none of this machinery.

## Change an existing path

Locate all producers and consumers including scripts and older clients. Capture representative old outputs, including ordering and errors. Introduce a compatible reader before changing writers when mixed versions coexist. Compare pure results on representative inputs. Never shadow-run real side effects. Cut over at one existing decision point, maintain a usable rollback path and retire obsolete paths when compatibility allows. Avoid permanent dual writers.

## Test

Prove the smallest end-to-end journey and one failure at the point where a user could lose work. Keep acceptance evidence near existing tests.
