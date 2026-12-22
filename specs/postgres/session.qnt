// The client side of one PostgreSQL session, implemented by SessionState.
//
// The client ends every request with Sync. Whatever happens, the server answers it with exactly one
// ReadyForQuery, which also tells the state of the transaction. The client sends nothing else before
// it arrives. The "wire" variables record what actually happened.
module session {
  type TlsMode = Disabled | Preferred | Required

  // Requesting: asked for TLS. Authenticating: until the server accepts the client.
  // Starting: accepted, waiting for the first ReadyForQuery. Awaiting: waiting for the result of a
  // request. Rows: reading rows. Finishing: only ReadyForQuery is missing.
  type Phase = Requesting | Handshake | Authenticating | Starting | Ready | Awaiting | Rows | Finishing | Closed

  // Scram proves that the server knows the password too
  type Scram = NotStarted | Running | Verified

  // Failed: an error occurred, and the server refuses everything until the end of the transaction
  type Transaction = Idle | Active | Failed

  var tlsMode: TlsMode
  var phase: Phase
  var tls: bool
  var scram: Scram
  var transaction: Transaction  // as reported by the server
  var committing: bool

  var requests: int
  var wireReady: int            // ReadyForQuery messages received after the first one
  var wireCleartext: bool       // the password was sent unencrypted
  var wireReused: bool          // the session was handed to another user in a wrong state
  var wireFalseCommit: bool     // the user was told that a failed transaction was committed

  var event: str
  var eventFlag: bool
  var eventTransaction: Transaction

  action record(name, flag, status) = all {
    event' = name, eventFlag' = flag, eventTransaction' = status, tlsMode' = tlsMode,
  }

  action unchanged = all {
    transaction' = transaction, committing' = committing, requests' = requests, wireReady' = wireReady,
    wireCleartext' = wireCleartext, wireReused' = wireReused, wireFalseCommit' = wireFalseCommit,
  }

  action init = {
    nondet mode = Set(Disabled, Preferred, Required).oneOf()
    all {
      tlsMode' = mode, phase' = if (mode == Disabled) Authenticating else Requesting,
      tls' = false, scram' = NotStarted, transaction' = Idle, committing' = false,
      requests' = 0, wireReady' = 0, wireCleartext' = false, wireReused' = false,
      wireFalseCommit' = false, event' = "init", eventFlag' = false, eventTransaction' = Idle,
    }
  }

  // An attacker can claim that the server does not support TLS
  action tlsAnswer(supported) = all {
    phase == Requesting,
    phase' = if (supported) Handshake else if (tlsMode == Required) Closed else Authenticating,
    tls' = tls, scram' = scram, unchanged, record("tlsAnswer", supported, Idle),
  }

  action tlsEstablished = all {
    phase == Handshake,
    phase' = Authenticating, tls' = true, scram' = scram, unchanged, record("tlsEstablished", false, Idle),
  }

  val sendsPassword = tls and scram == NotStarted

  // The server asks for the password itself
  action passwordRequested = all {
    phase == Authenticating,
    phase' = if (sendsPassword) phase else Closed,
    wireCleartext' = (wireCleartext or (sendsPassword and not(tls))),
    tls' = tls, scram' = scram, transaction' = transaction, committing' = committing,
    requests' = requests, wireReady' = wireReady, wireReused' = wireReused,
    wireFalseCommit' = wireFalseCommit, record("passwordRequested", sendsPassword, Idle),
  }

  action scramStarted = all {
    phase == Authenticating, scram == NotStarted,
    phase' = phase, tls' = tls, scram' = Running, unchanged, record("scramStarted", false, Idle),
  }

  action scramVerified = all {
    phase == Authenticating, scram == Running,
    phase' = phase, tls' = tls, scram' = Verified, unchanged, record("scramVerified", false, Idle),
  }

  // A server that does not know the password could skip its proof and just accept the client
  action accepted = all {
    phase == Authenticating,
    phase' = if (scram == Running) Closed else Starting,
    tls' = tls, scram' = scram, unchanged, record("accepted", scram != Running, Idle),
  }

  // The server would answer COMMIT in a failed transaction with success, although it rolls back.
  // Therefore, the client does not send it
  action send(commit) = all {
    phase == Ready, requests < 3,                 // keeps the model finite
    commit implies transaction == Active,
    phase' = Awaiting, requests' = requests + 1, committing' = commit,
    tls' = tls, scram' = scram, transaction' = transaction, wireReady' = wireReady,
    wireCleartext' = wireCleartext, wireReused' = wireReused, wireFalseCommit' = wireFalseCommit,
    record("send", commit, Idle),
  }

  action rows = all {
    phase == Awaiting, not(committing),
    phase' = Rows, tls' = tls, scram' = scram, unchanged, record("rows", false, Idle),
  }

