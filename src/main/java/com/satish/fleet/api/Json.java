package com.satish.fleet.api;

import com.satish.fleet.model.Alert;
import com.satish.fleet.model.BillingEvent;
import com.satish.fleet.model.Device;
import com.satish.fleet.model.TelemetryEvent;
import com.satish.fleet.rollout.RolloutCampaign;
import com.satish.fleet.rollout.RolloutEngine;
import com.satish.fleet.rollout.UpdateState;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Minimal JSON support: serializers for the API's resource shapes and a
 * parser for the flat request bodies the API accepts (string/number fields
 * only). Deliberately small — the JDK ships no JSON library and this service
 * does not need a general-purpose one.
 */
final class Json {

    private Json() {}

    static String device(Device d) {
        return "{"
                + "\"deviceId\":" + str(d.deviceId())
                + ",\"model\":" + str(d.model())
                + ",\"firmwareVersion\":" + str(d.firmwareVersion())
                + ",\"plan\":" + str(d.plan())
                + ",\"status\":" + str(d.status().name())
                + ",\"region\":" + str(d.region())
                + ",\"registeredAt\":" + str(d.registeredAt().toString())
                + "}";
    }

    static String telemetry(TelemetryEvent e) {
        return "{"
                + "\"deviceId\":" + str(e.deviceId())
                + ",\"timestamp\":" + str(e.timestamp().toString())
                + ",\"sequence\":" + e.sequence()
                + ",\"signalQuality\":" + e.signalQuality()
                + ",\"errorRate\":" + e.errorRate()
                + ",\"temperatureC\":" + e.temperatureC()
                + ",\"batteryPercent\":" + e.batteryPercent()
                + "}";
    }

    static String alert(Alert a) {
        return "{"
                + "\"alertId\":" + str(a.alertId())
                + ",\"deviceId\":" + str(a.deviceId())
                + ",\"type\":" + str(a.type().name())
                + ",\"severity\":" + str(a.severity().name())
                + ",\"message\":" + str(a.message())
                + ",\"remediationTicketId\":" + str(a.remediationTicketId())
                + ",\"remediationAction\":" + str(a.remediationAction())
                + ",\"createdAt\":" + str(a.createdAt().toString())
                + "}";
    }

    static String billingEvent(BillingEvent e) {
        return "{"
                + "\"eventId\":" + str(e.eventId())
                + ",\"deviceId\":" + str(e.deviceId())
                + ",\"type\":" + str(e.type().name())
                + ",\"fromPlan\":" + str(e.fromPlan())
                + ",\"toPlan\":" + str(e.toPlan())
                + ",\"amountCents\":" + e.amountCents()
                + ",\"occurredAt\":" + str(e.occurredAt().toString())
                + "}";
    }

    static String campaignStatus(RolloutEngine.CampaignStatus s) {
        String rings = s.rings().stream().map(r -> "{"
                + "\"ring\":" + r.ring()
                + ",\"cumulativeFraction\":" + r.cumulativeFraction()
                + ",\"size\":" + r.size()
                + ",\"updated\":" + r.updated()
                + ",\"inFlight\":" + r.inFlight()
                + ",\"failed\":" + r.failed()
                + ",\"rolledBack\":" + r.rolledBack()
                + "}").collect(Collectors.joining(",", "[", "]"));
        String states = java.util.Arrays.stream(UpdateState.values())
                .map(st -> "\"" + st.name() + "\":" + s.stateHistogram().getOrDefault(st, 0L))
                .collect(Collectors.joining(",", "{", "}"));
        String decisions = s.decisions().stream().map(Json::gateDecision)
                .collect(Collectors.joining(",", "[", "]"));
        return "{"
                + "\"campaignId\":" + str(s.campaignId())
                + ",\"targetVersion\":" + str(s.targetVersion())
                + ",\"status\":" + str(s.status().name())
                + ",\"currentRing\":" + s.currentRing()
                + ",\"baselineErrorRate\":" + s.baselineErrorRate()
                + ",\"totalCheckIns\":" + s.totalCheckIns()
                + ",\"duplicateCheckIns\":" + s.duplicateCheckIns()
                + ",\"rings\":" + rings
                + ",\"states\":" + states
                + ",\"decisions\":" + decisions
                + "}";
    }

    static String gateDecision(RolloutCampaign.GateDecision d) {
        return "{"
                + "\"at\":" + str(d.at().toString())
                + ",\"ring\":" + d.ring()
                + ",\"verdict\":" + str(d.verdict().name())
                + ",\"reason\":" + str(d.reason())
                + ",\"cohortSize\":" + d.cohortSize()
                + ",\"cohortUpdated\":" + d.cohortUpdated()
                + ",\"baselineErrorRate\":" + d.baselineErrorRate()
                + ",\"cohortErrorRate\":" + d.cohortErrorRate()
                + ",\"degradedFraction\":" + d.degradedFraction()
                + ",\"postUpdateSamples\":" + d.postUpdateSamples()
                + "}";
    }

    static String error(String message) {
        return "{\"error\":" + str(message) + "}";
    }

    private static String str(String s) {
        if (s == null) return "null";
        StringBuilder out = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }

    /**
     * Parse a flat JSON object into field -> raw string value. String values
     * are unquoted/unescaped; numbers and literals are returned as written.
     */
    static Map<String, String> parseFlatObject(String body) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (body == null) return fields;
        String s = body.trim();
        if (s.length() < 2 || s.charAt(0) != '{') return fields;
        int i = 1;
        int n = s.length();
        while (i < n) {
            i = skipWhitespace(s, i);
            if (i >= n || s.charAt(i) == '}') break;
            if (s.charAt(i) == ',') { i++; continue; }
            if (s.charAt(i) != '"') break;
            StringBuilder key = new StringBuilder();
            i = readString(s, i, key);
            i = skipWhitespace(s, i);
            if (i >= n || s.charAt(i) != ':') break;
            i = skipWhitespace(s, i + 1);
            if (i < n && s.charAt(i) == '"') {
                StringBuilder value = new StringBuilder();
                i = readString(s, i, value);
                fields.put(key.toString(), value.toString());
            } else {
                int start = i;
                while (i < n && s.charAt(i) != ',' && s.charAt(i) != '}') i++;
                fields.put(key.toString(), s.substring(start, i).trim());
            }
        }
        return fields;
    }

    /** Reads a quoted string starting at {@code i} (the opening quote); returns index past the closing quote. */
    private static int readString(String s, int i, StringBuilder out) {
        i++; // opening quote
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                out.append(s.charAt(i + 1));
                i += 2;
            } else if (c == '"') {
                return i + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return i;
    }

    private static int skipWhitespace(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }
}
