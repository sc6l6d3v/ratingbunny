package com.iscs.ratingbunny.routes

import cats.effect.{Async, Sync}
import cats.implicits.*
import com.iscs.ratingbunny.domains.{Email, EmailContact}
import com.typesafe.scalalogging.Logger
import io.circe.generic.auto.*
import org.http4s.circe.CirceEntityCodec.{circeEntityDecoder, circeEntityEncoder}
import org.http4s.{HttpRoutes, Request}
import org.http4s.dsl.Http4sDsl
import org.typelevel.ci.CIString

object EmailContactRoutes:
  private val L = Logger[this.type]

  /** The visitor's IP: the proxy in front of the app sets X-Real-IP; without it, the connecting socket's address. */
  def clientIp[F[_]](req: Request[F]): String =
    req.headers
      .get(CIString("X-Real-IP"))
      .map(_.head.value.trim)
      .filter(_.nonEmpty)
      .orElse(req.remoteAddr.map(_.toString))
      .getOrElse("unknown")

  def httpRoutes[F[_]: Async](E: EmailContact[F], limiter: ContactLimiter[F]): HttpRoutes[F] =
    val dsl = Http4sDsl[F]
    import dsl.*
    val svc = HttpRoutes.of[F]:
      case req @ POST -> Root / "addMsg" =>
        val ip = clientIp(req)
        for
          now     <- Async[F].realTime
          allowed <- limiter.allow(ip, now.toMillis)
          resp <-
            if !allowed then Sync[F].delay(L.warn(s""""addMsg refused: rate limit" ip=$ip""")) *> TooManyRequests()
            else
              for
                email   <- req.as[Email]
                _       <- Sync[F].delay(L.info(s""""request" ip=$ip ${email.name} ${email.email} ${email.subject} ${email.msg}"""))
                emailId <- E.saveEmail(email.name, email.email, email.subject, email.msg)
                ok      <- Ok(emailId)
              yield ok
        yield resp
    CORSSetup.methodConfig(svc)
