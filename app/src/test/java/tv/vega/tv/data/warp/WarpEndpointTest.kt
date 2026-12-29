package tv.vega.tv.data.warp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class WarpEndpointTest {
    @Test fun parsesIpv4HostnameAndBracketedIpv6Endpoints() {
        assertEquals(WarpEndpoint("162.159.192.10", 2408), WarpEndpoint.parse("162.159.192.10:2408"))
        assertEquals(WarpEndpoint("engage.cloudflareclient.com", 2408), WarpEndpoint.parse(" engage.cloudflareclient.com:2408 "))
        assertEquals(WarpEndpoint("2606:4700:d0::a29f:c00a", 2408), WarpEndpoint.parse("[2606:4700:d0::a29f:c00a]:2408"))
        assertEquals("[2606:4700:d0::a29f:c00a]:2408", WarpEndpoint("2606:4700:d0::a29f:c00a", 2408).label())
        assertNull(WarpEndpoint.parse(""))
        assertNull(WarpEndpoint.parse("162.159.192.10"))
        assertNull(WarpEndpoint.parse("162.159.192.10:0"))
        assertNull(WarpEndpoint.parse("162.159.192.10:70000"))
        assertNull(WarpEndpoint.parse("[2606:4700::1]"))
        assertNull(WarpEndpoint.parse("bad host:2408"))
        assertNull(WarpEndpoint.parse("162.159.192.10:2408/evil"))
    }

    @Test fun metaRoundTripsAndDropsGarbage() {
        val meta = WarpMeta(
            registered = listOf(
                WarpEndpoint("162.159.192.10", 2408),
                WarpEndpoint("162.159.192.10", 500),
                WarpEndpoint("2606:4700:d0::a29f:c00a", 2408),
            ),
            lastGood = WarpEndpoint("188.114.98.1", 2408),
        )
        val decoded = WarpMeta.decode(meta.encode())
        assertEquals(meta.lastGood, decoded.lastGood)
        assertEquals(meta.registered, decoded.registered)
        assertEquals(WarpMeta(), WarpMeta.decode(""))
        assertEquals(WarpMeta(), WarpMeta.decode("garbage\nreg=not-an-endpoint\ngood=nope"))
    }

    @Test fun registeredEndpointsPutAssignedEdgeFirstOnEveryPort() {
        val eps = warpRegisteredEndpoints(
            v4 = "162.159.192.10:0",
            v6 = "[2606:4700:d0::a29f:c00a]:0",
            host = "engage.cloudflareclient.com:2408",
            ports = listOf(500, 2408, 1701, 4500),
        )
        assertEquals(WarpEndpoint("162.159.192.10", 2408), eps.first())
        assertEquals(WarpEndpoint("162.159.192.10", 500), eps[1])
        for (port in listOf(2408, 500, 1701, 4500)) {
            assertTrue(WarpEndpoint("162.159.192.10", port) in eps)
            assertTrue(WarpEndpoint("engage.cloudflareclient.com", port) in eps)
            assertTrue(WarpEndpoint("2606:4700:d0::a29f:c00a", port) in eps)
        }
        assertEquals(12, eps.size)
        assertEquals(eps.size, eps.distinct().size)
    }

    @Test fun planOrdersLastGoodAssignedEdgeThenSeedBands() {
        val meta = WarpMeta(
            registered = warpRegisteredEndpoints(
                "162.159.192.10:0", "[2606:4700:d0::a29f:c00a]:0", "engage.cloudflareclient.com:2408",
                listOf(2408, 500, 1701, 4500),
            ),
            lastGood = WarpEndpoint("188.114.97.1", 2408),
        )
        val plan = warpCandidatePlan(meta, WarpEndpoint("engage.cloudflareclient.com", 2408))
        // Last good, the assigned edge, then the port-2408 band (188.114.97.1
        // is already first as lastGood), then the assigned edge's other ports.
        assertEquals(
            listOf(
                WarpEndpoint("188.114.97.1", 2408),
                WarpEndpoint("162.159.192.10", 2408),
                WarpEndpoint("188.114.98.1", 2408),
                WarpEndpoint("162.159.192.4", 2408),
                WarpEndpoint("162.159.192.1", 2408),
                WarpEndpoint("162.159.192.3", 2408),
                WarpEndpoint("188.114.96.2", 2408),
                WarpEndpoint("188.114.99.1", 2408),
                WarpEndpoint("2606:4700:d0::a29f:c001", 2408),
                WarpEndpoint("162.159.192.10", 500),
                WarpEndpoint("162.159.192.10", 1701),
                WarpEndpoint("162.159.192.10", 4500),
            ),
            plan.take(12),
        )
        // The next band is the interleaved alternate-port seeds: the first
        // four entries of it already cover 500, 1701 and 4500, and include
        // the IPv6 alternate-port edge.
        val alt = plan.drop(12).take(4)
        assertEquals(
            listOf(
                WarpEndpoint("188.114.97.1", 500),
                WarpEndpoint("2606:4700:d0::a29f:c001", 500),
                WarpEndpoint("188.114.98.1", 1701),
                WarpEndpoint("162.159.192.4", 4500),
            ),
            alt,
        )
        // Even with both a lastGood and a non-seed assigned edge ahead of the
        // seeds, the probed prefix still covers both address families on port
        // 2408, an IPv6 edge on an alternate port, and all three alternate
        // ports.
        val probed = plan.take(WARP_PREFLIGHT_CANDIDATES)
        assertEquals(16, probed.size)
        assertTrue(WarpEndpoint("2606:4700:d0::a29f:c001", 2408) in probed)
        assertTrue(WarpEndpoint("2606:4700:d0::a29f:c001", 500) in probed)
        assertEquals(setOf(500, 1701, 4500), probed.filter { it.port != 2408 }.map { it.port }.toSet())
        // The assigned edge's other registered entries (IPv6, hostname) remain
        // in the plan after the seed bands, never inside the probed prefix.
        assertTrue(WarpEndpoint("2606:4700:d0::a29f:c00a", 2408) in plan)
        assertTrue(WarpEndpoint("2606:4700:d0::a29f:c00a", 2408) !in probed)
        assertTrue(WarpEndpoint("engage.cloudflareclient.com", 2408) in plan)
        assertTrue(WarpEndpoint("engage.cloudflareclient.com", 2408) !in probed)
        assertEquals(plan.size, plan.distinct().size)
    }

    @Test fun oldProfileWithoutMetaUsesOnlyLiteralSeedsInTwoBands() {
        val plan = warpCandidatePlan(WarpMeta(), WarpEndpoint("engage.cloudflareclient.com", 2408))
        // The default hostname is not queued: its addresses are literal seeds.
        assertTrue(plan.none { it.host == "engage.cloudflareclient.com" })
        assertTrue(plan.none { !looksLikeIpLiteral(it.host) })
        // First band: seven IPv4 anycast edges plus one IPv6 edge on 2408.
        val firstBand = plan.take(8)
        assertEquals(7, firstBand.count { it.port == 2408 && !it.host.contains(':') })
        assertEquals(1, firstBand.count { it.port == 2408 && it.host.contains(':') })
        // Second band: alternate UDP ports (500/1701/4500) on several anycast
        // prefixes so a 2408-filtered network still finds a live edge, plus
        // an IPv6 edge on an alternate port so a path whose 2408 is filtered
        // still has a non-IPv4 candidate.
        val secondBand = plan.drop(8).take(8)
        assertEquals(8, secondBand.size)
        assertTrue(secondBand.any { it.port == 500 })
        assertTrue(secondBand.any { it.port == 1701 })
        assertTrue(secondBand.any { it.port == 4500 })
        val secondV6 = secondBand.filter { it.host.contains(':') }
        assertEquals(1, secondV6.size)
        assertTrue(secondV6.single().port in setOf(500, 1701, 4500))
        assertEquals(1, firstBand.count { it.host.contains(':') })
        // One preflight pass covers both bands (16 candidates, no duplicates).
        val probed = resolveProbeCandidates(plan) { emptyList() }
        assertEquals(WARP_PREFLIGHT_CANDIDATES, probed.size)
        assertEquals(plan.take(WARP_PREFLIGHT_CANDIDATES), probed)
        assertEquals(probed.size, probed.distinct().size)
        // Unverified fallback takes only the first candidate of the plan.
        val fallback = warpEndpointsToTry(plan, emptyList())
        assertEquals(plan.take(WARP_MAX_UNVERIFIED_ATTEMPTS), fallback)
        assertEquals(WarpEndpoint("188.114.97.1", 2408), fallback.first())
        assertEquals(1, WARP_MAX_UNVERIFIED_ATTEMPTS)
        assertEquals(2, WARP_MAX_VERIFIED_ATTEMPTS)
    }

    @Test fun altPortSeedsCoverAllThreeAlternatePortsInFourEntries() {
        val alt = warpCandidatePlan(WarpMeta(), WarpEndpoint("engage.cloudflareclient.com", 2408))
            .drop(8)
            .take(4)
        assertEquals(setOf(500, 1701, 4500), alt.map { it.port }.toSet())
    }

    @Test fun customProfileEndpointIsTriedFirst() {
        val plan = warpCandidatePlan(WarpMeta(), WarpEndpoint("203.0.113.9", 2408))
        assertEquals(WarpEndpoint("203.0.113.9", 2408), plan.first())
        assertEquals(WarpEndpoint("188.114.97.1", 2408), plan[1])
    }

    @Test fun resolveCapsAtSixteenCandidatesWithoutDuplicates() {
        val plan = (1..40).map { WarpEndpoint("162.159.192.$it", 2408) }
        val probed = resolveProbeCandidates(plan) { emptyList() }
        assertEquals(WARP_PREFLIGHT_CANDIDATES, probed.size)
        assertEquals(16, probed.distinct().size)
        assertEquals(plan.take(16), probed)
        assertTrue(resolveProbeCandidates(emptyList()) { emptyList() }.isEmpty())
    }

    @Test fun tunnelAttemptsPreferVerifiedEndpointsAndCapBothModes() {
        val plan = (1..20).map { WarpEndpoint("162.159.192.$it", 2408) }
        val verified = listOf(
            WarpEndpoint("188.114.98.1", 2408),
            WarpEndpoint("188.114.97.1", 2408),
            WarpEndpoint("162.159.192.4", 2408),
            WarpEndpoint("162.159.192.5", 2408),
            WarpEndpoint("162.159.192.6", 2408),
        )
        assertEquals(verified.take(WARP_MAX_VERIFIED_ATTEMPTS), warpEndpointsToTry(plan, verified))
        assertEquals(plan.take(WARP_MAX_UNVERIFIED_ATTEMPTS), warpEndpointsToTry(plan, emptyList()))
    }

    @Test fun oneVerifiedHitIsToppedUpFromThePlanSoNoVerifiedHitForcesASingleAttempt() {
        val plan = warpCandidatePlan(WarpMeta())
        val hit = WarpEndpoint("188.114.98.1", 2408)
        val attempts = warpEndpointsToTry(plan, listOf(hit))
        // Verified first, then the first unverified plan entry other than it.
        assertEquals(WARP_MAX_VERIFIED_ATTEMPTS, attempts.size)
        assertEquals(hit, attempts.first())
        assertEquals(plan.first { it != hit }, attempts[1])
        // Two verified hits fill the attempt list with no unverified top-up.
        val second = WarpEndpoint("162.159.192.4", 2408)
        assertEquals(listOf(hit, second), warpEndpointsToTry(plan, listOf(hit, second)))
        // A third verified hit is not tried: the cap bounds a failed assessment.
        val third = WarpEndpoint("188.114.97.1", 2408)
        assertEquals(listOf(hit, second), warpEndpointsToTry(plan, listOf(hit, second, third)))
        // Duplicate verified entries never produce duplicate attempts.
        val dupe = warpEndpointsToTry(plan, listOf(hit, hit))
        assertEquals(listOf(hit, plan.first { it != hit }), dupe)
        assertEquals(dupe.size, dupe.distinct().size)
        // Verified entries are used as given, even when the plan does not
        // contain them (e.g. a resolved literal address).
        val literal = WarpEndpoint("162.159.192.99", 2408)
        assertEquals(listOf(literal, plan[0]), warpEndpointsToTry(plan, listOf(literal)))
    }

    @Test fun resolvesHostnamesToLiteralCandidatesIpv4FirstAndCapsExpansion() {
        val plan = listOf(
            WarpEndpoint("engage.cloudflareclient.com", 2408),
            WarpEndpoint("188.114.96.2", 2408),
        )
        // Resolver order (IPv6 first) must not leak through: WireGuard's own
        // endpoint resolver prefers IPv4, so the probe list does too.
        val resolved = resolveProbeCandidates(plan) { listOf("2606:4700:d0::a29f:c001", "162.159.192.1") }
        assertEquals(
            listOf(
                WarpEndpoint("162.159.192.1", 2408),
                WarpEndpoint("2606:4700:d0::a29f:c001", 2408),
                WarpEndpoint("188.114.96.2", 2408),
            ),
            resolved,
        )
        // A limit is applied to the expanded literals, so one hostname that
        // resolves to two addresses consumes two slots.
        assertEquals(resolved.take(2), resolveProbeCandidates(plan, limit = 2) { listOf("2606:4700:d0::a29f:c001", "162.159.192.1") })
        // Unresolvable hostnames stay in place (and fail during probing).
        assertEquals(plan, resolveProbeCandidates(plan) { emptyList() })
        // A hostname that resolves to an address already probed as a literal
        // does not take a second slot in the candidate list.
        val deduped = resolveProbeCandidates(
            listOf(
                WarpEndpoint("engage.cloudflareclient.com", 2408),
                WarpEndpoint("162.159.192.1", 2408),
                WarpEndpoint("188.114.96.2", 2408),
            ),
        ) { listOf("162.159.192.1") }
        assertEquals(
            listOf(WarpEndpoint("162.159.192.1", 2408), WarpEndpoint("188.114.96.2", 2408)),
            deduped,
        )
        // IPv4/IPv6 literals never hit the resolver.
        val calls = AtomicInteger()
        resolveProbeCandidates(listOf(WarpEndpoint("162.159.192.4", 2408), WarpEndpoint("2606:4700:d0::1", 2408))) {
            calls.incrementAndGet(); emptyList()
        }
        assertEquals(0, calls.get())
        assertTrue(looksLikeIpLiteral("162.159.192.4"))
        assertTrue(looksLikeIpLiteral("2606:4700:d0::1"))
        assertFalse(looksLikeIpLiteral("engage.cloudflareclient.com"))
    }

    @Test fun resolutionIsBoundedSoAHangingResolverCannotStallPreflight() {
        val plan = listOf(WarpEndpoint("slow.example", 2408), WarpEndpoint("162.159.192.4", 2408))
        val started = System.nanoTime()
        val out = resolveProbeCandidates(plan, resolveTimeoutMs = 150L) {
            Thread.sleep(5_000)
            listOf("162.159.192.1")
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        // The slow hostname is kept as-is (it fails during probing) and the
        // literal candidate is still returned without waiting for the lookup.
        assertEquals(plan, out)
        assertTrue("resolve waited ${elapsedMs}ms", elapsedMs < 1_500)
    }

    @Test fun preflightVerifiesEachResolvedLiteralAddressNotTheHostname() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val plan = listOf(
            WarpEndpoint("engage.cloudflareclient.com", 2408),
            WarpEndpoint("188.114.96.2", 2408),
        )
        val v4 = WarpEndpoint("162.159.192.1", 2408)
        val v6 = WarpEndpoint("2606:4700:d0::a29f:c001", 2408)
        val rtt = mapOf(v4 to 300L, v6 to 120L)
        val res = WarpPreflight.findVerified(
            WarpMeta(), null, keys, plan = plan,
            resolveHost = { listOf("2606:4700:d0::a29f:c001", "162.159.192.1") },
        ) { ep, _, _ -> rtt[ep]?.let { WarpPreflight.ProbeHit(ep, it) } }
        // Reported endpoints are literal addresses, never the hostname, and
        // ordered by handshake round-trip time.
        assertEquals(listOf(v6, v4), res.verified)
        assertEquals(3, res.attempts)
        assertTrue(res.verified.none { it.host == "engage.cloudflareclient.com" })
    }

    @Test fun preflightProbesOneFullPassOfSixteenParallelCandidates() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val plan = warpCandidatePlan(WarpMeta())
        val candidates = resolveProbeCandidates(plan) { emptyList() }
        assertEquals(WARP_PREFLIGHT_CANDIDATES, candidates.size)
        // A hit in the alternate-port/IPv6 band is found in the same pass,
        // without a second round trip (and without waiting out the deadline).
        val target = candidates[13]
        assertTrue(target.port != 2408 || target.host.contains(':'))
        val calls = AtomicInteger()
        val res = WarpPreflight.findVerified(WarpMeta(), null, keys) { ep, _, _ ->
            calls.incrementAndGet()
            if (ep == target) WarpPreflight.ProbeHit(ep, 200L) else null
        }
        assertTrue(target in res.verified)
        assertEquals(WARP_PREFLIGHT_CANDIDATES, calls.get())
        assertEquals(WARP_PREFLIGHT_CANDIDATES, res.attempts)
        assertTrue(res.verified.all { it in candidates })
    }

    @Test fun preflightReturnsVerifiedHitsFastestFirst() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val candidates = resolveProbeCandidates(warpCandidatePlan(WarpMeta())) { emptyList() }
        assertEquals(16, candidates.size)
        val calls = AtomicInteger()
        val res = WarpPreflight.findVerified(WarpMeta(), null, keys) { ep, _, _ ->
            calls.incrementAndGet()
            when (ep) {
                // The faster-reading hit answers second on purpose, so the
                // result order must come from RTT, not completion order.
                candidates[2] -> {
                    Thread.sleep(100L)
                    WarpPreflight.ProbeHit(ep, 900L)
                }
                candidates[5] -> {
                    Thread.sleep(20L)
                    WarpPreflight.ProbeHit(ep, 120L)
                }
                else -> {
                    Thread.sleep(1_500L)
                    null
                }
            }
        }
        assertEquals(listOf(candidates[5], candidates[2]), res.verified)
        assertEquals(16, res.attempts)
    }

    @Test fun preflightReportsNothingWhenEveryCandidateIsSilent() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val calls = AtomicInteger()
        val res = WarpPreflight.findVerified(WarpMeta(), null, keys) { _, _, _ ->
            calls.incrementAndGet(); null
        }
        assertTrue(res.verified.isEmpty())
        assertEquals(16, calls.get())
        assertEquals(16, res.attempts)
    }

    @Test fun preflightTriesLastGoodAloneWithAShorterDeadlineBeforeThePass() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val lastGood = WarpEndpoint("188.114.98.1", 2408)
        val meta = WarpMeta(lastGood = lastGood)
        val calls = AtomicInteger()
        val timeouts = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val res = WarpPreflight.findVerified(meta, null, keys) { ep, _, timeoutMs ->
            calls.incrementAndGet()
            timeouts.add(timeoutMs)
            if (ep == lastGood) WarpPreflight.ProbeHit(ep, 140L) else null
        }
        assertEquals(1, calls.get())
        assertEquals(listOf(lastGood), res.verified)
        assertEquals(1, res.attempts)
        assertEquals(listOf(WarpPreflight.QUICK_TIMEOUT_MS), timeouts)
    }

    @Test fun preflightFallsThroughToTheSinglePassWhenLastGoodIsSilent() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val lastGood = WarpEndpoint("188.114.98.1", 2408)
        val meta = WarpMeta(lastGood = lastGood)
        val candidates = resolveProbeCandidates(warpCandidatePlan(meta)) { emptyList() }
        assertEquals(16, candidates.size)
        assertEquals(lastGood, candidates.first())
        val target = candidates.last()
        val calls = AtomicInteger()
        val res = WarpPreflight.findVerified(meta, null, keys) { ep, _, _ ->
            calls.incrementAndGet()
            if (ep == target) WarpPreflight.ProbeHit(ep, 200L) else null
        }
        // 1 quick last-good probe, then one pass of the remaining 15
        // candidates (lastGood is not probed twice).
        assertEquals(16, calls.get())
        assertEquals(listOf(target), res.verified)
        assertEquals(16, res.attempts)
    }

    @Test fun preflightStopsCollectingOnceTheVerifiedAttemptCapIsReached() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val candidates = resolveProbeCandidates(warpCandidatePlan(WarpMeta())) { emptyList() }
        val firstTwo = candidates.take(WARP_MAX_VERIFIED_ATTEMPTS)
        val third = candidates[WARP_MAX_VERIFIED_ATTEMPTS]
        val res = WarpPreflight.findVerified(WarpMeta(), null, keys) { ep, _, _ ->
            when (ep) {
                firstTwo[0] -> {
                    Thread.sleep(10L)
                    WarpPreflight.ProbeHit(ep, 100L)
                }
                firstTwo[1] -> {
                    Thread.sleep(20L)
                    WarpPreflight.ProbeHit(ep, 101L)
                }
                // A faster hit that arrives after the cap is reached, while
                // the grace period is still open, must not be collected.
                third -> {
                    Thread.sleep(150L)
                    WarpPreflight.ProbeHit(ep, 50L)
                }
                // Still "in flight" when the cap is reached; never awaited.
                else -> {
                    Thread.sleep(1_500L)
                    null
                }
            }
        }
        assertEquals(firstTwo, res.verified)
        assertEquals(16, res.attempts)
    }

    @Test fun preflightReturnsAfterAShortGraceOnceAHitIsIn() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val candidates = resolveProbeCandidates(warpCandidatePlan(WarpMeta())) { emptyList() }
        val hit = candidates[0]
        val started = System.nanoTime()
        val res = WarpPreflight.findVerified(WarpMeta(), null, keys, timeoutMs = 5_000L) { ep, _, _ ->
            if (ep == hit) {
                WarpPreflight.ProbeHit(ep, 90L)
            } else {
                // Still in flight when the hit arrives: the pass must finish
                // after the short grace period, not wait for the full timeout.
                Thread.sleep(4_000L)
                null
            }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf(hit), res.verified)
        assertEquals(16, res.attempts)
        assertTrue("waited ${elapsedMs}ms for a hit already in hand", elapsedMs < 3_000)
    }

    @Test fun preflightIgnoresExceptionsThrownByIndividualProbes() {
        val keys = WarpSession.HandshakeKeys(ByteArray(32), ByteArray(32), ByteArray(32))
        val candidates = resolveProbeCandidates(warpCandidatePlan(WarpMeta())) { emptyList() }
        val target = candidates[9]
        val res = WarpPreflight.findVerified(WarpMeta(), null, keys) { ep, _, _ ->
            if (ep == target) WarpPreflight.ProbeHit(ep, 180L)
            else throw IllegalStateException("probe failed for $ep")
        }
        assertEquals(listOf(target), res.verified)
        assertEquals(16, res.attempts)
    }

    @Test fun endpointOverrideRewritesOnlyTheEndpointLine() {
        val ini = """
            [Interface]
            PrivateKey = aaa
            Address = 172.16.0.2/32
            DNS = 1.1.1.1
            IncludedApplications = tv.vega.tv

            [Peer]
            PublicKey = bbb
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = engage.cloudflareclient.com:2408
        """.trimIndent()
        val changed = WarpConfig.withEndpoint(ini, "188.114.98.1:2408")
        assertTrue(changed.contains("Endpoint = 188.114.98.1:2408"))
        assertFalse(changed.contains("engage.cloudflareclient.com"))
        assertTrue(changed.contains("PrivateKey = aaa"))
        assertTrue(changed.contains("IncludedApplications = tv.vega.tv"))
        assertTrue(changed.contains("PublicKey = bbb"))
    }

    @Test fun endpointOverrideAddsLineUnderPeerWhenMissing() {
        val ini = "[Interface]\nPrivateKey = aaa\n[Peer]\nPublicKey = bbb\nAllowedIPs = 0.0.0.0/0\n"
        val changed = WarpConfig.withEndpoint(ini, "162.159.192.4:2408")
        val peerAt = changed.indexOf("[Peer]")
        val epAt = changed.indexOf("Endpoint = 162.159.192.4:2408")
        assertTrue(epAt > peerAt)
        assertFalse(changed.contains("Endpoint = engage"))
    }
}
