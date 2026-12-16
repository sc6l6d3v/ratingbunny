package com.iscs.ratingbunny.routes

import cats.effect.{Ref, Sync}
import cats.implicits.*

import scala.concurrent.duration.FiniteDuration

/** Caps how many contact-form messages one client IP may send per window.
  *
  * The contact form is public and every message becomes an email, so without a cap a bot can post as many as it likes.
  * State is in memory: a restart forgets it, which is fine for a cap measured in minutes.
  */
final class ContactLimiter[F[_]: Sync] private (max: Int, window: FiniteDuration, hits: Ref[F, Map[String, List[Long]]]):

  /** Records a message from `ip` at `nowMs` and says whether it is within the cap. Refused messages are not recorded. */
  def allow(ip: String, nowMs: Long): F[Boolean] =
    val cutoff = nowMs - window.toMillis
    hits.modify { m =>
      val live   = m.view.mapValues(_.filter(_ > cutoff)).filter(_._2.nonEmpty).toMap
      val recent = live.getOrElse(ip, Nil)
      if recent.sizeIs < max then (live.updated(ip, nowMs :: recent), true)
      else (live, false)
    }

object ContactLimiter:
  def make[F[_]: Sync](max: Int, window: FiniteDuration): F[ContactLimiter[F]] =
    Ref.of[F, Map[String, List[Long]]](Map.empty).map(new ContactLimiter[F](max, window, _))
