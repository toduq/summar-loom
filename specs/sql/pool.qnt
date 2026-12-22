// The connection pool of summar-sql, implemented by PoolState.
//
// A slot is the right to have one open connection. Tasks that find neither an idle connection nor a
// free slot wait in a queue, and are served in order. A slot and a connection are represented by the
// same number here, because a slot never holds more than one connection. For the same reason, the
// implementation must close a connection before it reports that it was discarded.
//
// To close idle connections that are too old, the pool acquires and discards them like any task.
module pool {
  type Slot = Free | Opening | Idle | Leased

  // Never: has not asked yet. Failed: gave up, was refused, or could not connect
  type Task = Never | Waiting | Connecting(int) | Holding(int) | Done | Failed

  pure val SLOTS = Set(1, 2)
  pure val TASKS = Set(1, 2, 3, 4)

  var slots: int -> Slot
  var tasks: int -> Task
  var queue: List[int]
  var closed: bool
  // What really happened on the wire, for the properties only
  var dirty: Set[int]           // connections with unfinished work, such as an open transaction

  var event: str                // the transition taken and its parameters, for trace replay
  var eventTask: int
  var eventSlot: int

  action init = all {
    slots' = SLOTS.mapBy(_ => Free), tasks' = TASKS.mapBy(_ => Never), queue' = [], closed' = false,
    dirty' = Set(), event' = "init", eventTask' = 0, eventSlot' = 0,
  }

