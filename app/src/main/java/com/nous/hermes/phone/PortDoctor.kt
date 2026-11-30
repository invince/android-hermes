package com.nous.hermes.phone

/**
 * Port-occupancy diagnosis for the ports the runtime needs.
 *
 * Reads /proc/net/tcp{,6} as root, keeps the sockets in LISTEN state for the
 * ports we care about, then resolves each socket inode to the owning processes
 * via /proc/<pid>/fd (see scripts/port-holders.sh — Android has no lsof/ss).
 *
 * Typical use: the app reports "WebUI did not become ready in time" and the user
 * wants to know whether the port is held by a stale hermes-webui, some other
 * app, or nothing at all.
 */
object PortDoctor {

    data class Holder(val pid: Int, val command: String)
    data class PortState(val port: Int, val occupied: Boolean, val holders: List<Holder>)

    val ports: List<Int> = listOf(Constants.WEBUI_PORT, Constants.CONTROL_PORT)

    fun inspect(): List<PortState> {
        val table = RootShell.exec("cat /proc/net/tcp /proc/net/tcp6 2>/dev/null", 20_000).output
        val inodePort = HashMap<String, Int>()

        table.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("sl")) return@forEach
            val f = line.split(Regex("\\s+"))
            if (f.size < 10) return@forEach
            if (f[3] != "0A") return@forEach // 0A = LISTEN
            val local = f[1]
            val hexPort = local.substringAfterLast(':').takeLast(4)
            val port = hexPort.toIntOrNull(16) ?: return@forEach
            if (port !in ports) return@forEach
            inodePort[f[9]] = port
        }

        if (inodePort.isEmpty()) {
            return ports.map { PortState(it, false, emptyList()) }
        }

        val script = "${Constants.SCRIPTS_DIR}/${Constants.SCRIPT_PORT_HOLDERS}"
        val cmd = "sh ${ShellUtils.shellQuote(script)} ${inodePort.keys.joinToString(" ")}"
        val out = RootShell.exec(cmd, 40_000).output

        val holders = HashMap<Int, MutableList<Holder>>()
        out.lineSequence().forEach { raw ->
            val parts = raw.split('|', limit = 3)
            if (parts.size < 3) return@forEach
            val port = inodePort[parts[0].trim()] ?: return@forEach
            val pid = parts[1].trim().toIntOrNull() ?: return@forEach
            val command = parts[2].trim().ifBlank { "(unknown)" }
            val list = holders.getOrPut(port) { mutableListOf() }
            if (list.none { it.pid == pid }) list.add(Holder(pid, command))
        }

        val listening = inodePort.values.toSet()
        return ports.map { PortState(it, it in listening, holders[it].orEmpty()) }
    }

    /** Human-readable report, also mirrored into the in-app log. */
    fun report(states: List<PortState>): String = buildString {
        states.forEach { s ->
            append("Port ").append(s.port).append(": ")
                .append(if (s.occupied) "OCCUPIED" else "free").append('\n')
            s.holders.forEach { h ->
                append("   pid ").append(h.pid).append("  ")
                    .append(h.command.take(160)).append('\n')
            }
        }
        val free = states.none { it.occupied }
        if (free) append("\nAll Hermes ports are free.")
        else append("\n\"Kill holders & restart\" runs kill-stale-hermes.sh (root) and restarts the runtime.")
    }.trimEnd()
}
