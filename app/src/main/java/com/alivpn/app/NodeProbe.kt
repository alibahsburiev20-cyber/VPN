package com.alivpn.app

import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Ranks public nodes by basic TCP reachability before the sing-box handshake.
 * A reachable TCP port is only a quick filter; VPNService still verifies a
 * real tunnel by requesting an external IP through the established tunnel.
 */
object NodeProbe {
    private const val PROBE_LIMIT = 120
    private const val PREFERRED_LIMIT = 40
    private const val FALLBACK_LIMIT = 8
    private const val CONNECT_TIMEOUT_MS = 1_800

    fun rank(nodes: List<NodeCandidate>): List<NodeCandidate> {
        if (nodes.size <= 1) return nodes

        val probeSet = nodes.take(PROBE_LIMIT)
        val pool = Executors.newFixedThreadPool(minOf(24, probeSet.size.coerceAtLeast(1)))
        val results = try {
            val tasks = probeSet.mapIndexed { index, node ->
                pool.submit(Callable {
                    val started = System.nanoTime()
                    val reachable = runCatching {
                        Socket().use { socket ->
                            socket.connect(
                                InetSocketAddress(node.server, node.port),
                                CONNECT_TIMEOUT_MS,
                            )
                        }
                        true
                    }.getOrDefault(false)
                    if (reachable) index to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    else null
                })
            }
            tasks.mapNotNull { task ->
                runCatching { task.get(4, TimeUnit.SECONDS) }.getOrNull()
            }.sortedBy { it.second }.map { probeSet[it.first] }
        } finally {
            pool.shutdownNow()
        }

        val reachableUris = results.mapTo(HashSet()) { it.uri }
        val fallback = nodes.asSequence()
            .filter { it.uri !in reachableUris }
            .take(FALLBACK_LIMIT)
            .toList()

        return (results.take(PREFERRED_LIMIT) + fallback).distinctBy { it.uri }
            .ifEmpty { nodes.take(PREFERRED_LIMIT + FALLBACK_LIMIT) }
    }
}