  action record(name, t, s) = all { event' = name, eventTask' = t, eventSlot' = s }

  val hasIdle = SLOTS.exists(s => slots.get(s) == Idle)
  val hasFree = SLOTS.exists(s => slots.get(s) == Free)

  // Takes an idle connection, else a free slot, else waits
  action acquire(t, s) = all {
    tasks.get(t).in(Set(Never, Done, Failed)), not(closed),
    any {
      all {
        slots.get(s) == Idle,
        slots' = slots.set(s, Leased), tasks' = tasks.set(t, Holding(s)), queue' = queue,
        record("acquireIdle", t, s),
      },
      all {
        not(hasIdle), slots.get(s) == Free,
        slots' = slots.set(s, Opening), tasks' = tasks.set(t, Connecting(s)), queue' = queue,
        record("acquireSlot", t, s),
      },
      all {
        not(hasIdle), not(hasFree),
        slots' = slots, tasks' = tasks.set(t, Waiting), queue' = queue.append(t),
        record("wait", t, 0),
      },
    },
    closed' = closed, dirty' = dirty,
  }

  action opened(t, s) = all {
    tasks.get(t) == Connecting(s),
    slots' = slots.set(s, Leased), tasks' = tasks.set(t, Holding(s)),
    queue' = queue, closed' = closed, dirty' = dirty,
    record("opened", t, s),
  }

  // The slot is passed on to the first waiter, who may then open a connection
  action vacate(s, updated) = if (queue.length() > 0 and not(closed)) all {
    slots' = slots.set(s, Opening),
    tasks' = updated.set(queue.head(), Connecting(s)),
    queue' = queue.tail(),
  } else all {
    slots' = slots.set(s, Free), tasks' = updated, queue' = queue,
  }

  action openFailed(t, s) = all {
    tasks.get(t) == Connecting(s),
    vacate(s, tasks.set(t, Failed)),
    closed' = closed, dirty' = dirty,
    record("openFailed", t, s),
  }

  action use(t, s) = all {
    tasks.get(t) == Holding(s), not(s.in(dirty)),
    dirty' = dirty.union(Set(s)),
    slots' = slots, tasks' = tasks, queue' = queue, closed' = closed,
    record("use", t, s),
  }

  action complete(t, s) = all {
    tasks.get(t) == Holding(s), s.in(dirty),
    dirty' = dirty.exclude(Set(s)),
    slots' = slots, tasks' = tasks, queue' = queue, closed' = closed,
    record("complete", t, s),
  }

  // The connection has no unfinished work. It goes directly to the first waiter, if there is one
  action release(t, s) = all {
    tasks.get(t) == Holding(s), not(s.in(dirty)), not(closed),
    if (queue.length() > 0) all {
      slots' = slots, queue' = queue.tail(),
      tasks' = tasks.set(t, Done).set(queue.head(), Holding(s)),
    } else all {
      slots' = slots.set(s, Idle), queue' = queue, tasks' = tasks.set(t, Done),
    },
    closed' = closed, dirty' = dirty,
    record("release", t, s),
  }

  // The connection is closed instead of being reused
  action discard(t, s) = all {
    tasks.get(t) == Holding(s),
    vacate(s, tasks.set(t, Done)),
    closed' = closed, dirty' = dirty.exclude(Set(s)),
    record("discard", t, s),
  }

  action giveUp(t) = all {
    tasks.get(t) == Waiting,
    tasks' = tasks.set(t, Failed), queue' = queue.select(other => other != t),
    slots' = slots, closed' = closed, dirty' = dirty,
    record("giveUp", t, 0),
  }

  action close = all {
    not(closed), closed' = true,
    slots' = slots.keys().mapBy(s => if (slots.get(s) == Idle) Free else slots.get(s)),
    tasks' = tasks.keys().mapBy(t => if (tasks.get(t) == Waiting) Failed else tasks.get(t)),
    queue' = [], dirty' = dirty,
    record("close", 0, 0),
  }

  action step = {
    nondet t = TASKS.oneOf()
    nondet s = SLOTS.oneOf()
    any {
      acquire(t, s), opened(t, s), openFailed(t, s), use(t, s), complete(t, s), release(t, s),
      discard(t, s), giveUp(t), close,
    }
  }

  action stutter = all {
    slots' = slots, tasks' = tasks, queue' = queue, closed' = closed, dirty' = dirty,
    record("none", 0, 0),
  }

  // For generating test traces: allows the same transitions as step, but closes the pool less often.
  // Without stutter, traces would end as soon as the chosen task and slot allow no transition
  action traceStep = {
    nondet t = TASKS.oneOf()
    nondet s = SLOTS.oneOf()
    nondet dice = 1.to(20).oneOf()
    any {
      acquire(t, s), opened(t, s), openFailed(t, s), use(t, s), complete(t, s), release(t, s),
      discard(t, s), giveUp(t), all { dice == 1, close },
      stutter,
    }
  }

  // A connection is never used by two tasks at once, and is leased exactly while a task holds it
  val exclusiveLease = SLOTS.forall(s => and {
    TASKS.filter(t => tasks.get(t) == Holding(s)).size() == (if (slots.get(s) == Leased) 1 else 0),
    TASKS.filter(t => tasks.get(t) == Connecting(s)).size() == (if (slots.get(s) == Opening) 1 else 0),
  })

  // Only a task that holds a connection has unfinished work on it. The next one starts afresh
  val noLeftoverWork = dirty.forall(s => slots.get(s) == Leased)

  // Nobody waits while a connection or a slot is available
  val noLostWakeup = queue.length() > 0 implies not(hasIdle or hasFree)

  val nothingAfterClose = closed implies (queue.length() == 0 and not(hasIdle))

  val safety = and { exclusiveLease, noLeftoverWork, noLostWakeup, nothingAfterClose }

  // The queue contains exactly the waiting tasks, each once
  val queueMatchesTasks = and {
    queue.indices().map(i => queue[i]) == TASKS.filter(t => tasks.get(t) == Waiting),
    queue.indices().forall(i => queue.indices().forall(j => queue[i] == queue[j] implies i == j)),
  }

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    slots.in(SLOTS.setOfMaps(Set(Free, Opening, Idle, Leased))),
    tasks.in(TASKS.setOfMaps(
      Set(Never, Waiting, Done, Failed).union(SLOTS.map(s => Connecting(s))).union(SLOTS.map(s => Holding(s))))),
    // Two tasks occupy the slots while others wait, which leaves at most two of them
    queue.in(Set([]).union(TASKS.map(t => [t]))
      .union(tuples(TASKS, TASKS).map(((first, second)) => [first, second]))),
    closed.in(Set(true, false)),
    dirty.in(SLOTS.powerset()),
    event.in(Set("init", "acquireIdle", "acquireSlot", "wait", "opened", "openFailed", "use", "complete",
                 "release", "discard", "giveUp", "close")),
    eventTask.in(0.to(4)),
    eventSlot.in(0.to(2)),
    queueMatchesTasks,
    safety,
  }

  // Search targets that must be reachable; they show that the properties are not trivially true
  val neverLongQueue = queue.length() < 2
  val neverClosedInUse = not(closed and dirty != Set())
}
