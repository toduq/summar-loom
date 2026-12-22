// The session of a web client, implemented by WebSession and MemorySessionRepository.
//
// Requests with the same cookie run at the same time. The repository performs each of its operations
// atomically, but a request performs several of them. In particular, changing the key of a session
// means to take it out of the repository and to put it back under a new key.
//
// A login lasts for several keys. It is identified here by the first one, called its origin.
module session {
  // Live: stored, and whether a user is logged in. Gone: deleted; keys are never used again
  type Entry = Unused | Live(bool) | Gone

  // Moving: the session is only in the memory of the request: its origin, and whether a user is logged in
  type Request = Idle | Using(int) | Moving({ origin: int, user: bool })

  pure val KEYS = Set(1, 2, 3, 4)
  pure val REQUESTS = Set(1, 2, 3)

  var store: int -> Entry
  var requests: int -> Request

  // What really happened, for the properties only
  var origins: int -> int       // the origin of each key, or 0
  var truth: int -> bool        // by origin: whether the last successful change logged a user in
  var ended: Set[int]           // origins of sessions that were invalidated

  var event: str
  var eventRequest: int
  var eventKey: int
  var eventFlag: bool           // whether the operation succeeded, or the user for "attach"

  action record(name, r, k, flag) = all {
    event' = name, eventRequest' = r, eventKey' = k, eventFlag' = flag,
  }

  action init = all {
    store' = KEYS.mapBy(_ => Unused), requests' = REQUESTS.mapBy(_ => Idle),
    origins' = KEYS.mapBy(_ => 0), truth' = KEYS.mapBy(_ => false), ended' = Set(),
    record("init", 0, 0, false),
  }

  def isLive(k) = store.get(k).in(Set(Live(true), Live(false)))

  // Without a cookie, a request creates a session
  action create(r, k) = all {
    requests.get(r) == Idle, store.get(k) == Unused,
    store' = store.set(k, Live(false)), requests' = requests.set(r, Using(k)),
    origins' = origins.set(k, k), truth' = truth, ended' = ended,
    record("create", r, k, true),
  }

  // The client sends a cookie, possibly an old one
  action find(r, k) = all {
    requests.get(r) == Idle, store.get(k) != Unused,
    requests' = if (isLive(k)) requests.set(r, Using(k)) else requests,
    store' = store, origins' = origins, truth' = truth, ended' = ended,
    record("find", r, k, isLive(k)),
  }

  // Logs a user in or out by changing an attribute
  action change(r, k, user) = all {
    requests.get(r) == Using(k),
    store' = if (isLive(k)) store.set(k, Live(user)) else store,
    truth' = if (isLive(k)) truth.set(origins.get(k), user) else truth,
    requests' = requests, origins' = origins, ended' = ended,
    record(if (user) "login" else "logout", r, k, isLive(k)),
  }

  // First half of changing the key. Continues with what is stored now, not with what the request has read
  action detach(r, k, user) = all {
    requests.get(r) == Using(k),
    if (store.get(k) == Live(user)) all {
      store' = store.set(k, Gone),
      requests' = requests.set(r, Moving({ origin: origins.get(k), user: user })),
    } else all {
      not(isLive(k)), not(user),
      store' = store, requests' = requests,
    },
    origins' = origins, truth' = truth, ended' = ended,
    record("detach", r, k, isLive(k)),
  }

  action attach(r, k, origin, user) = all {
    requests.get(r) == Moving({ origin: origin, user: user }), store.get(k) == Unused,
    store' = store.set(k, Live(user)), requests' = requests.set(r, Using(k)),
    origins' = origins.set(k, origin), truth' = truth, ended' = ended,
    record("attach", r, k, user),
  }

  action invalidate(r, k) = all {
    requests.get(r) == Using(k),
    store' = store.set(k, Gone), requests' = requests.set(r, Idle),
    ended' = if (isLive(k)) ended.union(Set(origins.get(k))) else ended,
    origins' = origins, truth' = truth,
    record("invalidate", r, k, isLive(k)),
  }

  // The time is up. The repository forgets the session, whoever uses it
  action expire(k) = all {
    isLive(k),
    store' = store.set(k, Gone), ended' = ended.union(Set(origins.get(k))),
    requests' = requests, origins' = origins, truth' = truth,
    record("expire", 0, k, true),
  }

