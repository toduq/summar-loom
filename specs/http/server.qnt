// The HTTP server as a whole, designed for HttpServer and ServerConnection: how connections, their
// threads, the acceptor, the watchdog, and the shutdown work together.
//
// http1.qnt describes what happens on one connection. Here, it is reduced to the phase, which decides
// whether shutdown can close the connection. This specification is about the resources: every
// connection occupies a permit, a socket, and a thread, and must return all of them, whatever the
// client does. Connections use the numbers in turn, so any number of them can be served over time.
//
// Assumes that:
// - every operation on a socket can block forever, and only closing the socket from another thread
//   ends it for certain. This includes reading: it has a timeout, but with TLS, it can also write.
//   How often a slow client can renew the deadline by sending a little more is not limited here;
// - handlers react to interruption. Until shutdown, they can take as long as they want;
// - the server is stopped once.
module server {
  type Socket = NoSocket | Open | Closed

  // As in http1.qnt. Idle: no request, or not received completely
  type Phase = Idle | Handling | Ended

  // NotStarted, Handshake (TLS), ReadHead: before a request. Running, ReadBody, Writing: in the
  // handler. Closing: closes the socket. Unlisting, Releasing: gives back the rest
  type Work = NotStarted | Handshake | ReadHead | Running | ReadBody | Writing | Closing | Unlisting | Releasing

  type Connection = {
    socket: Socket,
    listed: bool,               // in the set of connections, where shutdown and the watchdog find it
    phase: Phase,
    draining: bool,
    work: Work,
    interrupted: bool,          // recorded only while the handler runs
  }

  // Acquiring: waits for a permit. Accepting: has a permit, waits for a client. Accepted: has a
  // socket. Listed: added the connection to the set. Starting: about to start the thread
  type Acceptor = Acquiring | Accepting | Accepted(int) | Listed(int) | Starting(int) | Finished

  // Stopping: the flag is set. Joining: the listening socket is closed, waits for the acceptor.
  // Draining: tells every connection. Awaiting: waits for requests in progress.
  // Terminating: closes what is left. Stopped: stop() has returned, and the watchdog has ended
  type Shutdown = NotStopped | Stopping | Joining | Draining | Awaiting | Terminating | Stopped

  pure val PERMITS = 2
  pure val IDS = Set(1, 2, 3)   // one more than permits, so that exceeding the limit is expressible

  pure val FRESH: Connection = {
    socket: NoSocket, listed: false, phase: Idle, draining: false, work: NotStarted, interrupted: false,
  }

  var connections: int -> Connection
  var permits: int              // free ones
  var acceptor: Acceptor
  var shutdown: Shutdown
  var graceful: bool            // the result of stop(): every request finished in time

  action init = all {
    connections' = IDS.mapBy(_ => FRESH), permits' = PERMITS, acceptor' = Acquiring,
    shutdown' = NotStopped, graceful' = false,
  }

  pure def inHandler(c: Connection): bool = c.work.in(Set(Running, ReadBody, Writing))

  // Work that a client can block forever, unless another thread closes the socket
  pure def canBlock(c: Connection): bool =
    c.work.in(Set(Handshake, ReadHead, ReadBody, Writing, Closing))

  // Work for which the thread sets a deadline that the watchdog enforces
  pure def hasDeadline(c: Connection): bool =
    c.work.in(Set(Handshake, ReadHead, ReadBody, Writing, Closing))

  val stopping = shutdown != NotStopped
  val listening = shutdown.in(Set(NotStopped, Stopping))

  // The watchdog looks at the deadline only, not at the phase: a connection can be blocked although
  // it counts as ended
  def canCutOff(c: Connection): bool = shutdown != Stopped and c.listed and c.hasDeadline()

  // Closes the connection at once if it is idle, else after the current request
  pure def drained(c: Connection): Connection =
    if (c.phase == Ended or c.draining) c
    else if (c.phase == Idle) { ...c, draining: true, phase: Ended, socket: Closed }
    else { ...c, draining: true }

  pure def terminated(c: Connection): Connection =
    { ...c, phase: Ended, socket: Closed, interrupted: c.inHandler() }

  action accepting(target) = all {
    acceptor' = target, shutdown' = shutdown, graceful' = graceful,
  }

  // The acceptor

  action acquire = all {
    acceptor == Acquiring, permits > 0,
    permits' = permits - 1, connections' = connections, accepting(Accepting),
  }

  action accept(i) = all {
    acceptor == Accepting, listening, connections.get(i) == FRESH,
    connections' = connections.set(i, { ...FRESH, socket: Open }), permits' = permits,
    accepting(Accepted(i)),
  }

