# WhatsYap good/bad pairs

Each "bad" shape is one that AI agents commonly write; each "good" shape uses what this repo already has. If a pair does not fit your case, follow the owning code, not this file.

## Errors

Bad: swallows the failure and hides cancellation.

```kotlin
val key = runCatching { target.openDirect(number) }.getOrNull()
```

Good: cancellation is rethrown and the user is told.

```kotlin
val key = try {
    target.openDirect(number)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    report(target.account, R.string.link_open_error)
    null
}
```

## Coroutine scope

Bad: a scope nobody cancels, such as `CoroutineScope(Dispatchers.IO).launch { refreshAll() }`.

Good: work belongs to an owner that already exists: `viewModelScope` in `InboxModel` for screen work, or the `WebApp` scope for work that outlives the screen.

## Timing

Bad: `delay(500)` to wait for another operation, then refresh.

Good: wait for the owner's completion signal, or observe the state it publishes. If it has no signal, that is the bug to fix.

## Time

Bad: `System.currentTimeMillis()` inside a rule, so a test can't control it.

Good: take a `Clock` (`SystemClock` in `AccountSession.kt` is the real one) for dates, and `elapsedRealtime` for cooldowns, which must not move when the user changes the clock.

## Exposed state

Bad: `val state = MutableStateFlow(...)`.

Good: a private `MutableStateFlow` and a public `StateFlow` from `asStateFlow()`.

## Modes

Bad: `isLoading`, `isError` and `isEmpty` Booleans that can contradict each other.

Good: one sealed type or enum for modes that exclude each other.

## Ceremony

Bad: a class that only forwards one call, or a new `XyzManager`, `XyzHelper` or `XyzCoordinator` "to keep it clean".

Good: call the owner directly, or add the function to it. If the owner file is already over 500 lines, put the new cohesive logic in a file beside it, not in a new layer. Owners are listed in `architecture.md`.

## Dispatchers

Bad: `withContext(Dispatchers.IO)` around a suspend Room DAO call. Room is already main-safe.

Good: wrap only blocking calls, such as file I/O and bitmap decoding, at the place that makes the call.

## Database writes

Bad: showing a message in the UI before it is stored, or writing two related rows in separate calls.

Good: write through `ChatStore` in one transaction. The UI shows what Room emits.

## Logging

Bad: `Log.d("WhatsYap", "message=$message")`. It leaks message text, names and phone numbers.

Good: `Log.w("WhatsYap", "Could not store a batch: ${error.javaClass.simpleName}")`. Log the operation, the error type and counts. Never log text, names, numbers, JIDs, codes or keys.

## Tests

Bad: assert that a fake was called, or that a flag you just set is set.

Good: perform the action through the real owner, assert the visible result (state, Room row), and confirm the test fails with the fix reverted.