  // The request succeeded or failed. After an error, the server skips everything up to Sync
  action completed(success) = all {
    phase.in(Set(Awaiting, Rows)),
    phase' = Finishing, tls' = tls, scram' = scram,
    // The user learns the result only now
    wireFalseCommit' = (wireFalseCommit or (committing and success and transaction == Failed)),
    transaction' = transaction, committing' = committing, requests' = requests, wireReady' = wireReady,
    wireCleartext' = wireCleartext, wireReused' = wireReused, record("completed", success, Idle),
  }

  action ready(status) = all {
    phase.in(Set(Starting, Finishing)),
    phase' = Ready, transaction' = status, committing' = false,
    wireReady' = if (phase == Finishing) wireReady + 1 else wireReady,
    tls' = tls, scram' = scram, requests' = requests, wireCleartext' = wireCleartext,
    wireReused' = wireReused, wireFalseCommit' = wireFalseCommit, record("ready", false, status),
  }

  val reusable = phase == Ready and transaction == Idle

  action giveBack = all {
    phase != Closed,
    phase' = if (reusable) phase else Closed,
    wireReused' = (wireReused or (reusable and (transaction != Idle or requests != wireReady))),
    tls' = tls, scram' = scram, transaction' = transaction, committing' = committing,
    requests' = requests, wireReady' = wireReady, wireCleartext' = wireCleartext,
    wireFalseCommit' = wireFalseCommit, record("giveBack", reusable, Idle),
  }

  // I/O error, timeout, malformed message, or interruption
  action abort = all {
    phase != Closed,
    phase' = Closed, tls' = tls, scram' = scram, unchanged, record("abort", false, Idle),
  }

  action step = {
    nondet flag = Set(true, false).oneOf()
    nondet status = Set(Idle, Active, Failed).oneOf()
    any {
      tlsAnswer(flag), tlsEstablished, passwordRequested, scramStarted, scramVerified, accepted,
      send(flag), rows, completed(flag), ready(status), giveBack, abort,
    }
  }

  action stutter = all { phase' = phase, tls' = tls, scram' = scram, unchanged, record("none", false, Idle) }

  // For generating test traces: allows the same transitions as step, but ends sessions less often
  action traceStep = {
    nondet flag = Set(true, false).oneOf()
    nondet status = Set(Idle, Active, Failed).oneOf()
    nondet dice = 1.to(15).oneOf()
    any {
      tlsAnswer(flag), tlsEstablished, all { sendsPassword, passwordRequested }, scramStarted,
      scramVerified, all { scram != Running, accepted }, send(flag), rows, completed(flag),
      ready(status), all { reusable, giveBack },
      all { dice == 1, any { passwordRequested, accepted, giveBack, abort } },
      stutter,
    }
  }

  // Every response belongs to the last request
  val oneResponseEach = and {
    phase.in(Set(Awaiting, Rows, Finishing)) implies requests == wireReady + 1,
    phase.in(Set(Requesting, Handshake, Authenticating, Starting, Ready)) implies requests == wireReady,
  }

  val authenticated = phase.in(Set(Starting, Ready, Awaiting, Rows, Finishing))

  val tlsWhenRequired = (tlsMode == Required and (authenticated or phase == Authenticating)) implies tls

  // If the client asked the server to prove itself, it continues only after the proof
  val serverProved = authenticated implies scram != Running

  val safety = and {
    oneResponseEach, tlsWhenRequired, serverProved,
    not(wireCleartext), not(wireReused), not(wireFalseCommit),
  }

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    tlsMode.in(Set(Disabled, Preferred, Required)),
    phase.in(Set(Requesting, Handshake, Authenticating, Starting, Ready, Awaiting, Rows, Finishing, Closed)),
    tls.in(Set(true, false)),
    scram.in(Set(NotStarted, Running, Verified)),
    transaction.in(Set(Idle, Active, Failed)),
    committing.in(Set(true, false)),
    requests.in(0.to(3)),
    wireReady.in(0.to(3)),
    wireCleartext.in(Set(true, false)),
    wireReused.in(Set(true, false)),
    wireFalseCommit.in(Set(true, false)),
    event.in(Set("init", "tlsAnswer", "tlsEstablished", "passwordRequested", "scramStarted",
                 "scramVerified", "accepted", "send", "rows", "completed", "ready", "giveBack", "abort")),
    eventFlag.in(Set(true, false)),
    eventTransaction.in(Set(Idle, Active, Failed)),
    committing implies transaction == Active,
    safety,
  }

  // Search targets that must be reachable
  val neverManyRequests = not(phase == Ready and requests == 2)
  val neverCommitted = not(event == "completed" and eventFlag and committing)
}
