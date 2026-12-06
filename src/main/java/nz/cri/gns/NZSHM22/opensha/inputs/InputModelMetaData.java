package nz.cri.gns.NZSHM22.opensha.inputs;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

/**
 * Meta data of an input model file, stored next to the file in the nzshm-input-models repo as a
 * JSON dictionary.
 */
public class InputModelMetaData {

    protected final JsonObject json;

    /**
     * Creates meta data from a JSON dictionary.
     *
     * @param json the meta data
     */
    public InputModelMetaData(JsonObject json) {
        this.json = json;
    }

    /**
     * Parses meta data from a JSON string.
     *
     * @param json a JSON dictionary
     * @return the meta data
     */
    public static InputModelMetaData parse(String json) {
        return new InputModelMetaData(JsonParser.parseString(json).getAsJsonObject());
    }

    /**
     * Parses meta data from a JSON dictionary. Closes the stream.
     *
     * @param in the JSON content
     * @return the meta data
     */
    public static InputModelMetaData parse(InputStream in) throws IOException {
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return new InputModelMetaData(JsonParser.parseReader(reader).getAsJsonObject());
        }
    }

    /** Returns true if key exists and is not null. */
    public boolean has(String key) {
        return json.has(key) && !json.get(key).isJsonNull();
    }

    /** Returns the value of key, or null if it does not exist. */
    public JsonElement get(String key) {
        return has(key) ? json.get(key) : null;
    }

    /**
     * Returns the value of key.
     *
     * @throws IllegalStateException if key does not exist
     */
    public JsonElement require(String key) {
        if (!has(key)) {
            throw new IllegalStateException("Meta data is missing required key " + key);
        }
        return json.get(key);
    }

    /**
     * Returns the value of key as a string.
     *
     * @throws IllegalStateException if key does not exist or is not a string
     */
    public String getString(String key) {
        return asString(key, require(key));
    }

    /**
     * Returns the value of key as a boolean.
     *
     * @throws IllegalStateException if key does not exist or is not a boolean
     */
    public boolean getBoolean(String key) {
        return asBoolean(key, require(key));
    }

    /**
     * Returns the value of key as an int.
     *
     * @throws IllegalStateException if key does not exist or is not an integer
     */
    public int getInt(String key) {
        return asInt(key, require(key));
    }

    /**
     * Returns the value of key as a string, or defaultValue if it does not exist.
     *
     * @throws IllegalStateException if the value is not a string
     */
    public String getString(String key, String defaultValue) {
        return has(key) ? asString(key, json.get(key)) : defaultValue;
    }

    /**
     * Returns the value of key as a boolean, or defaultValue if it does not exist.
     *
     * @throws IllegalStateException if the value is not a boolean
     */
    public boolean getBoolean(String key, boolean defaultValue) {
        return has(key) ? asBoolean(key, json.get(key)) : defaultValue;
    }

    /**
     * Returns the value of key as an int, or defaultValue if it does not exist.
     *
     * @throws IllegalStateException if the value is not an integer
     */
    public int getInt(String key, int defaultValue) {
        return has(key) ? asInt(key, json.get(key)) : defaultValue;
    }

    // Gson converts between types silently, e.g. "yes" to false and 1.5 to 1, so types are
    // checked here.

    static String asString(String key, JsonElement value) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            return value.getAsString();
        }
        throw new IllegalStateException("Meta data " + key + " is not a string: " + value);
    }

    static boolean asBoolean(String key, JsonElement value) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
            return value.getAsBoolean();
        }
        throw new IllegalStateException("Meta data " + key + " is not a boolean: " + value);
    }

    static int asInt(String key, JsonElement value) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try {
                return value.getAsBigDecimal().intValueExact();
            } catch (ArithmeticException x) {
                // reported below
            }
        }
        throw new IllegalStateException("Meta data " + key + " is not an integer: " + value);
    }

    /** Returns the meta data as a JSON dictionary. */
    public JsonObject getJson() {
        return json;
    }
}
