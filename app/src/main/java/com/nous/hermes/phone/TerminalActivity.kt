package com.nous.hermes.phone

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import com.nous.hermes.phone.databinding.ActivityTerminalBinding
import java.io.BufferedOutputStream

/**
 * In-app terminal: ONE long-lived interactive shell inside the Hermes proot.
 *
 * Unlike the previous one-command-per-process design, the session stays open, so
 * lines are forwarded to the shell's stdin immediately and output streams back
 * continuously. The shell runs behind `script(1)` (real PTY), which is what makes
 * `hermes`, `vi`, `top` and other interactive programs usable: without a TTY they
 * either refuse to start or never receive the next keystroke.
 */
class TerminalActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTerminalBinding
    private val buffer = StringBuilder()

    private var session: Process? = null
    private var stdin: BufferedOutputStream? = null

    @Volatile
    private var sessionActive = false

    private val history = mutableListOf<String>()
    private var historyIndex = -1

    private var renderPending = false
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTerminalBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.terminalInput.setOnEditorActionListener { _, actionId, event ->
            val send = actionId == EditorInfo.IME_ACTION_SEND ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (send) {
                sendLine(binding.terminalInput.text.toString())
                true
            } else {
                false
            }
        }
        binding.terminalInput.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> recallHistory(-1)
                KeyEvent.KEYCODE_DPAD_DOWN -> recallHistory(1)
                else -> return@setOnKeyListener false
            }
            true
        }
        binding.btnTerminalRun.setOnClickListener {
            if (sessionActive) sendLine(binding.terminalInput.text.toString())
            else startSession()
        }
        binding.btnTerminalStop.setOnClickListener { stopSession() }
        binding.btnTerminalClear.setOnClickListener {
            buffer.setLength(0)
            renderNow()
        }

        appendLog("Hermes interactive shell (root@hermes, PTY). " +
            "Interactive programs work — press Stop to kill the session.\n")
        startSession()
        binding.terminalInput.requestFocus()
    }

    // ------------------------------------------------------------- session

    private fun startSession() {
        if (session?.isAlive == true) return
        appendLog("\n[starting shell…]\n")
        try {
            val p = TerminalRunner.startInteractive()
            session = p
            stdin = BufferedOutputStream(p.outputStream)
            sessionActive = true
            updateStatus()
            Thread({ pump(p) }, "terminal-reader").apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            sessionActive = false
            appendLog("failed to start shell: ${t.message}\n")
            updateStatus()
        }
    }

    /** Streams raw output; interactive programs redraw constantly, so keep it byte-level. */
    private fun pump(process: Process) {
        val chunk = ByteArray(8192)
        try {
            val input = process.inputStream
            while (true) {
                val n = input.read(chunk)
                if (n <= 0) break
                val text = stripAnsi(String(chunk, 0, n, Charsets.UTF_8))
                    .replace("\r\n", "\n")
                    .replace('\r', '\n')
                ui.post { appendLog(text) }
            }
        } catch (_: Throwable) {
            // process killed
        } finally {
            ui.post {
                sessionActive = false
                stdin = null
                session = null
                appendLog("\n[shell session ended — enter a command or press Run to restart]\n")
                updateStatus()
            }
        }
    }

    private fun sendLine(raw: String) {
        val text = raw
        binding.terminalInput.setText("")
        if (text.isNotBlank()) {
            history.add(text)
            historyIndex = history.size
        }
        if (!sessionActive) startSession()
        val out = stdin
        if (out == null) {
            appendLog("shell not ready yet\n")
            return
        }
        try {
            out.write((text + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        } catch (t: Throwable) {
            appendLog("write failed: ${t.message}\n")
        }
    }

    private fun stopSession() {
        val proc = session
        if (proc == null && !sessionActive) return
        appendLog("^C stopping session…\n")
        try { stdin?.close() } catch (_: Throwable) {}
        try { proc?.destroy() } catch (_: Throwable) {}
        try { proc?.destroyForcibly() } catch (_: Throwable) {}
        stdin = null
        session = null
        sessionActive = false
        updateStatus()
    }

    // ---------------------------------------------------------------- view

    private fun updateStatus() {
        binding.terminalStatus.text = getString(
            if (sessionActive) R.string.terminal_running else R.string.terminal_ready,
            if (sessionActive) "shell" else "stopped"
        )
        binding.btnTerminalStop.isEnabled = sessionActive
        binding.btnTerminalRun.text =
            if (sessionActive) getString(R.string.terminal_run) else "Start"
    }

    private fun appendLog(text: String) {
        if (text.isEmpty()) return
        buffer.append(text)
        if (buffer.length > MAX_BUFFER) buffer.delete(0, buffer.length - MAX_BUFFER)
        scheduleRender()
    }

    /** Coalesce renders: a busy TUI can emit hundreds of chunks per second. */
    private fun scheduleRender() {
        if (renderPending) return
        renderPending = true
        ui.postDelayed({ renderPending = false; renderNow() }, 80)
    }

    private fun renderNow() {
        binding.terminalOutput.text = buffer.toString()
        binding.terminalScroll.post {
            binding.terminalScroll.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun recallHistory(direction: Int) {
        if (history.isEmpty()) return
        historyIndex = (historyIndex + direction).coerceIn(0, history.size)
        binding.terminalInput.setText(if (historyIndex == history.size) "" else history[historyIndex])
        binding.terminalInput.setSelection(binding.terminalInput.text.length)
    }

    private fun stripAnsi(value: String): String = value.replace(ANSI, "")

    override fun onDestroy() {
        stopSession()
        super.onDestroy()
    }

    private companion object {
        const val MAX_BUFFER = 200_000
        val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    }
}
