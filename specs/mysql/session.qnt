// The client side of one MySQL session, implemented by SessionState.
//
// The server answers every command with either one OK or error packet, or with a result set: the
// columns, any number of rows, and a final OK or error packet. The packets do not say to which
// command they belong, so the client has to keep count. The "wire" variables record what actually
// happened, independently of the client's own view.
module session {
  // Disabled: never use TLS. Preferred: use it if the server supports it. Required: never without it
  type TlsMode = Disabled | Preferred | Required

  // Greeting: waiting for the first packet of the server. Handshake: the TLS handshake is running.
  // Authenticating, Ready, Awaiting the first packet of a response, reading Columns, reading Rows.
  type Phase = Greeting | Handshake | Authenticating | Ready | Awaiting | Columns | Rows | Closed

  var tlsMode: TlsMode
  var phase: Phase
  var tls: bool
  var inTransaction: bool       // as reported by the server in its last OK packet

  var commands: int             // commands sent
  var wireResponses: int        // responses read to their end
  var wireTransaction: bool     // whether the server really has an open transaction
  var wireCleartext: bool       // the password was sent unencrypted
  var wireReused: bool          // the session was handed to another user with an open transaction

  var event: str
  var eventFlag: bool

  action init = {
    nondet mode = Set(Disabled, Preferred, Required).oneOf()
    all {
      tlsMode' = mode, phase' = Greeting, tls' = false, inTransaction' = false,
      commands' = 0, wireResponses' = 0, wireTransaction' = false, wireCleartext' = false,
      wireReused' = false, event' = "init", eventFlag' = false,
    }
  }

