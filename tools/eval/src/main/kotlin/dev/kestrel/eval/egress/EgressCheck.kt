package dev.kestrel.eval.egress

import dev.kestrel.eval.report.EgressSummary

/**
 * One connection of Kestrel's: its protocol, its remote address and port, its name, its packets and IP bytes, and whether
 * it is web traffic ([WebAccess]) and no provider's.
 */
data class Connection(val protocol: String, val remote: String, val port: Int, val name: String?, val packets: Int, val bytes: Long, val web: Boolean = false) {
    /** The host that the check and the results name the connection by: its name, or its remote address without one. */
    val host: String get() = name ?: remote
}

/**
 * The egress check's result: Kestrel's connections, the failures, and the names that Kestrel's own DNS queries asked for,
 * each with its number of queries ([queries], and [webQueries] for those of web research). [text] is `egress.txt`, which holds host names and counts only and stays
 * out of git; [hosts] are the connections' hosts with their number of connections, which the results name (plan 8I, M7),
 * and [webHosts] those of the web traffic, which stand apart everywhere.
 */
data class EgressResult(
    val connections: List<Connection>,
    val failures: List<String>,
    val queries: Map<String, Int> = emptyMap(),
    /** The other UIDs' destinations with their number of connections, which [OtherUids.Recorded] keeps as information (plan 9B, decision 6). */
    val others: Map<String, Int> = emptyMap(),
    val webQueries: Map<String, Int> = emptyMap(),
) {
    val passed: Boolean get() = failures.isEmpty()

    val hosts: Map<String, Int> get() = counted(web = false)

    val webHosts: Map<String, Int> get() = counted(web = true)

    private fun counted(web: Boolean) = connections.filter { it.web == web }.groupingBy { it.host }.eachCount().toSortedMap()

    /** The result in a report, counts and hosts only. */
    fun summary(): EgressSummary = EgressSummary(passed, connections.size, failures.size, hosts = hosts, webHosts = webHosts)

    fun text(): String = buildString {
        val (web, providers) = connections.partition { it.web }
        fun hosts(word: String, of: List<Connection>) {
            for ((host, list) in of.groupBy { it.host }.toSortedMap()) append("$word $host connections=${list.size} bytes=${list.sumOf { it.bytes }}\n")
        }
        hosts("host", providers)
        for ((name, count) in queries.toSortedMap()) append("dns $name queries=$count\n")
        hosts("web-host", web)
        for ((name, count) in webQueries.toSortedMap()) append("web-dns $name queries=$count\n")
        for ((destination, count) in others.toSortedMap()) append("other $destination connections=$count\n")
        for (failure in failures) append("failure $failure\n")
        append("result ${if (passed) "pass" else "fail"} connections=${connections.size} failures=${failures.size}\n")
    }
}

/** What the egress check does with the packets of UIDs other than Kestrel's (plan 9B, decision 6, amendment A39). */
sealed interface OtherUids {
    /** Every packet of another UID fails, as on the owner's and the clean AVDs. */
    object Refused : OtherUids

    /**
     * They are recorded as information, never judged: on the benchmark AVD, where AndroidWorld's apps and Android itself
     * (UID -1) run beside Kestrel, and in a series with web access, whose capture holds WebView's own package too.
     */
    object Recorded : OtherUids
}

/**
 * What a series may reach on the web (web research plan, decision 8). [open]: the series runs with Full network access,
 * so its rounds may read web pages. [hosts]: the hosts that Kestrel's gateway recorded for its web requests since the
 * capture began, as host names or numeric addresses.
 */
class WebAccess(val open: Boolean, hosts: List<String>) {
    // An IPv6 address as the capture's reader writes it, with all eight groups.
    val hosts: Set<String> = hosts.map { host ->
        val halves = host.lowercase().split("::").map { half -> half.split(':').filter { it.isNotEmpty() } }
        if (halves.size == 1) host.lowercase() else (halves[0] + List(8 - halves[0].size - halves[1].size) { "0" } + halves[1]).joinToString(":")
    }.toSortedSet()

    companion object {
        /** A series with Restricted network access, in which the gateway must have recorded no web request. */
        val CLOSED = WebAccess(false, emptyList())
    }
}

