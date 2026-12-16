package com.iscs.ratingbunny.routes

import cats.effect.IO
import munit.CatsEffectSuite
import cats.implicits.*
import org.http4s.*
import org.http4s.circe.*
import org.http4s.dsl.io.*
import org.http4s.implicits.*
import org.typelevel.ci.CIString
import io.circe.generic.auto.*
import io.circe.syntax.*
import com.iscs.ratingbunny.domains.{Email, EmailContact}
import cats.effect.unsafe.implicits.global
import scala.concurrent.duration.*

object DummyEmailContact extends EmailContact[IO]:
  def saveEmail(name: String, email: String, subject: String, msg: String): IO[String] = IO.pure("dummyId")

class EmailContactRoutesSuite extends CatsEffectSuite:

  // Create the EmailContactRoutes service with the dummy implementation.
  private val emailRoutes: HttpRoutes[IO] =
    EmailContactRoutes.httpRoutes[IO](DummyEmailContact, ContactLimiter.make[IO](2, 1.hour).unsafeRunSync())
  private val originCI: CIString = CIString("Origin")

  test("POST /api/v3/addMsg with disallowed origin returns response without CORS header"):
    // Create a sample email payload.
    val sampleEmail = Email("John Doe", "john.doe@example.com", "Greetings", "Hello there!")
    // Build the request with a disallowed origin.
    val req = Request[IO](Method.POST, uri"/addMsg")
      .withEntity(sampleEmail.asJson)
      .putHeaders(Header.Raw(originCI, "http://example.com"))

    emailRoutes(req).value.map:
      case Some(resp) =>
        val allowOriginOpt = resp.headers.get(CIString("Access-Control-Allow-Origin"))
        assert(
          allowOriginOpt.isEmpty,
          "Expected no Access-Control-Allow-Origin header for disallowed origin"
        )
      case None =>
        fail("Expected a response even with a disallowed origin")

  private def post(routes: HttpRoutes[IO], ip: String): IO[Status] =
    val req = Request[IO](Method.POST, uri"/addMsg")
      .withEntity(Email("n", "a@b.com", "s", "m").asJson)
      .putHeaders(Header.Raw(CIString("X-Real-IP"), ip))
    routes(req).value.map(_.fold(Status.NotFound)(_.status))

  test("a third message from one IP within the hour is refused with 429; another IP still gets through"):
    for
      limiter <- ContactLimiter.make[IO](2, 1.hour)
      routes = EmailContactRoutes.httpRoutes[IO](DummyEmailContact, limiter)
      codes <- List("1.1.1.1", "1.1.1.1", "1.1.1.1", "2.2.2.2").traverse(post(routes, _))
    yield assertEquals(codes, List(Status.Ok, Status.Ok, Status.TooManyRequests, Status.Ok))

  test("the limiter forgets hits older than the window"):
    for
      l <- ContactLimiter.make[IO](2, 1.hour)
      h = 3600000L
      r <- List(0L, 1L, 2L, h + 1, h + 2, h + 3).traverse(t => l.allow("ip", t))
    yield assertEquals(r, List(true, true, false, true, true, false))

  test("clientIp prefers X-Real-IP and falls back to unknown without a socket"):
    val withHdr = Request[IO]().putHeaders(Header.Raw(CIString("X-Real-IP"), " 9.9.9.9 "))
    assertEquals(EmailContactRoutes.clientIp(withHdr), "9.9.9.9")
    assertEquals(EmailContactRoutes.clientIp(Request[IO]()), "unknown")
