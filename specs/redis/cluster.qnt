// How a client finds the node for a command while a cluster moves its slot, implemented by Redirects.
//
// Everything is about one key and its slot. The owner of the slot serves the keys that it still has.
// For others, it answers ASK while the slot is being moved: the client must try the importing node
// once, announced by ASKING, but keep its own map, because the owner has not changed yet. Nodes that
// are not responsible answer MOVED with the owner.
//
// Assumes that at most one move of the slot begins while a command is running. Otherwise, a node
// could mistake an old permission for a current one. That would need two complete moves between an
// answer and the next request.
module cluster {
  pure val NODES = Set(1, 2, 3)
  pure val MAX_REDIRECTS = 5

  // Sending: the command is on its way to the target. Unknown: the connection was lost after sending
  type Phase = Sending | Done | Failed | Unknown

  // The cluster
  var owner: int
  var importing: int            // the node to which the slot is being moved, or 0
  var keyAt: int
  var moves: int                // how many moves have begun since the command started

  // The client
  var phase: Phase
  var known: int                // the owner according to the client's map
  var target: int
  var asking: bool
  var redirects: int

  var executions: int
  var wireWrongNode: bool       // executed on a node that did not have the key

  var event: str
  var eventNode: int
  var eventFlag: bool

  action record(name, node, flag) = all { event' = name, eventNode' = node, eventFlag' = flag }

  action clientUnchanged = all {
    phase' = phase, known' = known, target' = target, asking' = asking, redirects' = redirects,
    executions' = executions, wireWrongNode' = wireWrongNode,
  }

  action clusterUnchanged = all {
    owner' = owner, importing' = importing, keyAt' = keyAt, moves' = moves,
  }

  action init = {
    nondet start = NODES.oneOf()
    nondet destination = NODES.union(Set(0)).oneOf()
    nondet gone = Set(true, false).oneOf()
    nondet guess = NODES.oneOf()
    all {
      destination != start,
      owner' = start, importing' = destination, keyAt' = if (gone and destination != 0) destination else start, moves' = 0,
      phase' = Sending, known' = guess, target' = guess, asking' = false, redirects' = 0,
      executions' = 0, wireWrongNode' = false, event' = "init", eventNode' = guess, eventFlag' = false,
    }
  }

  action beginMove(node) = all {
    importing == 0, node != owner, moves == 0,
    importing' = node, owner' = owner, keyAt' = keyAt, moves' = 1,
    clientUnchanged, record("none", 0, false),
  }

  action moveKey = all {
    importing != 0, keyAt == owner,
    keyAt' = importing, owner' = owner, importing' = importing, moves' = moves,
    clientUnchanged, record("none", 0, false),
  }

  action finishMove = all {
    importing != 0, keyAt == importing,
    owner' = importing, importing' = 0, keyAt' = keyAt, moves' = moves,
    clientUnchanged, record("none", 0, false),
  }

  val executes = or {
    target == owner and keyAt == owner,
    target != owner and target == importing and asking,
  }
  val asks = target == owner and keyAt != owner
  val movedAway = target != owner and not(target == importing and asking)

  // Tries again, unless the limit is reached
  action redirect(node, withAsking, newKnown) = all {
    executions' = executions, wireWrongNode' = wireWrongNode, known' = newKnown,
    if (redirects < MAX_REDIRECTS) all {
      phase' = Sending, target' = node, asking' = withAsking, redirects' = redirects + 1,
    } else all {
      phase' = Failed, target' = target, asking' = asking, redirects' = redirects,
    },
  }

  action ok = all {
    phase == Sending, executes,
    phase' = Done, executions' = executions + 1, wireWrongNode' = (wireWrongNode or keyAt != target),
    known' = known, target' = target, asking' = asking, redirects' = redirects,
    clusterUnchanged, record("ok", 0, false),
  }

  action moved = all {
    phase == Sending, movedAway,
    redirect(owner, false, owner), clusterUnchanged, record("moved", owner, redirects < MAX_REDIRECTS),
  }

  action ask = all {
    phase == Sending, asks,
    redirect(importing, true, known), clusterUnchanged, record("ask", importing, redirects < MAX_REDIRECTS),
  }

  // The node cannot serve the command at the moment, for example because the keys of a command are
  // distributed over two nodes. It has not run the command. The client starts again with its map
  action tryAgain = all {
    phase == Sending,
    redirect(known, false, known), clusterUnchanged, record("tryAgain", known, redirects < MAX_REDIRECTS),
  }

  // The client could not connect, so nothing was sent. It gets a new map, which can be outdated too
  action unreachable(node) = all {
    phase == Sending,
    redirect(node, false, node), clusterUnchanged, record("unreachable", node, redirects < MAX_REDIRECTS),
  }

  // Any other error. The node has not run the command
  action refused = all {
    phase == Sending,
    phase' = Failed, known' = known, target' = target, asking' = asking, redirects' = redirects,
    executions' = executions, wireWrongNode' = wireWrongNode,
    clusterUnchanged, record("refused", 0, false),
  }

  // The connection is lost after sending. Nobody knows whether the node has run the command, so
  // sending it again could run it twice
  action lost(executed) = all {
    phase == Sending, executed implies executes,
    phase' = Unknown, executions' = if (executed) executions + 1 else executions,
    wireWrongNode' = (wireWrongNode or (executed and keyAt != target)),
    known' = known, target' = target, asking' = asking, redirects' = redirects,
    clusterUnchanged, record("lost", 0, false),
  }

  action step = {
    nondet node = NODES.oneOf()
    nondet flag = Set(true, false).oneOf()
    any {
      beginMove(node), moveKey, finishMove, ok, moved, ask, tryAgain, unreachable(node), refused, lost(flag),
      all { phase != Sending, clientUnchanged, clusterUnchanged, record("none", 0, false) },
    }
  }

  // For generating test traces: allows the same transitions as step, but ends commands less often
  action traceStep = {
    nondet node = NODES.oneOf()
    nondet flag = Set(true, false).oneOf()
    nondet dice = 1.to(6).oneOf()
    any {
      beginMove(node), moveKey, finishMove, moved, ask,
      all { dice <= 2, any { ok, tryAgain, unreachable(node) } },
      all { dice == 3, any { refused, lost(flag) } },
      all { clientUnchanged, clusterUnchanged, record("none", 0, false) },
    }
  }

  val safety = and {
    executions <= 1,
    // The user is told the truth
    phase == Done implies executions == 1,
    phase.in(Set(Sending, Failed)) implies executions == 0,
    not(wireWrongNode),
    redirects <= MAX_REDIRECTS,
  }

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    owner.in(NODES),
    importing.in(NODES.union(Set(0))),
    keyAt.in(NODES),
    moves.in(0.to(1)),
    phase.in(Set(Sending, Done, Failed, Unknown)),
    known.in(NODES),
    target.in(NODES),
    asking.in(Set(true, false)),
    redirects.in(0.to(MAX_REDIRECTS)),
    executions.in(0.to(1)),
    wireWrongNode.in(Set(true, false)),
    event.in(Set("init", "none", "ok", "moved", "ask", "tryAgain", "unreachable", "refused", "lost")),
    eventNode.in(NODES.union(Set(0))),
    eventFlag.in(Set(true, false)),
    importing != owner,
    keyAt == owner or keyAt == importing,
    // If the key was moved away after ASK, a move has begun since then, so no other one can follow
    (asking and keyAt != target) implies (moves == 1 and importing != target),
    (asking and owner == target and importing != 0) implies moves == 1,
    safety,
  }

  // Search targets that must be reachable
  val neverDoneAfterAsk = not(phase == Done and asking)
  val neverManyRedirects = not(phase == Done and redirects == MAX_REDIRECTS)
}
