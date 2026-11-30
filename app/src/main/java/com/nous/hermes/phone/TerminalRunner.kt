package com.nous.hermes.phone

/**
 * Builds and launches shells inside the Hermes proot.
 *
 * Two modes:
 *  - [start] / [build]: one-off command per `su -c` process (used for scripting,
 *    non-interactive work).
 *  - [startInteractive] / [buildInteractive]: ONE long-lived shell for the
 *    in-app terminal. The inner shell gets a real PTY through util-linux
 *    `script(1)`, because a plain pipe has no TTY: interactive programs (`hermes`,
 *    `vi`, `top`, `apt`) either refuse to start or swallow key presses.
 */
object TerminalRunner {
    const val CWD_MARKER = "__HERMES_TERM_CWD__"

    fun defaultCwd(): String = "/root"

    private fun prootWrapper(inner: String): String = buildString {
        append("export LD_LIBRARY_PATH=").append(Constants.LIB_DIR).append("; ")
        append("export PROOT_LOADER=").append(Constants.LOADER).append("; ")
        append("export TMPDIR=").append(Constants.TMP_DIR).append("; ")
        append("export PROOT_TMP_DIR=").append(Constants.TMP_DIR).append("; ")
        append("exec ").append(Constants.PROOT)
        append(" -0 -r ").append(Constants.ROOTFS_DIR)
        append(" -b /dev -b /proc -b /sys")
        append(" -b ").append(Constants.TMP_DIR).append(":/tmp")
        append(" -b ").append(Constants.HERMES_HOME).append(":/root/.hermes")
        append(" -w /root /bin/sh -c ").append(ShellUtils.shellQuote(inner))
    }

    private fun guestEnv(): String = buildString {
        append("export HOME=/root\n")
        append("export PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n")
        append("export TMPDIR=/tmp\n")
        append("[ -f /root/.hermes/.env ] && { set -a; . /root/.hermes/.env; set +a; }\n")
    }

    fun build(userCommand: String, cwd: String): String {
        val inner = buildString {
            append(guestEnv())
            append("cd ").append(ShellUtils.shellQuote(cwd)).append(" 2>/dev/null || cd /root\n")
            append(userCommand).append('\n')
            append("__hermes_term_status=$?\n")
            append("printf '\\n").append(CWD_MARKER).append("%s\\n' \"\$PWD\"\n")
            append("exit \$__hermes_term_status\n")
        }
        return prootWrapper(inner)
    }

    fun start(userCommand: String, cwd: String): Process =
        ProcessBuilder("su", "-c", build(userCommand, cwd))
            .redirectErrorStream(true)
            .start()

    /**
     * Interactive session: real PTY (via `script`) + login shell, so TUI apps and
     * line editors work and every keystroke line can be forwarded immediately
     * without waiting for a previous command to finish.
     */
    fun buildInteractive(): String {
        val inner = buildString {
            append(guestEnv())
            append("export TERM=xterm-256color\n")
            append("cd /root\n")
            // script(1) allocates the PTY; fall back to a bare login shell when
            // util-linux is not installed in the rootfs.
            append("if command -v script >/dev/null 2>&1; then\n")
            append("  exec script -q -c 'bash -l' /dev/null\n")
            append("fi\n")
            append("exec /bin/bash -l\n")
        }
        return prootWrapper(inner)
    }

    fun startInteractive(): Process =
        ProcessBuilder("su", "-c", buildInteractive())
            .redirectErrorStream(true)
            .start()
}
