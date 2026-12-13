package com.homebase.security

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.homebase.db.UsersTable
import com.homebase.db.dbQuery
import io.ktor.server.config.ApplicationConfig
import org.jetbrains.exposed.sql.SqlExpressionBuilder.plus
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update

/**
 * JWT issuing + per-user revocation (#654). Each token carries the user's `token_version` as the
 * [VERSION_CLAIM]; `configureAuthentication` rejects a token whose version differs from the DB.
 * [revokeAll] bumps it — every existing session of that user (all devices, iCal feed URLs, image
 * `?token=` links) stops working at once. A token without the claim (issued before #654) counts as
 * version 0, so the rollout logs nobody out.
 */
object Tokens {
    const val VERSION_CLAIM = "tv"

    fun issue(config: ApplicationConfig, username: String, version: Int): String =
        JWT.create()
            .withAudience(config.property("jwt.audience").getString())
            .withIssuer(config.property("jwt.issuer").getString())
            .withClaim("username", username)
            .withClaim(VERSION_CLAIM, version)
            // No `exp`: sessions don't time out — they end only via logout or [revokeAll]
            // (an expiring token kept logging the phone out after 30 days).
            .sign(Algorithm.HMAC256(config.property("jwt.secret").getString()))

    /** The user's current token version, or null if the user doesn't exist (any token is then invalid). */
    suspend fun currentVersion(username: String): Int? = dbQuery {
        UsersTable.select(UsersTable.tokenVersion).where { UsersTable.username eq username }
            .singleOrNull()?.get(UsersTable.tokenVersion)
    }

    /** Bump the user's token version and return the new one — revokes all of their existing tokens. */
    suspend fun revokeAll(username: String): Int? = dbQuery { bumpVersion(username) }

    /**
     * The bump itself, for use INSIDE an open transaction — e.g. together with the password update,
     * so a password change can never commit without revoking the old sessions (#673 review).
     */
    fun bumpVersion(username: String): Int? {
        UsersTable.update({ UsersTable.username eq username }) { it[tokenVersion] = tokenVersion + 1 }
        return UsersTable.select(UsersTable.tokenVersion).where { UsersTable.username eq username }
            .singleOrNull()?.get(UsersTable.tokenVersion)
    }
}