  action record(name, flag) = all { event' = name, eventFlag' = flag, tlsMode' = tlsMode }

  action unchanged = all {
    inTransaction' = inTransaction, commands' = commands, wireResponses' = wireResponses,
    wireTransaction' = wireTransaction, wireCleartext' = wireCleartext, wireReused' = wireReused,
  }

  // An attacker can remove the server's support for TLS from the greeting
  action greeting(serverTls) = all {
    phase == Greeting,
    phase' =
      if (tlsMode == Required and not(serverTls)) Closed
      else if (tlsMode != Disabled and serverTls) Handshake
      else Authenticating,
    tls' = false, unchanged, record("greeting", serverTls),
  }

  action tlsEstablished = all {
    phase == Handshake,
    phase' = Authenticating, tls' = true, unchanged, record("tlsEstablished", false),
  }

  val sendsPassword = tls

  // The server asks for the password itself, not for a proof that the client knows it. The client
  // refuses if the connection is not encrypted
  action passwordRequested = all {
    phase == Authenticating,
    phase' = if (sendsPassword) Authenticating else Closed,
    wireCleartext' = (wireCleartext or (sendsPassword and not(tls))),
    tls' = tls, inTransaction' = inTransaction, commands' = commands, wireResponses' = wireResponses,
    wireTransaction' = wireTransaction, wireReused' = wireReused,
    record("passwordRequested", sendsPassword),
  }

  action authenticated = all {
    phase == Authenticating,
    phase' = Ready, tls' = tls, unchanged, record("authenticated", false),
  }

  action send = all {
    phase == Ready, commands < 3,                 // keeps the model finite
    phase' = Awaiting, commands' = commands + 1,
    tls' = tls, inTransaction' = inTransaction, wireResponses' = wireResponses,
    wireTransaction' = wireTransaction, wireCleartext' = wireCleartext, wireReused' = wireReused,
    record("send", false),
  }

  // The last packet of a successful response tells whether a transaction is open
  action ok(transaction) = all {
    phase.in(Set(Awaiting, Rows)),
    phase' = Ready, inTransaction' = transaction, wireTransaction' = transaction,
    wireResponses' = wireResponses + 1,
    tls' = tls, commands' = commands, wireCleartext' = wireCleartext, wireReused' = wireReused,
    record("ok", transaction),
  }

  // An error ends the response, but some errors, such as deadlocks, also end the transaction. The
  // packet does not say so. The client therefore keeps assuming that the transaction is open
  action error(rolledBack) = all {
    phase.in(Set(Awaiting, Rows)),
    phase' = Ready, wireResponses' = wireResponses + 1,
    wireTransaction' = (wireTransaction and not(rolledBack)),
    tls' = tls, inTransaction' = inTransaction, commands' = commands,
    wireCleartext' = wireCleartext, wireReused' = wireReused,
    record("error", rolledBack),
  }

  // The response to a prepared statement ends without telling anything about the transaction
  action prepared = all {
    phase == Awaiting,
    phase' = Ready, wireResponses' = wireResponses + 1,
    tls' = tls, inTransaction' = inTransaction, commands' = commands,
    wireTransaction' = wireTransaction, wireCleartext' = wireCleartext, wireReused' = wireReused,
    record("prepared", false),
  }

  action resultSet = all {
    phase == Awaiting,
    phase' = Columns, tls' = tls, unchanged, record("resultSet", false),
  }

  action columnsRead = all {
    phase == Columns,
    phase' = Rows, tls' = tls, unchanged, record("columnsRead", false),
  }

  // The pool asks whether another user can have the session. If not, it closes the session
  val reusable = phase == Ready and not(inTransaction)

  action giveBack = all {
    phase != Closed,
    phase' = if (reusable) phase else Closed,
    wireReused' = (wireReused or (reusable and (wireTransaction or commands != wireResponses))),
    tls' = tls, inTransaction' = inTransaction, commands' = commands, wireResponses' = wireResponses,
    wireTransaction' = wireTransaction, wireCleartext' = wireCleartext,
    record("giveBack", reusable),
  }

  // I/O error, timeout, malformed packet, or interruption. What is still on the wire is unknown
  action abort = all {
    phase != Closed,
    phase' = Closed, tls' = tls, unchanged, record("abort", false),
  }

  action step = {
    nondet flag = Set(true, false).oneOf()
    any {
      greeting(flag), tlsEstablished, passwordRequested, authenticated, send, ok(flag), error(flag),
      prepared, resultSet, columnsRead, giveBack, abort,
    }
  }

  action stutter = all { phase' = phase, tls' = tls, unchanged, record("none", false) }

  // For generating test traces: allows the same transitions as step, but ends sessions less often.
  // Without stutter, traces would end as soon as the dice allow no transition
  action traceStep = {
    nondet flag = Set(true, false).oneOf()
    nondet dice = 1.to(15).oneOf()
    any {
      greeting(flag), tlsEstablished, all { tls, passwordRequested }, authenticated, send, ok(flag),
      error(flag), prepared, resultSet, columnsRead, all { reusable, giveBack },
      all { dice == 1, any { passwordRequested, giveBack, abort } },
      stutter,
    }
  }

  // A new command is sent only after the previous response was read completely, so that a response
  // is never taken for that of another command
  val oneResponseEach = and {
    phase.in(Set(Ready, Greeting, Handshake, Authenticating)) implies commands == wireResponses,
    phase.in(Set(Awaiting, Columns, Rows)) implies commands == wireResponses + 1,
  }

  // Required TLS never falls back to plaintext
  val tlsWhenRequired =
    (tlsMode == Required and phase.in(Set(Authenticating, Ready, Awaiting, Columns, Rows))) implies tls

  val noCleartextPassword = not(wireCleartext)

  // The client may assume that a transaction is open although it is not, but never the reverse
  val transactionKnown =
    (phase == Ready and wireTransaction) implies inTransaction

  val safety = and {
    oneResponseEach, tlsWhenRequired, noCleartextPassword, transactionKnown, not(wireReused),
  }

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    tlsMode.in(Set(Disabled, Preferred, Required)),
    phase.in(Set(Greeting, Handshake, Authenticating, Ready, Awaiting, Columns, Rows, Closed)),
    tls.in(Set(true, false)),
    inTransaction.in(Set(true, false)),
    commands.in(0.to(3)),
    wireResponses.in(0.to(3)),
    wireTransaction.in(Set(true, false)),
    wireCleartext.in(Set(true, false)),
    wireReused.in(Set(true, false)),
    event.in(Set("init", "greeting", "tlsEstablished", "passwordRequested", "authenticated", "send",
                 "ok", "error", "prepared", "resultSet", "columnsRead", "giveBack", "abort")),
    eventFlag.in(Set(true, false)),
    wireTransaction implies inTransaction,
    safety,
  }

  // Search targets that must be reachable; they show that the properties are not trivially true
  val neverManyCommands = not(phase == Ready and commands == 3)
  val neverAssumedTransaction = not(inTransaction and not(wireTransaction))
}
