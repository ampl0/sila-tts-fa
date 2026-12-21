package app.sila.tts.debug

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Internal logcat for debugging: every line goes to (1) Android logcat,
 * (2) an in-memory ring buffer shown in Settings > اشکال‌زدایی, and
 * (3) files/logs/sila.log on disk (shareable/exportable — app-private
 * storage is otherwise invisible). Uncaught crashes are captured with
 * their full stack trace before the process dies.
 *
 * Usage: SilaLog.e(TAG, "msg", throwable) / SilaLog.w / SilaLog.i
 */
object SilaLog {

    const val TAG = "SilaLog"
    private const val MAX_LINES = 600
    private const val MAX_FILE_BYTES = 512L * 1024

    private val lines = ArrayDeque<String>()
    @Volatile private var logFile: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val lock = Any()

    @Synchronized
    fun init(filesDir: File) {
        if (logFile != null) return
        val dir = File(filesDir, "logs").apply { mkdirs() }
        logFile = File(dir, "sila.log")
        i(TAG, "SilaLog initialized (file=${logFile?.absolutePath})")
    }

    /** Capture uncaught exceptions (with stack) into the log before delegating to the previous handler. */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                e("CRASH", "Uncaught exception on thread ${thread.name}", throwable)
                flushNow()
            } catch (_: Exception) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun i(tag: String, msg: String) = write(Log.INFO, tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = write(Log.WARN, tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = write(Log.ERROR, tag, msg, t)

    private fun write(priority: Int, tag: String, msg: String, t: Throwable?) {
        val ts = synchronized(fmt) { fmt.format(Date()) }
        val level = when (priority) {
            Log.INFO -> "I"; Log.WARN -> "W"; else -> "E"
        }
        val sb = StringBuilder()
        sb.append(ts).append(' ').append(level).append('/').append(tag).append(": ").append(msg)
        if (t != null) {
            sb.append('\n').append(Log.getStackTraceString(t).trim())
        }
        val line = sb.toString()
        when (priority) {
            Log.INFO -> Log.i(tag, msg)
            Log.WARN -> Log.w(tag, msg, t)
            else -> Log.e(tag, msg, t)
        }
        synchronized(lock) {
            for (part in line.split("\n")) {
                lines.addLast(part)
                while (lines.size > MAX_LINES) lines.removeFirst()
            }
            try {
                val f = logFile
                if (f != null) {
                    if (f.exists() && f.length() > MAX_FILE_BYTES) {
                        // keep the tail only
                        val tail = lines.joinToString("\n")
                        f.writeText(tail + "\n")
                    } else {
                        f.appendText(line + "\n")
                    }
                }
            } catch (_: Exception) { }
        }
    }

    /** Flush pending writes (file appends are synchronous here; kept for crash-path clarity). */
    private fun flushNow() { /* writes are synchronous in write() */ }

    /** Recent log lines for the in-app viewer. */
    fun snapshot(maxLines: Int = MAX_LINES): String {
        synchronized(lock) {
            val all = lines.toList()
            return if (all.size <= maxLines) all.joinToString("\n")
            else all.subList(all.size - maxLines, all.size).joinToString("\n")
        }
    }

    fun file(): File? = logFile

    fun clear() {
        synchronized(lock) {
            lines.clear()
            try { logFile?.writeText("") } catch (_: Exception) { }
        }
        i(TAG, "log cleared")
    }
}