  // Also happens because the listening socket is closed
  action acceptFailed = all {
    acceptor == Accepting,
    permits' = permits + 1, connections' = connections,
    accepting(if (stopping) Finished else Acquiring),
  }

  // The client is gone before the connection was set up
  action setUpFailed(i) = all {
    acceptor == Accepted(i),
    connections' = connections.set(i, FRESH), permits' = permits + 1,
    accepting(Acquiring),
  }

  action list(i) = all {
    acceptor == Accepted(i),
    connections' = connections.setBy(i, c => { ...c, listed: true }), permits' = permits,
    accepting(Listed(i)),
  }

  // If the server is stopping, shutdown may have looked at the set before the connection was in it
  action recheck(i) = all {
    acceptor == Listed(i),
    connections' = if (stopping) connections.setBy(i, c => drained(c)) else connections,
    permits' = permits, accepting(Starting(i)),
  }

  action startThread(i, tls) = all {
    acceptor == Starting(i),
    connections' = connections.setBy(i, c => { ...c, work: if (tls) Handshake else ReadHead }),
    permits' = permits, accepting(Acquiring),
  }

  // The connection is closed and removed from the set before the permit is returned
  action startFailed(i) = all {
    acceptor == Starting(i),
    connections' = connections.set(i, FRESH), permits' = permits + 1,
    accepting(Acquiring),
  }

  // By the interruption or by the flag
  action acceptorEnds = all {
    acceptor == Acquiring, stopping,
    permits' = permits, connections' = connections, accepting(Finished),
  }

  // The threads of the connections

  action update(i, updated) = all {
    connections' = connections.set(i, updated),
    permits' = permits, acceptor' = acceptor, shutdown' = shutdown, graceful' = graceful,
  }

  action handshakeDone(i) = {
    val c = connections.get(i)
    all { c.work == Handshake, c.socket == Open, update(i, { ...c, work: ReadHead }) }
  }

  // Can succeed on a closed socket, because the request may be buffered
  action receive(i) = {
    val c = connections.get(i)
    all { c.work == ReadHead, c.phase == Idle, update(i, { ...c, work: Running, phase: Handling }) }
  }

  // Closed by the client, timeout, malformed request, or closed by another thread
  action receiveFailed(i) = {
    val c = connections.get(i)
    all { c.work.in(Set(Handshake, ReadHead)), update(i, { ...c, work: Closing }) }
  }

  action handlerReads(i) = {
    val c = connections.get(i)
    all { c.work == Running, update(i, { ...c, work: ReadBody }) }
  }

  action handlerWrites(i) = {
    val c = connections.get(i)
    all { c.work == Running, update(i, { ...c, work: Writing }) }
  }

  // Successfully or not. Handlers can catch the exception and go on. A write to an open socket
  // finishes only if the client reads, so nothing may depend on this action
  action handlerContinues(i) = {
    val c = connections.get(i)
    all { c.work.in(Set(ReadBody, Writing)), update(i, { ...c, work: Running }) }
  }

  action finish(i, reusable) = {
    val c = connections.get(i)
    all {
      c.work == Running,
      update(i,
        if (reusable and c.phase == Handling and not(c.draining))
          { ...c, work: ReadHead, phase: Idle }
        else { ...c, work: Closing, phase: Ended, interrupted: false }),
    }
  }

  // The response could not be completed. The phase changes only after the socket is closed
  action finishAbruptly(i) = {
    val c = connections.get(i)
    all { c.work == Running, update(i, { ...c, work: Closing, interrupted: false }) }
  }

  action closed(i) = {
    val c = connections.get(i)
    all { c.work == Closing, update(i, { ...c, work: Unlisting, socket: Closed, phase: Ended }) }
  }

  action unlist(i) = {
    val c = connections.get(i)
    all { c.work == Unlisting, update(i, { ...c, work: Releasing, listed: false }) }
  }

  // The last step. Whoever gets the permit can rely on the socket being closed
  action release(i) = all {
    connections.get(i).work == Releasing,
    connections' = connections.set(i, FRESH), permits' = permits + 1,
    acceptor' = acceptor, shutdown' = shutdown, graceful' = graceful,
  }

  action cutOff(i) = {
    val c = connections.get(i)
    all { canCutOff(c), c.socket == Open, update(i, { ...c, socket: Closed }) }
  }

  // Shutdown