/**
 * The egress check (design D11 of sub-project 6): a connection passes when its name is on the device's allowlist or
 * matches the model download's hosts (`*.domain` covers every host below the domain). Its name is its ClientHello's
 * server_name; without one, the capture's DNS answers for its remote address name it, and it passes only when every name
 * that answered for that address is allowed. A connection without a name, one outside both lists, any packet of another
 * UID than Kestrel's, and any record of Kestrel's or of no UID that the reader could not read (ICMP among them) fail.
 * Two kinds of traffic to and from PCAPdroid's DNS servers are exempt from these rules, whatever their UID, because
 * Android's resolver sends them under its own UID: UDP on port 53, which is read for its answers, and a TCP connection
 * on port 853 without a byte of payload in either direction, which is Android's probe for DNS over TLS that PCAPdroid's
 * `auto_block_private_dns` resets. A port-853 connection that carries any payload is judged like any other. A DNS query
 * of Kestrel's UID or of none, which Kestrel's own code sent past the resolver, is judged by the names that it asks for,
 * because a name carries data to its domain's name server even when no connection follows: each name must be allowed,
 * and a query that the check cannot read fails. The resolver's own queries, under its UID, stay exempt.
 *
 * In a series with web access ([WebAccess]), a connection or a query also passes when its name, or the address of a
 * connection without one, is a host that the gateway recorded for a web request; it is web traffic then, unless the
 * allowlist names it, and stands apart. So a connection past the gateway's own record fails. In a series without web access, any recorded web host fails, and all other rules stay as they are.
 *
 * Kestrel's own update has GitHub's hosts for itself (D57), and an evaluation makes no update. The allowlist never names them
 * for it, and [judge]'s `updateHosts`, those of the update's requests that the gateway recorded, fail every series: some
 * of them are also a provider's or the model download's, so that a connection alone would not tell.
 *
 * On the benchmark AVD (plan 9B, decision 6), other apps and Android itself run beside Kestrel, so [others] says what
 * their packets do ([OtherUids]): fail, as everywhere else, or be recorded as information.
 */
object EgressCheck {
    fun judge(packets: List<Packet>, uid: Int, hosts: List<String>, modelHosts: List<String>, others: OtherUids = OtherUids.Refused, web: WebAccess = WebAccess.CLOSED, updateHosts: List<String> = emptyList()): EgressResult {
        val known = Known(hosts + modelHosts, if (web.open) web.hosts else emptySet())
        val readable = packets.filter { it.problem == null }
        val dns = readable.filter { dnsOfPcapdroid(it) }
        val names = HashMap<String, java.util.SortedSet<String>>()
        for (packet in dns) if (packet.sourcePort == 53) for ((address, name) in Names.dnsAnswers(packet.payload)) names.getOrPut(address) { sortedSetOf() }.add(name)
        val probes = readable.filter { privateDnsProbe(it) }.groupBy { key(it) }.values.filter { flow -> flow.all { it.payload.isEmpty() } }.flatten()
        val queries = dns.filter { it.destinationPort == 53 && Pcapdroid.dnsServer(it.destination) && (it.uid == null || it.uid == uid) }
        val asked = sortedMapOf<String, Int>()
        var unread = 0
        for (query in queries) {
            val names = Names.dnsQuestions(query.payload)
            if (names == null) unread++ else names.forEach { asked.merge(it, 1, Int::plus) }
        }
        val exempt = (dns + probes).toHashSet()
        val rest = packets.filter { it !in exempt }
        val failures = mutableListOf<String>()
        val unrecorded = if (web.open) " and is no web host that the gateway recorded" else ""
        if (!web.open && web.hosts.isNotEmpty()) failures.add("the gateway recorded web requests in a series without web access: ${web.hosts.joinToString()}")
        if (updateHosts.isNotEmpty()) failures.add("the gateway recorded requests of Kestrel's own update, which no evaluation makes: ${updateHosts.joinToString()}")
        val foreign = rest.filter { it.uid != null && it.uid != uid }
        val recorded = sortedMapOf<String, Int>()
        when (others) {
            OtherUids.Refused -> for ((other, count) in foreign.groupingBy { it.uid }.eachCount()) failures.add("$count packet(s) of UID $other, not Kestrel's")
            OtherUids.Recorded -> for ((other, list) in foreign.groupBy { it.uid }.toSortedMap(compareBy { it })) {
                for (connection in connections(list.filter { it.problem == null }, names, Known(emptyList(), emptySet()))) recorded.merge("UID $other ${connection.host} port ${connection.port}", 1, Int::plus)
            }
        }
        val kestrels = rest.filter { it.uid == null || it.uid == uid }
        for ((problem, count) in kestrels.filter { it.problem != null }.groupingBy { it.problem }.eachCount()) failures.add("$count record(s) that the check cannot judge: $problem")
        val connections = connections(kestrels.filter { it.problem == null }, names, known)
        for (connection in connections) {
            val name = connection.name
            when {
                name == null -> failures.add("${connection.protocol} ${connection.remote} port ${connection.port} has no name")
                !known.has(name) -> failures.add("$name is not on the allowlist$unrecorded")
            }
        }
        val (webAsked, otherAsked) = asked.entries.partition { (name, _) -> known.isWeb(name) }
        for ((name, _) in otherAsked) if (!known.has(name)) failures.add("a DNS query of Kestrel's for $name, which is not on the allowlist$unrecorded")
        if (unread > 0) failures.add("$unread DNS ${if (unread == 1) "query" else "queries"} of Kestrel's that the check cannot read")
        fun counts(entries: List<Map.Entry<String, Int>>) = entries.associate { it.key to it.value }
        return EgressResult(connections, failures, counts(otherAsked), recorded, counts(webAsked))
    }

