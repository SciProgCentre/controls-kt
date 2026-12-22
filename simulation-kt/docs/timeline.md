# Timelines

A `Timeline` represents a time-ordered stream of events where each `TimelineObserver` advances its own cursor via `collect(upTo)`.

- **Cursor log (`ProducerTimeline` / `TimelineCursorLog`)**: Events are buffered once by a single producer pump and read independently by each observer cursor. Already observed events are sealed; buffer entries are evicted once all active observers pass them.
- **Manual timelines (`SharedTimeline`)**: Supports bounded or rendezvous backpressure (`bufferSize`) and monotonic emission checks. Call `completeThrough(upTo)` to seal an empty interval up to `upTo`, or `finish()` when no further events will be emitted.
- **Speculative generation (`GeneratingTimeline`)**: Generates events ahead of the latest observed time or active collect demand within `lookaheadInterval`. Calling `interrupt(newStart)` cancels the running epoch, drops unsealed future events after the sealed time, and restarts generation from `newStart` (rejecting interrupts before the sealed time).
- **Merged timelines (`MergedTimeline`)**: Collects child timelines up to `upTo` and delivers events in deterministic order by `(time, sourceIndex, sourceSequence)`. Empty source lists are supported.
- **Forking timelines (`TreeTimeline`)**: Combines a local `SharedTimeline` with dynamically created child branches from `fork()`. Events from child branches propagate to parent observers, while child observers only see their own subtree.