  // The request ends, possibly by a failure in the middle of changing the key
  action finish(r) = all {
    requests.get(r) != Idle,
    requests' = requests.set(r, Idle),
    store' = store, origins' = origins, truth' = truth, ended' = ended,
    record("finish", r, 0, true),
  }

  action step = {
    nondet r = REQUESTS.oneOf()
    nondet k = KEYS.oneOf()
    nondet origin = KEYS.oneOf()
    nondet user = Set(true, false).oneOf()
    any {
      create(r, k), find(r, k), change(r, k, user), detach(r, k, user), attach(r, k, origin, user),
      invalidate(r, k), expire(k), finish(r),
    }
  }

  action stutter = all {
    store' = store, requests' = requests, origins' = origins, truth' = truth, ended' = ended,
    record("none", 0, 0, false),
  }

  // For generating test traces: allows the same transitions as step, but ends sessions less often
  action traceStep = {
    nondet r = REQUESTS.oneOf()
    nondet k = KEYS.oneOf()
    nondet origin = KEYS.oneOf()
    nondet user = Set(true, false).oneOf()
    nondet dice = 1.to(6).oneOf()
    any {
      all { dice <= 2, create(r, k) }, find(r, k), change(r, k, user), detach(r, k, user), attach(r, k, origin, user),
      all { dice == 1, any { invalidate(r, k), expire(k), finish(r) } }, stutter,
    }
  }

  // An invalidated session does not come back, even if another request was changing its key
  val endedStaysEnded = KEYS.forall(k => isLive(k) implies not(origins.get(k).in(ended)))

  // A user who was logged out is not logged in again by a request that had read the old state
  val identityIsCurrent = KEYS.forall(k => and {
    store.get(k) == Live(true) implies truth.get(origins.get(k)),
    store.get(k) == Live(false) implies not(truth.get(origins.get(k))),
  })

  // The old key stops working when the session gets a new one
  val oneKey = KEYS.forall(a => KEYS.forall(b =>
    (a != b and isLive(a) and isLive(b)) implies origins.get(a) != origins.get(b)))

  val safety = and { endedStaysEnded, identityIsCurrent, oneKey }

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    store.in(KEYS.setOfMaps(Set(Unused, Gone, Live(true), Live(false)))),
    requests.in(REQUESTS.setOfMaps(Set(Idle).union(KEYS.map(k => Using(k)))
      .union(tuples(KEYS, Set(true, false)).map(((o, u)) => Moving({ origin: o, user: u }))))),
    origins.in(KEYS.setOfMaps(0.to(4))),
    truth.in(KEYS.setOfMaps(Set(true, false))),
    ended.in(KEYS.powerset()),
    event.in(Set("init", "create", "find", "login", "logout", "detach", "attach", "invalidate", "expire", "finish")),
    eventRequest.in(0.to(3)),
    eventKey.in(0.to(4)),
    eventFlag.in(Set(true, false)),
    KEYS.forall(k => and {
      (store.get(k) == Unused) iff (origins.get(k) == 0),
      // A key that was not used is no origin yet
      store.get(k) == Unused implies and {
        not(truth.get(k)), not(k.in(ended)),
        KEYS.forall(other => origins.get(other) != k),
        REQUESTS.forall(r => requests.get(r) != Using(k)),
      },
      origins.get(k) != 0 implies store.get(origins.get(k)) != Unused,
    }),
    // A session that is being moved is nowhere else
    REQUESTS.forall(r => KEYS.forall(o => Set(true, false).forall(u =>
      requests.get(r) == Moving({ origin: o, user: u }) implies and {
        store.get(o) != Unused, not(o.in(ended)), truth.get(o) == u,
        KEYS.forall(k => isLive(k) implies origins.get(k) != o),
        REQUESTS.forall(other => other != r implies
          Set(true, false).forall(v => requests.get(other) != Moving({ origin: o, user: v }))),
      }))),
    safety,
  }

  // Search targets that must be reachable
  val neverMoved = not(KEYS.exists(k => store.get(k) == Live(true) and origins.get(k) != k))
  val neverRefused = not(event == "login" and not(eventFlag))
}
