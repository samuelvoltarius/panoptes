package at.greenchili.surfmate.genai;

import at.greenchili.surfmate.automation.Automation;
import at.greenchili.surfmate.automation.Automations;
import at.greenchili.surfmate.byd.BydDataCollector;

import org.json.JSONArray;
import org.json.JSONObject;

/** Local allowlist and validator for assistant-proposed physical actions. */
public final class GenAiAction {

    public static final String MODE = "vehicle_action";
    public static final String TOOL_NAME = "propose_surfmate_action";

    private static final String NONE = "none";
    private static final String CLIMATE = "climate_temperature";
    private static final String SUNSHADE = "sunshade";
    private static final String AUTOMATION = "run_automation";
    private static final int MAX_REPLY_CHARS = 800;
    /** REGEL A+: Hinweis an das Modell; durchgesetzt wird die Sperre trotzdem lokal in {@link KiSperre}. */
    static final String BLOCKED_HINT = "Only climate, seat heating, sunshade and on-screen notices are allowed. "
            + "Never propose horn, indicators, lights, find-my-car, alarm, locks, windows, sunroof, tailgate, "
            + "mirrors, sound or MQTT, and never an automation marked assistantBlocked; Panoptes rejects them.";

    private GenAiAction() {
    }

    public static JSONObject context() {
        JSONArray catalog = Automations.listForPicker(null);
        JSONObject stored = Automations.toJson();
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject item = catalog.optJSONObject(i);
            if (item == null) continue;
            JSONObject automation = stored.optJSONObject(
                    item.optString("id", ""));
            try {
                item.put("mode", automationMode(automation));
                // REGEL A+: der Assistent sieht, welche Regeln er nie starten darf
                if (KiSperre.automationGesperrt(item.optString("id", "")) != null) {
                    item.put("assistantBlocked", true);
                }
            } catch (Exception ignored) {
            }
        }
        try {
            JSONObject out = new JSONObject()
                    .put("allowedActions", new JSONArray()
                            .put(CLIMATE)
                            .put(SUNSHADE)
                            .put(AUTOMATION))
                    .put("temperatureRangeC", new JSONArray()
                            .put(BydDataCollector.AC_SETPOINT_MIN_C)
                            .put(BydDataCollector.AC_SETPOINT_MAX_C))
                    .put("automationCatalog", catalog)
                    .put("safety",
                            "Return one proposal only. Never claim execution. "
                            + "Missing or ambiguous details require a clarification. "
                            + BLOCKED_HINT);
            // 0.1.27: Nutzer sagen „Heizen Stufe 3“ wie im Display; temperatureC bleibt die SDK-Skala 17–33
            if (at.greenchili.surfmate.byd.KlimaStufe.stufenModell()) {
                out.put("climateLevels",
                        "The car shows a level, not degrees. temperatureC is the bar value: "
                        + "'Heating level n' = 25 + n, 'Cooling level n' = 25 - n, "
                        + "'Neutral' = 25 (n is 1 to 8). Reply with the level, never with degrees.");
            }
            return out;
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    public static JSONObject responseSchema() {
        try {
            JSONObject properties = actionProperties()
                    .put("reply", new JSONObject()
                            .put("type", "string")
                            .put("maxLength", MAX_REPLY_CHARS))
                    .put("needsInput", new JSONObject()
                            .put("type", "boolean"));
            return new JSONObject()
                    .put("type", "object")
                    .put("additionalProperties", false)
                    .put("required", new JSONArray()
                            .put("reply")
                            .put("needsInput")
                            .put("actionType")
                            .put("temperatureC")
                            .put("zone")
                            .put("operation")
                            .put("automationId")
                            .put("automationName"))
                    .put("properties", properties);
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    public static JSONObject openAiTool() {
        try {
            return new JSONObject()
                    .put("type", "function")
                    .put("name", TOOL_NAME)
                    .put("description", toolDescription())
                    .put("parameters", toolParameters());
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    public static JSONObject geminiTool() {
        try {
            return new JSONObject()
                    .put("name", TOOL_NAME)
                    .put("description", toolDescription())
                    .put("parameters", toolParameters());
        } catch (Exception ignored) {
            return new JSONObject();
        }
    }

    public static String realtimeInstructions() {
        return "For an explicit request to set cabin temperature, open or close "
                + "the sunshade, or run one saved automation, call "
                + TOOL_NAME + " once. The tool only creates a confirmation card; "
                + "tell the user to confirm on screen and never claim it ran. "
                + "Ask a question instead of calling the tool when any detail is "
                + "missing or ambiguous. For an automation, pass the exact name "
                + "spoken by the user; Panoptes resolves it locally and rejects "
                + "missing or ambiguous matches. " + BLOCKED_HINT;
    }

    public static Proposal parseProviderProposal(String raw)
            throws ValidationException {
        JSONObject wrapper = GenAiAutomation.extractObject(raw);
        if (wrapper == null) {
            throw new ValidationException(
                    "The provider did not return a valid action proposal.");
        }
        String reply = clamp(
                wrapper.optString("reply", "").trim(),
                MAX_REPLY_CHARS);
        String type = wrapper.optString("actionType", NONE).trim();
        if (NONE.equals(type)) {
            return new Proposal(
                    reply.isEmpty()
                            ? "What detail should I use for that action?"
                            : reply,
                    true, null);
        }
        JSONObject action = validateActionFields(wrapper);
        if (reply.isEmpty()) reply = confirmationText(action);
        return new Proposal(reply, false, action);
    }

    public static Proposal parseToolArguments(JSONObject arguments)
            throws ValidationException {
        JSONObject action = validateActionFields(arguments);
        return new Proposal(confirmationText(action), false, action);
    }

    public static JSONObject validateClientAction(JSONObject action)
            throws ValidationException {
        if (action == null) {
            throw new ValidationException("The proposed action is missing.");
        }
        JSONObject fields = new JSONObject();
        try {
            fields.put("actionType", action.optString("type", ""));
            fields.put("temperatureC", action.opt("temperatureC"));
            fields.put("zone", action.opt("zone"));
            fields.put("operation", action.optString("operation", ""));
            fields.put("automationId",
                    action.optString("automationId", ""));
            fields.put("automationName",
                    action.optString("automationName", ""));
        } catch (Exception e) {
            throw new ValidationException(
                    "The proposed action could not be read.");
        }
        return validateActionFields(fields);
    }

    private static JSONObject validateActionFields(JSONObject fields)
            throws ValidationException {
        if (fields == null) {
            throw new ValidationException("The action is missing.");
        }
        String type = fields.optString("actionType", "").trim();
        try {
            if (CLIMATE.equals(type)) {
                double temperature = fields.optDouble(
                        "temperatureC", Double.NaN);
                int zone = fields.optInt("zone", -1);
                if (Double.isNaN(temperature)
                        || Double.isInfinite(temperature)
                        || temperature < BydDataCollector.AC_SETPOINT_MIN_C
                        || temperature > BydDataCollector.AC_SETPOINT_MAX_C
                        || zone < 0 || zone > 2) {
                    // 0.1.26: am Surf ist der Sollwert eine Stufe (17 = Kühlen 8, 25 = Neutral, 33 = Heizen 8), kein °C
                    throw new ValidationException(
                            "Choose a valid climate zone and a setpoint from "
                                    + BydDataCollector.AC_SETPOINT_MIN_C
                                    + " (cooling level 8) to "
                                    + BydDataCollector.AC_SETPOINT_MAX_C
                                    + " (heating level 8); 25 is neutral.");
                }
                return new JSONObject()
                        .put("type", CLIMATE)
                        .put("temperatureC", temperature)
                        .put("zone", zone);
            }
            if (SUNSHADE.equals(type)) {
                String operation = fields.optString(
                        "operation", "").trim().toLowerCase(java.util.Locale.ROOT);
                if (!"open".equals(operation)
                        && !"close".equals(operation)) {
                    throw new ValidationException(
                            "Choose whether to open or close the sunshade.");
                }
                return new JSONObject()
                        .put("type", SUNSHADE)
                        .put("operation", operation);
            }
            if (AUTOMATION.equals(type)) {
                String id = fields.optString(
                        "automationId", "").trim();
                if (id.isEmpty()) {
                    id = automationIdForName(fields.optString(
                            "automationName", ""));
                }
                if (id.isEmpty() || !Automations.exists(id)) {
                    throw new ValidationException(
                            "Choose one automation that is currently saved.");
                }
                // REGEL A+: zentrale Sperre, auch beim Ausführen nach dem Tipp (Stand der Regel jetzt)
                if (KiSperre.automationGesperrt(id) != null) {
                    KiSperre.protokolliere("automation");
                    throw new ValidationException(KiSperre.ablehnungStarten());
                }
                JSONObject saved = Automations.toJson()
                        .optJSONObject(id);
                if (Automation.MODE_DISABLED.equals(
                        automationMode(saved))) {
                    throw new ValidationException(
                            "That automation is fully disabled. Enable or switch "
                                    + "it to manual mode before running it.");
                }
                return new JSONObject()
                        .put("type", AUTOMATION)
                        .put("automationId", id)
                        .put("automationName", automationName(id));
            }
        } catch (ValidationException e) {
            throw e;
        } catch (Exception e) {
            throw new ValidationException(
                    "The proposed action could not be validated.");
        }
        throw new ValidationException(
                "Only climate temperature, sunshade, and saved automation "
                        + "actions are supported.");
    }

    private static JSONObject toolParameters() throws Exception {
        return new JSONObject()
                .put("type", "object")
                .put("additionalProperties", false)
                .put("required", new JSONArray()
                        .put("actionType")
                        .put("temperatureC")
                        .put("zone")
                        .put("operation")
                        .put("automationId")
                        .put("automationName"))
                .put("properties", actionProperties());
    }

    private static JSONObject actionProperties() throws Exception {
        return new JSONObject()
                .put("actionType", new JSONObject()
                        .put("type", "string")
                        .put("enum", new JSONArray()
                                .put(NONE)
                                .put(CLIMATE)
                                .put(SUNSHADE)
                                .put(AUTOMATION)))
                .put("temperatureC", new JSONObject()
                        .put("type", "number")
                        .put("minimum", -1)
                        .put("maximum",
                                BydDataCollector.AC_SETPOINT_MAX_C))
                .put("zone", new JSONObject()
                        .put("type", "integer")
                        .put("minimum", -1)
                        .put("maximum", 2))
                .put("operation", new JSONObject()
                        .put("type", "string")
                        .put("enum", new JSONArray()
                                .put(NONE)
                                .put("open")
                                .put("close")))
                .put("automationId", new JSONObject()
                        .put("type", "string")
                        .put("maxLength", 200))
                .put("automationName", new JSONObject()
                        .put("type", "string")
                        .put("maxLength", 120));
    }

    private static String toolDescription() {
        return "Prepare exactly one user-confirmed Panoptes action. Use "
                + "climate_temperature, sunshade, or run_automation only. "
                + "For unused fields send -1, none, or an empty string. "
                + "Never call this for questions or when details are ambiguous. "
                + BLOCKED_HINT;
    }

    private static String confirmationText(JSONObject action) {
        String type = action.optString("type", "");
        if (CLIMATE.equals(type)) {
            // 0.1.26: Stufe wie im Display, nie °C
            String stufe = at.greenchili.surfmate.byd.KlimaStufe.anzeigeEn(action.optDouble("temperatureC"));
            return "Ready to set the climate to " + stufe + ". Confirm below to run it.";
        }
        if (SUNSHADE.equals(type)) {
            return "Ready to " + action.optString("operation")
                    + " the sunshade. Confirm below to run it.";
        }
        return "Ready to run “"
                + action.optString("automationName", "this automation")
                + "”. Confirm below to continue.";
    }

    private static String automationName(String id) {
        JSONArray catalog = Automations.listForPicker(null);
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject item = catalog.optJSONObject(i);
            if (item != null && id.equals(
                    item.optString("id", ""))) {
                return clamp(item.optString("name", ""), 120);
            }
        }
        return "Automation";
    }

    private static String automationIdForName(String raw) {
        String wanted = raw == null ? "" : raw.trim();
        if (wanted.isEmpty()) return "";
        JSONArray catalog = Automations.listForPicker(null);
        String match = "";
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject item = catalog.optJSONObject(i);
            if (item == null || !wanted.equalsIgnoreCase(
                    item.optString("name", "").trim())) {
                continue;
            }
            if (!match.isEmpty()) return "";
            match = item.optString("id", "");
        }
        return match;
    }

    private static String automationMode(JSONObject automation) {
        if (automation == null) return Automation.MODE_DISABLED;
        if (!automation.optBoolean("disabled", false)) {
            return Automation.MODE_AUTOMATIC;
        }
        return automation.optBoolean("manualOnly", false)
                ? Automation.MODE_MANUAL : Automation.MODE_DISABLED;
    }

    private static String clamp(String value, int limit) {
        if (value == null) return "";
        return value.length() <= limit
                ? value : value.substring(0, limit);
    }

    public static final class Proposal {
        public final String reply;
        public final boolean needsInput;
        public final JSONObject action;

        Proposal(String reply, boolean needsInput, JSONObject action) {
            this.reply = reply;
            this.needsInput = needsInput;
            this.action = action;
        }
    }

    public static final class ValidationException extends Exception {
        ValidationException(String message) {
            super(message);
        }
    }
}
