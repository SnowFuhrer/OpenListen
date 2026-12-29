package app.openlisten.desktop

/** Stops the computer from going to sleep by itself while something plays or records. */
class AwakeLock {
    private var process: Process? = null

    @Synchronized
    fun set(on: Boolean) {
        if (isWindows) return Windows.keepAwake(on)
        if (on && process?.isAlive != true) {
            // cat ends when this app does, even in a crash, and the lock goes with it.
            process = launch(
                "systemd-inhibit", "--what=sleep:idle", "--who=OpenListen",
                "--why=Playing or recording a stream", "cat",
            )
        } else if (!on) {
            process?.outputStream?.close()
            process = null
        }
    }
}
