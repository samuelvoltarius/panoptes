package at.greenchili.surfmate.daemon;

/** Testzugang zu paket-privaten Teilen von {@link SentryDaemon} für Tests aus anderen Paketen. */
public final class SentryDaemonZugang {

    private SentryDaemonZugang() {}

    public static long timeoutMs() {
        return SentryDaemon.EXEC_SHELL_TIMEOUT_MS;
    }

    public static String name(String cmd) {
        return SentryDaemon.befehlsName(cmd);
    }
}
