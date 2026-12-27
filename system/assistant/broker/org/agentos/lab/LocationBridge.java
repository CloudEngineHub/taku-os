package org.agentos.lab;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.json.*;

/** Read the current Android location or resolve a coarse city for dining. */
final class LocationBridge {
    static JSONObject tool(String thread, JSONObject args) throws Exception {
        try {
            return PhoneNativeTools.text(control(thread, args).toString());
        } catch (IOException error) {
            // The generic native error formatter opens nested causes. Keep probe errors internal.
            String code = error.getMessage();
            return PhoneNativeTools.failure(code != null && code.matches("[A-Z_]+") ? code : "LOCATION_UNAVAILABLE");
        }
    }

    static boolean observation(JSONObject args) {
        return args != null && "current".equals(args.optString("action"));
    }
    static JSONObject control(String thread, JSONObject input) throws Exception {
        if (PhoneAppCatalog.currentUser() != 0) throw new IOException("LOCATION_USER_UNSUPPORTED");
        JSONObject args = new JSONObject(input.toString());
        String action = args.getString("action"); args.remove("action");
        if (action.equals("dining_area")) {
            TravelPlan.only(args);
            try {
                JSONObject result = NativeProviderCall.call("content://org.agentos.assistant.device-settings",
                        "location/dining_area", args, "LOCATION_UNAVAILABLE", "LOCATION_UNAVAILABLE");
                String country = result.optString("countryCode", "");
                if ("CN".equals(country)) return new JSONObject().put("status", "unsupported_region")
                        .put("countryCode", country).put("message", "Yelp does not cover the device region. Ask for the intended city without opening Yelp.");
                String area = result.optString("area", "");
                if (!country.matches("[A-Z]{2}") || !area.matches("[\\p{L}\\p{M} ,.'’()-]{2,160}") || area.isBlank())
                    throw new IOException("LOCATION_AREA_UNAVAILABLE");
                return new JSONObject().put("status", "device_area").put("area", area).put("countryCode", country);
            } catch (InterruptedException cancelled) {
                throw cancelled;
            } catch (Exception error) {
                if (error instanceof IOException io && io.getMessage() != null && io.getMessage().matches("LOCATION_[A-Z_]+")) throw io;
                throw new IOException("LOCATION_UNAVAILABLE", error);
            }
        }
        if (action.equals("current")) {
            TravelPlan.only(args);
            String output;
            try {
                output = MemoryBridge.command("/system/bin/env", "CLASSPATH=" + System.getProperty("java.class.path"),
                        "/system/bin/app_process", "/system/bin", "org.agentos.lab.PhoneLocationProbe", action);
            } catch (IOException | ExecutionException | TimeoutException unavailable) {
                throw new IOException("LOCATION_UNAVAILABLE", unavailable);
            }
            String marker = "TAKU_LOCATION:"; int at = output.indexOf(marker);
            if (at < 0) {
                for (String line : output.split("\n")) if (line.startsWith("TAKU_LOCATION_ERROR:")) throw new IOException(line.substring(20).trim());
                throw new IOException("LOCATION_UNAVAILABLE");
            }
            try {
                return new JSONObject(output.substring(at + marker.length()).trim());
            } catch (JSONException invalid) {
                throw new IOException("LOCATION_UNAVAILABLE", invalid);
            }
        }
        throw new IOException("LOCATION_ACTION_UNSUPPORTED");
    }
    static JSONObject definition() throws Exception {
        JSONObject fields = new JSONObject().put("action", new JSONObject().put("type", "string").put("enum", new JSONArray().put("current").put("dining_area")));
        return PhoneNativeTools.tool("location", "For group meals without a destination use dining_area: Android geocoder returns city and countryCode only. On unsupported_region or unavailable location ask for the city directly. Never open Yelp for group meals. current reads the Android location (<=120 s old) with age, provider, accuracy, cached and mock flags. Request a fresh fix if needed. No location history or settings changes.", fields, "action");
    }
}
