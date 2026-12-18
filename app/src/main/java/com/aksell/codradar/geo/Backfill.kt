package com.aksell.codradar.geo

import com.aksell.codradar.db.MatchRow
import com.aksell.codradar.db.ServerRow

/**
 * Pure planning of location backfills (the database applies the plan in one transaction).
 * Only fills what is empty or upgrades a guess (subnet24/inferred) to an exact answer;
 * a row that already has an exact/online location is never touched. Nothing is deleted.
 */
object Backfill {
    data class ServerFix(val ip: String, val loc: Location)
    data class Place(val country: String?, val city: String?, val locSource: String?)

    /** Where a match was played: its server's current location, else the match's own copy (DB v2). */
    fun place(m: MatchRow, s: ServerRow?): Place =
        if (s != null && !empty(s.country, s.city)) Place(s.country, s.city, s.locSource)
        else Place(m.country, m.city, m.locSource)

    data class MatchFix(val matchId: Long, val country: String, val city: String, val source: String?)

    private fun empty(country: String?, city: String?) = country.isNullOrBlank() && city.isNullOrBlank()

    fun servers(servers: List<ServerRow>, lookup: LocationLookup): List<ServerFix> = servers.mapNotNull { s ->
        val isEmpty = empty(s.country, s.city)
        val isGuess = !isEmpty && Location.isApproxCode(s.locSource)
        if (!isEmpty && !isGuess) return@mapNotNull null
        val l = lookup.lookup(s.ip) ?: return@mapNotNull null
        if (isGuess && !Location.isExactCode(l.source.code)) return@mapNotNull null    // keep the old guess
        ServerFix(s.ip, if (l.asn == null && s.asn != null) l.copy(asn = s.asn) else l)
    }

    /** Matches whose own location is empty (or a guess) take their server's current location. */
    fun matches(matches: List<MatchRow>, serversByIp: Map<String, ServerRow>): List<MatchFix> = matches.mapNotNull { m ->
        val s = serversByIp[m.serverIp] ?: return@mapNotNull null
        if (empty(s.country, s.city)) return@mapNotNull null
        val mEmpty = empty(m.country, m.city)
        val upgrade = !mEmpty && Location.isApproxCode(m.locSource) && Location.isExactCode(s.locSource)
        if (!mEmpty && !upgrade) return@mapNotNull null
        if (m.country == s.country && m.city == s.city && m.locSource == s.locSource) return@mapNotNull null
        MatchFix(m.id, s.country.orEmpty(), s.city.orEmpty(), s.locSource)
    }

    /** Applies server fixes to rows in memory (so match planning sees the new values). */
    fun apply(servers: List<ServerRow>, fixes: List<ServerFix>): List<ServerRow> {
        val byIp = fixes.associateBy { it.ip }
        return servers.map { s ->
            val f = byIp[s.ip] ?: return@map s
            s.copy(country = f.loc.country, city = f.loc.city, locSource = f.loc.source.code, asn = f.loc.asn ?: s.asn)
        }
    }
}