  action proceed(target, result) = all {
    shutdown' = target, graceful' = result,
    connections' = connections, permits' = permits, acceptor' = acceptor,
  }

  action stop = all { shutdown == NotStopped, proceed(Stopping, false) }

  action closeListener = all { shutdown == Stopping, proceed(Joining, false) }

  action joined = all { shutdown == Joining, acceptor == Finished, proceed(Draining, false) }

  action drain(i) = all {
    shutdown == Draining, connections.get(i).listed,
    update(i, drained(connections.get(i))),
  }

  action allDrained = all {
    shutdown == Draining,
    IDS.forall(i => connections.get(i).listed implies drained(connections.get(i)) == connections.get(i)),
    proceed(Awaiting, false),
  }

  // All permits are free
  action allFinished = all { shutdown == Awaiting, permits == PERMITS, proceed(Terminating, true) }

  action shutdownTimeout = all { shutdown == Awaiting, proceed(Terminating, false) }

  // The thread that stops the server is interrupted. It does not wait any longer, not even for the
  // acceptor, which can still add a connection
  action shutdownInterrupted = all { shutdown.in(Set(Joining, Awaiting)), proceed(Terminating, false) }

  action terminate(i) = all {
    shutdown == Terminating, connections.get(i).listed,
    update(i, terminated(connections.get(i))),
  }

  // A connection that was just added to the set may have been missed
  action allTerminated = all {
    shutdown == Terminating,
    IDS.forall(i => or {
      not(connections.get(i).listed), terminated(connections.get(i)) == connections.get(i),
      acceptor == Listed(i),
    }),
    proceed(Stopped, graceful),
  }

  action step = {
    nondet i = IDS.oneOf()
    nondet flag = Set(true, false).oneOf()
    any {
      acquire, accept(i), acceptFailed, setUpFailed(i), list(i), recheck(i), startThread(i, flag),
      startFailed(i), acceptorEnds,
      handshakeDone(i), receive(i), receiveFailed(i), handlerReads(i), handlerWrites(i),
      handlerContinues(i), finish(i, flag), finishAbruptly(i), closed(i), unlist(i), release(i),
      cutOff(i),
      stop, closeListener, joined, drain(i), allDrained, allFinished, shutdownTimeout,
      shutdownInterrupted, terminate(i), allTerminated,
    }
  }

  // Connections that have not returned their permit yet
  val live = IDS.filter(i => connections.get(i) != FRESH)

  // Every permit is free, or held by exactly one connection or by the acceptor: none is lost or
  // returned twice
  val permitsBalanced =
    permits + live.size() + (if (acceptor == Accepting) 1 else 0) == PERMITS

  // The real limit is on sockets, not on permits
  val socketsLimited = IDS.filter(i => connections.get(i).socket == Open).size() <= PERMITS

  // A thread that gives back its connection has closed the socket before
  val noSocketLeak = IDS.forall(i =>
    connections.get(i).work.in(Set(Unlisting, Releasing)) implies connections.get(i).socket == Closed)

  // Nothing blocks forever: whatever does not end by itself can be cut off, even while the server
  // stops, and handlers have been interrupted once it has stopped
  val noEndlessWait = IDS.forall(i => {
    val c = connections.get(i)
    and {
      (c.canBlock() and c.socket == Open) implies canCutOff(c),
      (shutdown == Stopped and c.inHandler()) implies c.interrupted,
    }
  })

  // Shutdown lets requests in progress finish, until the time is up
  val requestsNotCut = IDS.forall(i => {
    val c = connections.get(i)
    (c.inHandler() and c.phase == Ended) implies shutdown.in(Set(Terminating, Stopped))
  })

  // While shutdown waits, no connection can start another request
  val noneOverlooked = shutdown == Awaiting implies IDS.forall(i => {
    val c = connections.get(i)
    c.listed implies or { c.draining and c.phase == Handling, c.phase == Ended }
  })

  // stop() reports success only if nothing is left
  val resultIsTrue = graceful implies and {
    shutdown.in(Set(Terminating, Stopped)), live == Set(), acceptor == Finished,
  }

  // Afterwards, no socket is open. If stop() was interrupted, the acceptor may take a moment longer
  val nothingAfterStop =
    (shutdown == Stopped and acceptor.in(Set(Acquiring, Accepting, Finished))) implies
      IDS.forall(i => connections.get(i).socket != Open)

  val safety = and {
    permitsBalanced, socketsLimited, noSocketLeak, noEndlessWait, requestsNotCut, noneOverlooked,
    resultIsTrue, nothingAfterStop,
  }

