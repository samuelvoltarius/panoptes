package at.greenchili.surfmate.telegram;

import org.json.JSONObject;

/** Testzugang zu den paketinternen Altersregeln von {@link TelegramSpool} (für Tests aus anderen Paketen). */
public final class TelegramSpoolTor {
    private TelegramSpoolTor() {}

    public static long maxAlterMs(JSONObject cmd) {
        return TelegramSpool.maxAlterMs(cmd);
    }

    public static boolean zuAlt(JSONObject cmd, long stamped, long now) {
        return TelegramSpool.zuAlt(cmd, stamped, now);
    }
}
