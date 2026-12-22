// The server side of one HTTP/1.1 connection, implemented by Http1ConnectionState.
//
// The server decides from its own view (body, response, keepAlive, draining) whether the
// connection can carry another request. The "wire" variables record what actually happened between
// the peers. They exist only here, so that the properties do not depend on the server's own view.
module http1 {
  type Phase = Idle | Handling | Closed

  // NoBody: the request has none. Awaiting: the client waits for "100 Continue" before sending it.
  // Unread: some of it may still be on the wire. Consumed: read to the end.
  type Body = NoBody | Awaiting | Unread | Consumed

  type Response = NotStarted | Committed | Complete

  var phase: Phase
  var body: Body
  var response: Response
  var keepAlive: bool
  var draining: bool            // the server is shutting down

  var wireBody: bool            // body bytes may still arrive for the current request
  var requests: int             // requests received
  var responses: int            // final responses sent completely
  var lateContinue: bool        // "100 Continue" was sent after the final response had started

  var event: str                // the transition taken, for trace replay

  action init = all {
    phase' = Idle, body' = NoBody, response' = NotStarted, keepAlive' = true, draining' = false,
    wireBody' = false, requests' = 0, responses' = 0, lateContinue' = false, event' = "init",
  }

  action receive(newBody, persistent) = all {
    phase == Idle,
    requests < 3,               // keeps the model finite
    phase' = Handling, body' = newBody, response' = NotStarted, keepAlive' = persistent,
    wireBody' = (newBody != NoBody), requests' = requests + 1,
    draining' = draining, responses' = responses, lateContinue' = lateContinue,
    event' = "receive",
  }

  // The handler starts to read a body that the client holds back
  action sendContinue = all {
    phase == Handling, body == Awaiting, response == NotStarted,
    body' = Unread,
    lateContinue' = (lateContinue or response != NotStarted),
    phase' = phase, response' = response, keepAlive' = keepAlive, draining' = draining,
    wireBody' = wireBody, requests' = requests, responses' = responses,
    event' = "sendContinue",
  }

  // The body was read to its end, by the handler or by the server discarding the rest
  action consumeBody = all {
    phase == Handling, body == Unread,
    body' = Consumed, wireBody' = false,
    phase' = phase, response' = response, keepAlive' = keepAlive, draining' = draining,
    requests' = requests, responses' = responses, lateContinue' = lateContinue,
    event' = "consumeBody",
  }

  action commitResponse = all {
    phase == Handling, response == NotStarted,
    response' = Committed,
    phase' = phase, body' = body, keepAlive' = keepAlive, draining' = draining,
    wireBody' = wireBody, requests' = requests, responses' = responses, lateContinue' = lateContinue,
    event' = "commitResponse",
  }

  action completeResponse = all {
    phase == Handling, response == Committed,
    response' = Complete, responses' = responses + 1,
    phase' = phase, body' = body, keepAlive' = keepAlive, draining' = draining,
    wireBody' = wireBody, requests' = requests, lateContinue' = lateContinue,
    event' = "completeResponse",
  }

  val reusable = and {
    keepAlive, not(draining), response == Complete, or { body == NoBody, body == Consumed },
  }

  // The handler has returned or failed. The connection carries another request only if reusable
  action finishExchange = all {
    phase == Handling,
    phase' = if (reusable) Idle else Closed,
    body' = body, response' = response, keepAlive' = keepAlive, draining' = draining,
    wireBody' = wireBody, requests' = requests, responses' = responses, lateContinue' = lateContinue,
    event' = "finishExchange",
  }

  // Graceful shutdown: close idle connections at once and let requests in progress finish
  action drain = all {
    phase != Closed, not(draining),
    draining' = true, phase' = if (phase == Idle) Closed else phase,
    body' = body, response' = response, keepAlive' = keepAlive,
    wireBody' = wireBody, requests' = requests, responses' = responses, lateContinue' = lateContinue,
    event' = "drain",
  }

  // I/O error, timeout, or the client hanging up
  action abort = all {
    phase != Closed,
    phase' = Closed,
    body' = body, response' = response, keepAlive' = keepAlive, draining' = draining,
    wireBody' = wireBody, requests' = requests, responses' = responses, lateContinue' = lateContinue,
    event' = "abort",
  }

  action step = {
    nondet newBody = Set(NoBody, Awaiting, Unread).oneOf()
    nondet persistent = Set(true, false).oneOf()
    any {
      receive(newBody, persistent), sendContinue, consumeBody, commitResponse, completeResponse,
      finishExchange, drain, abort,
    }
  }

  // For generating test traces: allows the same transitions as step, but ends connections less often,
  // so that the traces are longer
  action traceStep = {
    nondet newBody = Set(NoBody, Awaiting, Unread).oneOf()
    nondet persistent = Set(true, false).oneOf()
    nondet dice = 1.to(15).oneOf()
    any {
      receive(newBody, persistent), sendContinue, consumeBody, commitResponse, completeResponse,
      all { reusable, finishExchange },
      all { dice == 1, any { finishExchange, drain, abort } },
    }
  }

  // Leftover body bytes are never parsed as the next request (request smuggling)
  val noLeftoverBody = phase == Idle implies not(wireBody)

  // Every request is answered exactly once before the next one is read
  val oneResponseEach = and {
    phase == Idle implies responses == requests,
    responses <= requests,
  }

  val noLateContinue = not(lateContinue)

  // No request is accepted after shutdown has begun
  val drainingNeverIdle = draining implies phase != Idle

  val safety = and { noLeftoverBody, oneResponseEach, noLateContinue, drainingNeverIdle }

  // Holds by induction, so safety does not depend on the number of steps
  val inductive = and {
    phase.in(Set(Idle, Handling, Closed)),
    body.in(Set(NoBody, Awaiting, Unread, Consumed)),
    response.in(Set(NotStarted, Committed, Complete)),
    keepAlive.in(Set(true, false)),
    draining.in(Set(true, false)),
    wireBody.in(Set(true, false)),
    requests.in(0.to(3)),
    responses.in(0.to(3)),
    lateContinue.in(Set(true, false)),
    event.in(Set("init", "receive", "sendContinue", "consumeBody", "commitResponse",
                 "completeResponse", "finishExchange", "drain", "abort")),
    phase == Handling implies wireBody == or { body == Awaiting, body == Unread },
    phase == Handling implies requests == responses + (if (response == Complete) 0 else 1),
    safety,
  }

  // Search targets that must be reachable; they show that the properties are not trivially true
  val neverReused = not(phase == Handling and requests == 3)
  val neverDrainedMidRequest = not(draining and phase == Closed and responses == requests and requests > 0)
}