  // The states in which a connection can be: its work, with the phase and the socket. Other threads
  // end a connection only together with its socket
  pure def states(work: Set[Work], phases: Set[(Phase, Socket)]): Set[Connection] =
    tuples(work, phases, Set(true, false)).map(((w, p, d)) => {
      socket: p._2, listed: w != Releasing, phase: p._1, draining: d, work: w,
      interrupted: w.in(Set(Running, ReadBody, Writing)) and p._1 == Ended,
    })

  pure val POSSIBLE = Set(FRESH, { ...FRESH, socket: Open }).union(
    states(Set(NotStarted, Handshake, ReadHead), Set((Idle, Open), (Idle, Closed), (Ended, Closed)))
  ).union(
    states(Set(Running, ReadBody, Writing), Set((Handling, Open), (Handling, Closed), (Ended, Closed)))
  ).union(
    states(Set(Closing), tuples(Set(Idle, Handling, Ended), Set(Open, Closed)))
  ).union(
    states(Set(Unlisting, Releasing), Set((Ended, Closed)))
  )

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    acceptor.in(Set(Acquiring, Accepting, Finished).union(IDS.map(i => Accepted(i)))
      .union(IDS.map(i => Listed(i))).union(IDS.map(i => Starting(i)))),
    shutdown.in(Set(NotStopped, Stopping, Joining, Draining, Awaiting, Terminating, Stopped)),
    graceful.in(Set(true, false)),
    permits.in(0.to(PERMITS)),
    connections.in(IDS.setOfMaps(POSSIBLE)),
    acceptor == Finished implies stopping,
    shutdown.in(Set(Draining, Awaiting)) implies acceptor == Finished,
    IDS.forall(i => {
      val c = connections.get(i)
      and {
        (c != FRESH and not(c.listed) and c.work == NotStarted) iff acceptor == Accepted(i),
        (c.listed and c.work == NotStarted) iff acceptor.in(Set(Listed(i), Starting(i))),
        c.draining implies c.phase != Idle,
        // Only shutdown ends a connection before its thread does
        (c.draining or (c.phase == Ended and not(c.work.in(Set(Closing, Unlisting, Releasing)))))
          implies stopping,
        (shutdown == Stopped and c.listed) implies (terminated(c) == c or acceptor == Listed(i)),
      }
    }),
    safety,
  }

  // Search targets that must be reachable
  val neverFull = permits > 0 or acceptor == Accepting
  val neverGraceful = not(shutdown == Stopped and graceful)
  val neverInterruptedHandler = not(IDS.exists(i => connections.get(i).interrupted))
  val neverBlockedAfterEnd = not(IDS.exists(i =>
    connections.get(i).work == Closing and connections.get(i).phase == Ended and connections.get(i).socket == Open))
  val neverLateConnection = not(shutdown == Stopped and acceptor.in(IDS.map(i => Listed(i))))

  // What happens in the end. Only this part needs assumptions about progress: threads continue unless
  // they are blocked, the watchdog runs, and interrupted handlers end. In particular, nothing is assumed
  // about clients, or about handlers that were not interrupted

  val everything = (connections, permits, acceptor, shutdown, graceful)

  def isClosed(i) = connections.get(i).socket == Closed

  temporal fairness = and {
    weakFair(acceptorEnds, everything),
    weakFair(all { not(listening), acceptFailed }, everything),
    weakFair(closeListener, everything), weakFair(joined, everything), weakFair(allDrained, everything),
    weakFair(any { allFinished, shutdownTimeout }, everything), weakFair(allTerminated, everything),
    IDS.forall(i => and {
      weakFair(any { list(i), setUpFailed(i) }, everything),
      weakFair(recheck(i), everything),
      weakFair(any { startThread(i, false), startFailed(i) }, everything),
      weakFair(all { isClosed(i), any { receiveFailed(i), handlerContinues(i), closed(i) } }, everything),
      strongFair(all { connections.get(i).interrupted, finish(i, false) }, everything),
      weakFair(unlist(i), everything), weakFair(release(i), everything),
      weakFair(cutOff(i), everything), weakFair(drain(i), everything), weakFair(terminate(i), everything),
    })
  }

  // stop() returns, and then every thread ends
  temporal stops = always(stopping implies eventually(shutdown == Stopped and live == Set()))

  // A connection that is being closed gives everything back, even if the client blocks the last write
  temporal closes = always(IDS.forall(i =>
    connections.get(i).work == Closing implies eventually(connections.get(i) == FRESH)))

  temporal progress = fairness implies and { stops, closes }
}
