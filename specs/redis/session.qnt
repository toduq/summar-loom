// The client side of one Redis connection, implemented by SessionState.
//
// The client can send several commands at once. The server answers each with one reply, in order, and
// replies do not say to which command they belong. Pushed messages can arrive in between. WATCH
// changes the state of the connection until EXEC or UNWATCH, which must not affect other users.
module session {
  type Phase = Connecting | Ready | Awaiting | Closed

  var phase: Phase
  var pending: int              // replies that are still expected
  var watching: bool

  var sent: int                 // commands sent
  var wireReplies: int          // replies received
  var wireWatching: bool        // whether the server watches keys for this connection
  var wireReused: bool          // the connection was handed to another user in a wrong state

  var event: str
  var eventCount: int
  var eventFlag: bool

  action record(name, count, flag) = all { event' = name, eventCount' = count, eventFlag' = flag }

  action init = all {
    phase' = Connecting, pending' = 0, watching' = false, sent' = 0, wireReplies' = 0,
    wireWatching' = false, wireReused' = false, event' = "init", eventCount' = 0, eventFlag' = false,
  }

  action connected = all {
    phase == Connecting,
    phase' = Ready, pending' = pending, watching' = watching, sent' = sent, wireReplies' = wireReplies,
    wireWatching' = wireWatching, wireReused' = wireReused, record("connected", 0, false),
  }

  // kind: 0 for ordinary commands, 1 for WATCH, 2 for a transaction or UNWATCH, which stop watching
  action send(count, kind) = all {
    phase == Ready, sent + count <= 6,            // keeps the model finite
    phase' = Awaiting, pending' = count, sent' = sent + count,
    // Assumed as soon as the command is sent, because the server may refuse to stop
    watching' = (watching or kind == 1),
    // The server can process the commands before the client reads any reply
    wireWatching' = if (kind == 1) true else if (kind == 2) false else wireWatching,
    wireReplies' = wireReplies, wireReused' = wireReused, record("send", count, kind == 1),
  }

  action reply = all {
    phase == Awaiting,
    pending' = pending - 1,
    phase' = if (pending == 1) Ready else Awaiting,
    wireReplies' = wireReplies + 1,
    watching' = watching, sent' = sent, wireWatching' = wireWatching, wireReused' = wireReused,
    record("reply", 0, false),
  }

  // The client has seen that the server stopped watching
  action unwatched = all {
    phase == Ready, watching, not(wireWatching),
    watching' = false, phase' = phase, pending' = pending, sent' = sent, wireReplies' = wireReplies,
    wireWatching' = wireWatching, wireReused' = wireReused, record("unwatched", 0, false),
  }

  // A pushed message is no reply
  action push = all {
    phase == Awaiting,
    phase' = phase, pending' = pending, watching' = watching, sent' = sent, wireReplies' = wireReplies,
    wireWatching' = wireWatching, wireReused' = wireReused, record("push", 0, false),
  }

  val reusable = phase == Ready and not(watching)

  action giveBack = all {
    phase != Closed,
    phase' = if (reusable) phase else Closed,
    wireReused' = (wireReused or (reusable and (wireWatching or sent != wireReplies))),
    pending' = pending, watching' = watching, sent' = sent, wireReplies' = wireReplies,
    wireWatching' = wireWatching, record("giveBack", 0, reusable),
  }

  action abort = all {
    phase != Closed,
    phase' = Closed, pending' = pending, watching' = watching, sent' = sent, wireReplies' = wireReplies,
    wireWatching' = wireWatching, wireReused' = wireReused, record("abort", 0, false),
  }

  action step = {
    nondet count = 1.to(3).oneOf()
    nondet kind = 0.to(2).oneOf()
    any { connected, send(count, kind), reply, unwatched, push, giveBack, abort }
  }

  action stutter = all {
    phase' = phase, pending' = pending, watching' = watching, sent' = sent, wireReplies' = wireReplies,
    wireWatching' = wireWatching, wireReused' = wireReused, record("none", 0, false),
  }

  // For generating test traces: allows the same transitions as step, but ends connections less often
  action traceStep = {
    nondet count = 1.to(3).oneOf()
    nondet kind = 0.to(2).oneOf()
    nondet dice = 1.to(15).oneOf()
    any {
      connected, send(count, kind), reply, unwatched, push, all { reusable, giveBack },
      all { dice == 1, any { giveBack, abort } }, stutter,
    }
  }

  // Every reply is attributed to the right command
  val repliesMatch = and {
    phase != Closed implies sent == wireReplies + pending,
    phase.in(Set(Ready, Connecting)) implies pending == 0,
    phase == Awaiting implies pending > 0,
  }

  val safety = and { repliesMatch, not(wireReused) }

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    phase.in(Set(Connecting, Ready, Awaiting, Closed)),
    pending.in(0.to(3)),
    watching.in(Set(true, false)),
    sent.in(0.to(6)),
    wireReplies.in(0.to(6)),
    wireWatching.in(Set(true, false)),
    wireReused.in(Set(true, false)),
    event.in(Set("init", "connected", "send", "reply", "unwatched", "push", "giveBack", "abort")),
    eventCount.in(0.to(3)),
    eventFlag.in(Set(true, false)),
    wireWatching implies watching,
    safety,
  }

  // Search targets that must be reachable
  val neverManyReplies = not(phase == Ready and wireReplies == 6)
  val neverStoppedWatching = not(event == "unwatched")
}