    /** The names that pass: those of the allowlist's [patterns], and the [web] hosts, which are web traffic. */
    private class Known(private val patterns: List<String>, private val web: Set<String>) {
        fun isWeb(name: String): Boolean = name in web && !allowed(name, patterns)

        fun has(name: String): Boolean = name in web || allowed(name, patterns)
    }

    /**
     * [packets]' connections, each named by its ClientHello, or else by the DNS [names] of its remote address, or else by
     * that address when it is a web host itself.
     */
    private fun connections(packets: List<Packet>, names: Map<String, Set<String>>, known: Known): List<Connection> {
        val flows = LinkedHashMap<String, MutableList<Packet>>()
        for (packet in packets) flows.getOrPut(key(packet)) { mutableListOf() }.add(packet)
        return flows.values.map { flow ->
            val first = flow.first()
            val hello = flow.filter { it.protocol == PcapReader.TCP && it.source == first.source }.firstNotNullOfOrNull { Names.sni(it.payload) }
            val answered = names[first.destination].orEmpty()
            val name = hello ?: answered.firstOrNull { !known.has(it) } ?: answered.firstOrNull() ?: first.destination.takeIf(known::isWeb)
            Connection(if (first.protocol == PcapReader.TCP) "tcp" else "udp", first.destination, first.destinationPort, name, flow.size, flow.sumOf { it.size.toLong() }, web = name != null && known.isWeb(name))
        }
    }

    /** Whether [name] is one of [patterns], or lies below the domain of a pattern `*.domain`. */
    fun allowed(name: String, patterns: List<String>): Boolean =
        patterns.map { it.trim().lowercase() }.any { pattern -> if (pattern.startsWith("*.")) name.endsWith(pattern.substring(1)) else name == pattern }

    private fun dnsOfPcapdroid(packet: Packet): Boolean = packet.protocol == PcapReader.UDP &&
        ((packet.destinationPort == 53 && Pcapdroid.dnsServer(packet.destination)) || (packet.sourcePort == 53 && Pcapdroid.dnsServer(packet.source)))

    private fun privateDnsProbe(packet: Packet): Boolean = packet.protocol == PcapReader.TCP &&
        ((packet.destinationPort == 853 && Pcapdroid.dnsServer(packet.destination)) || (packet.sourcePort == 853 && Pcapdroid.dnsServer(packet.source)))

    /** The connection of [packet]: its protocol and its two ends, whatever its direction. */
    private fun key(packet: Packet): String {
        val one = "${packet.source}|${packet.sourcePort}"
        val other = "${packet.destination}|${packet.destinationPort}"
        return "${packet.protocol}|${minOf(one, other)}|${maxOf(one, other)}"
    }
}
