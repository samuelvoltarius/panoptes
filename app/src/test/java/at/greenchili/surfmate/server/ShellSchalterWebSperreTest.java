package at.greenchili.surfmate.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Web-Feinschliff 07.12.2026 (Befund B6): „Shell-Befehle erlauben“ schaltet nur das Display oder der volle Login. Die
 * eingeschränkte Web-Sitzung (handyweb) und gekoppelte Geräte bekommen 403 „nur_auto_oder_pin“, auf beiden Wegen:
 * POST /api/automations/settings und der Abschnitt „automation“ der Gesamt-Konfiguration.
 */
public class ShellSchalterWebSperreTest {

    @Test
    public void nurDisplayOderVollerLogin() {
        assertFalse("Display / voller Login", AutomationApiHandler.shellSchalterGesperrt(false, false));
        assertTrue("Web-Sitzung", AutomationApiHandler.shellSchalterGesperrt(true, false));
        assertTrue("Kopplung", AutomationApiHandler.shellSchalterGesperrt(false, true));
    }

    @Test
    public void abschnittAutomationGesperrt() {
        assertTrue(WebHandyGuard.blocksEinstellungsAbschnitt("POST", "/api/settings/unified",
                "{\"section\":\"automation\",\"values\":{\"allowShell\":true}}"));
        assertFalse("lesen bleibt (Abschnitt wird nur entfernt)",
                WebHandyGuard.blocksEinstellungsAbschnitt("GET", "/api/settings/unified", null));
    }

    @Test
    public void verdrahtung() throws Exception {
        String h = WebHandyGuardTest.quelle("java/at/greenchili/surfmate/server/AutomationApiHandler.java");
        int sperre = h.indexOf("shellSchalterGesperrt(AuthMiddleware.isHandyWebRequest() && !AuthMiddleware.isHauptHandyWeb(), AuthMiddleware.isExternRequest())");
        int schreiben = h.indexOf(".setAutomationShellAllowed(allowShell.booleanValue())");
        assertTrue("Sperre vor dem Schreiben", sperre > 0 && schreiben > sperre);
    }
}
