/* 0.1.43.51 Feste Regel-Vorlagen: öffnen das Formular „Neue Regel“ fertig ausgefüllt.
   Gespeichert und damit eingeschaltet wird erst, wenn der Nutzer selbst „Speichern“ tippt. */
(function () {
    'use strict';
    // Auslöser und Bedingung zugleich: ohne die Bedingung liefe die Regel auch beim Gegenteil (zugesperrt, angesteckt).
    var VORLAGEN = {
        aufgesperrt: { type: 'lock', value: 'unlocked', name: 'Auto aufgesperrt', text: 'Das Auto wurde aufgesperrt.' },
        schluessel: { type: 'keyBattery', value: 'low', name: 'Schlüsselbatterie schwach', text: 'Die Batterie im Autoschlüssel ist schwach.' },
        ladekabel: { type: 'chargeGun', value: 'disconnected', name: 'Ladekabel abgezogen', text: 'Das Ladekabel wurde abgezogen.' }
    };
    function txt(key, ersatz) {
        var s = window.BYD && BYD.i18n && BYD.i18n.t ? BYD.i18n.t(key) : '';
        return s && s !== key ? s : ersatz;
    }
    function regel(id) {
        var v = VORLAGEN[id];
        if (!v) return null;
        return {
            name: txt('automation.vorlage_' + id, v.name),
            triggers: [{ type: v.type, variables: {} }],
            conditions: [{ type: v.type, variables: {}, comparator: 'eq', value: v.value }],
            delay: 0,
            actions: [{ type: 'notification', variables: { message: txt('automation.vorlage_' + id + '_text', v.text) } }],
            disabled: false
        };
    }
    window.RegelVorlagen = {
        regel: regel,
        oeffnen: function (id) {
            var r = regel(id);
            if (r && window.AutomationSettings) AutomationSettings.showForm(null, r);
        }
    };
}());
