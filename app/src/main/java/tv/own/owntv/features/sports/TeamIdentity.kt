package tv.own.owntv.features.sports

import tv.own.owntv.core.sports.FollowedTeam

/**
 * Whether two follows are the same team. A team id is only unique inside its league (the NFL's 12 and a
 * college 12 are different teams of the same sport), so the league has to agree whenever both sides know it.
 */
fun FollowedTeam.same(other: FollowedTeam): Boolean = key == other.key && (league == null || other.league == null || league == other.league)
