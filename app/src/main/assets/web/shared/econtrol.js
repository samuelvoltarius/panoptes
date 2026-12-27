/* Pflichtangaben der E-Control (Nutzungsbedingungen der Ladestellen-API, Punkt 3 c, d, e; gelesen 26.12.2026 auf
   admin.ladestellen.at/#/api/terms-of-use). Logo und Wortlaute sind VORGEGEBEN: nicht umformulieren, nicht übersetzen,
   Logo nicht umfärben. Der Link muss auf www.e-control.at zeigen. EControlPflichtTest prüft den Wortlaut.
   ES5 (WebView 74), kein flex-gap. */
(function () {
    'use strict';
    var QUELLE = 'Datenquelle: E-Control';
    var HAFTUNG = 'Die Dateneingaben der angegebenen Standorte und Informationen werden ausschließlich durch die Betreiber der Ladepunkte direkt und selbst vorgenommen. Diese Betreiber haben die Möglichkeit, die Informationen tagesaktuell zu halten. Für die Richtigkeit, Vollständigkeit und Aktualität der von den Betreibern selbst vorgenommenen Angaben kann keine Haftung übernommen werden. Für Schäden, die sich aus fehlerhaften Inhalten oder Handlungen ergeben, welche im Vertrauen auf die Richtigkeit des Inhaltes gemacht wurden, übernimmt die E-Control keine Haftung';
    var LINK = 'href="https://www.e-control.at" target="_blank" rel="noopener"';

    /** Säule aus Österreich? Säulen des Planers tragen land; gespeicherte Ladungen nur stationId (EVSE-ID „AT*…“; ihr id ist die laufende Nummer). */
    function istAt(s) { return !!s && (s.land === 'AT' || /^AT\*/.test(String(s.id)) || /^AT\*/.test(String(s.stationId))); }
    /** Quelle direkt bei den Daten einer Säule; '' außerhalb Österreichs. */
    function zeile(s) { return istAt(s) ? QUELLE : ''; }
    /** Logo (auf weißem Grund, auf Dunkel sonst kaum lesbar), Quelle und Haftungstext; '' ohne Säule aus Österreich. */
    function kasten(liste) {
        if (liste && !liste.some(istAt)) return '';
        return '<div class="ec-kasten" lang="de" style="margin:12px 0 4px;padding:10px 12px;border:1px solid rgba(95,214,230,.25);border-radius:12px;font-size:12px;line-height:1.5">'
            + '<a ' + LINK + ' style="display:inline-block;background:#fff;border-radius:6px;padding:6px 8px;line-height:0;margin-bottom:8px">'
            + '<img src="../shared/e-control-logo.png" alt="E-Control" width="137" height="36" style="display:block"></a>'
            + '<div><a ' + LINK + ' style="color:inherit"><b>' + QUELLE + '</b></a> (Ladestellen in Österreich)<br>' + HAFTUNG + '.</div></div>';
    }
    window.PanoptesEControl = { QUELLE: QUELLE, HAFTUNG: HAFTUNG, istAt: istAt, zeile: zeile, kasten: kasten };
})();
