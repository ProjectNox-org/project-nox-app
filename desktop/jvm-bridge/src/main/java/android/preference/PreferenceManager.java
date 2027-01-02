package android.preference;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.ToNumberPolicy;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

public class PreferenceManager {
    private static final ConcurrentHashMap<String, JsonSharedPreferences> STORES = new ConcurrentHashMap<>();
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    public static SharedPreferences getDefaultSharedPreferences(Context context) {
        String pkg = "";
        try {
            pkg = context != null && context.getPackageName() != null ? context.getPackageName().trim() : "";
        } catch (Throwable ignored) {
        }
        String name = pkg.isEmpty() ? "default_prefs" : ("default_prefs_" + pkg);
        return getSharedPreferences(context, name);
    }

    static String safeStoreFilename(String name) {
        String raw = name == null ? "default" : name;
        String safe = raw.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.length() > 64) {
            safe = safe.substring(0, 64);
        }
        // Only append hash suffix when sanitization altered the name, length exceeded 64, or non-ASCII chars exist,
        // preserving direct readability of existing `source_<id>.json` files.
        boolean needsHash = !safe.equals(raw);
        if (needsHash) {
            return safe + "_" + shortSha256(raw);
        }
        return safe;
    }

    private static String shortSha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", dig[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    public static SharedPreferences getSharedPreferences(Context context, String name) {
        File dir = new File(context.getFilesDir(), "prefs");
        dir.mkdirs();
        File file = new File(dir, safeStoreFilename(name) + ".json");
        String cacheKey;
        try {
            cacheKey = file.getCanonicalPath();
        } catch (IOException e) {
            cacheKey = file.getAbsolutePath();
        }
        if (IS_WINDOWS) {
            cacheKey = cacheKey.toLowerCase(Locale.ROOT);
        }
        return STORES.computeIfAbsent(cacheKey, k -> new JsonSharedPreferences(file));
    }

    static class JsonSharedPreferences implements SharedPreferences {
        private static final String TYPED_MARKER = "__nox_typed_prefs_v1__";
        private static final Gson GSON = new GsonBuilder()
                .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
                .create();
        private final File file;
        private final Object lock = new Object();
        private final Map<String, Object> data = new ConcurrentHashMap<>();
        private final Set<OnSharedPreferenceChangeListener> listeners = new CopyOnWriteArraySet<>();

        JsonSharedPreferences(File file) {
            this.file = file;
            load();
        }

        private void load() {
            synchronized (lock) {
                if (!file.exists()) return;
                try (InputStreamReader r = new InputStreamReader(Files.newInputStream(file.toPath()), StandardCharsets.UTF_8)) {
                    JsonElement rootEl = JsonParser.parseReader(r);
                    if (rootEl == null || !rootEl.isJsonObject()) return;
                    JsonObject root = rootEl.getAsJsonObject();
                    if (root.has(TYPED_MARKER) && root.get(TYPED_MARKER).isJsonObject()) {
                        JsonObject entries = root.getAsJsonObject(TYPED_MARKER);
                        for (Map.Entry<String, JsonElement> e : entries.entrySet()) {
                            Object decoded = decodeTypedValue(e.getValue());
                            if (decoded != null) data.put(e.getKey(), decoded);
                        }
                    } else {
                        // Legacy untyped JSON fallback (preserves Long precision via raw JsonPrimitive parsing)
                        for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                            Object decoded = decodeLegacyValue(e.getValue());
                            if (decoded != null) data.put(e.getKey(), decoded);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }

        private static Object decodeTypedValue(JsonElement el) {
            if (el == null || !el.isJsonObject()) return decodeLegacyValue(el);
            JsonObject obj = el.getAsJsonObject();
            String type = obj.has("t") ? obj.get("t").getAsString() : "";
            JsonElement v = obj.get("v");
            if (v == null || v.isJsonNull()) return null;
            switch (type) {
                case "s": return v.getAsString();
                case "i": return v.getAsInt();
                case "l": return v.isJsonPrimitive() ? Long.parseLong(v.getAsString()) : null;
                case "f": return v.getAsFloat();
                case "b": return v.getAsBoolean();
                case "ss": {
                    Set<String> set = new LinkedHashSet<>();
                    if (v.isJsonArray()) {
                        for (JsonElement item : v.getAsJsonArray()) {
                            if (item != null && !item.isJsonNull()) set.add(item.getAsString());
                        }
                    }
                    return set;
                }
                default: return decodeLegacyValue(v);
            }
        }

        private static Object decodeLegacyValue(JsonElement el) {
            if (el == null || el.isJsonNull()) return null;
            if (el.isJsonPrimitive()) {
                JsonPrimitive p = el.getAsJsonPrimitive();
                if (p.isBoolean()) return p.getAsBoolean();
                if (p.isString()) return p.getAsString();
                if (p.isNumber()) {
                    String raw = p.getAsString();
                    if (!raw.contains(".") && !raw.contains("e") && !raw.contains("E")) {
                        try {
                            return Long.parseLong(raw);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    return p.getAsDouble();
                }
            } else if (el.isJsonArray()) {
                Set<String> set = new LinkedHashSet<>();
                for (JsonElement item : el.getAsJsonArray()) {
                    if (item != null && !item.isJsonNull()) set.add(item.getAsString());
                }
                return set;
            }
            return el.toString();
        }

        private static JsonObject encodeAllTyped(Map<String, Object> map) {
            JsonObject entries = new JsonObject();
            for (Map.Entry<String, Object> e : map.entrySet()) {
                Object val = e.getValue();
                if (val == null) continue;
                JsonObject box = new JsonObject();
                if (val instanceof String) {
                    box.addProperty("t", "s");
                    box.addProperty("v", (String) val);
                } else if (val instanceof Integer) {
                    box.addProperty("t", "i");
                    box.addProperty("v", (Integer) val);
                } else if (val instanceof Long) {
                    // Store 64-bit longs as strings to avoid IEEE-754 rounding in JSON parsers.
                    box.addProperty("t", "l");
                    box.addProperty("v", Long.toString((Long) val));
                } else if (val instanceof Float) {
                    box.addProperty("t", "f");
                    box.addProperty("v", (Float) val);
                } else if (val instanceof Double) {
                    box.addProperty("t", "f");
                    box.addProperty("v", ((Double) val).floatValue());
                } else if (val instanceof Boolean) {
                    box.addProperty("t", "b");
                    box.addProperty("v", (Boolean) val);
                } else if (val instanceof Collection<?>) {
                    box.addProperty("t", "ss");
                    JsonArray arr = new JsonArray();
                    for (Object item : (Collection<?>) val) {
                        if (item != null) arr.add(item.toString());
                    }
                    box.add("v", arr);
                } else {
                    box.addProperty("t", "s");
                    box.addProperty("v", val.toString());
                }
                entries.add(e.getKey(), box);
            }
            JsonObject root = new JsonObject();
            root.add(TYPED_MARKER, entries);
            return root;
        }

        private boolean saveLocked() {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(parent, file.getName() + "." + System.nanoTime() + ".tmp");
            try {
                String json = GSON.toJson(encodeAllTyped(data));
                try (FileOutputStream fos = new FileOutputStream(tmp);
                     OutputStreamWriter w = new OutputStreamWriter(fos, StandardCharsets.UTF_8)) {
                    w.write(json);
                    w.flush();
                    fos.getFD().sync();
                }
                try {
                    Files.move(
                            tmp.toPath(),
                            file.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } catch (Exception e) {
                tmp.delete();
                return false;
            }
        }

        @Override public Map<String, ?> getAll() {
            synchronized (lock) {
                return new HashMap<>(data);
            }
        }
        @Override public String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : defValue;
        }
        @Override public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = data.get(key);
            if (v instanceof Collection<?>) {
                Set<String> s = new LinkedHashSet<>();
                for (Object item : (Collection<?>) v) {
                    if (item != null) s.add(item.toString());
                }
                return s;
            }
            return defValues;
        }
        @Override public int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Number ? ((Number) v).intValue() : defValue;
        }
        @Override public long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Number ? ((Number) v).longValue() : defValue;
        }
        @Override public float getFloat(String key, float defValue) {
            Object v = data.get(key);
            return v instanceof Number ? ((Number) v).floatValue() : defValue;
        }
        @Override public boolean getBoolean(String key, boolean defValue) {
            Object v = data.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }
        @Override public boolean contains(String key) { return data.containsKey(key); }
        @Override public Editor edit() { return new EditorImpl(); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
            if (l != null) listeners.add(l);
        }
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {
            if (l != null) listeners.remove(l);
        }

        private class EditorImpl implements Editor {
            private final Map<String, Object> pending = new HashMap<>();
            private final Set<String> removals = new HashSet<>();
            private boolean clearAll = false;

            @Override public Editor putString(String key, String value) {
                if (value == null) {
                    removals.add(key);
                    pending.remove(key);
                } else {
                    pending.put(key, value);
                    removals.remove(key);
                }
                return this;
            }
            @Override public Editor putStringSet(String key, Set<String> values) {
                if (values == null) {
                    removals.add(key);
                    pending.remove(key);
                } else {
                    pending.put(key, new LinkedHashSet<>(values));
                    removals.remove(key);
                }
                return this;
            }
            @Override public Editor putInt(String key, int value) { pending.put(key, value); removals.remove(key); return this; }
            @Override public Editor putLong(String key, long value) { pending.put(key, value); removals.remove(key); return this; }
            @Override public Editor putFloat(String key, float value) { pending.put(key, value); removals.remove(key); return this; }
            @Override public Editor putBoolean(String key, boolean value) { pending.put(key, value); removals.remove(key); return this; }
            @Override public Editor remove(String key) { removals.add(key); pending.remove(key); return this; }
            @Override public Editor clear() { clearAll = true; pending.clear(); removals.clear(); return this; }
            @Override public boolean commit() {
                List<String> changed = new ArrayList<>();
                boolean ok;
                synchronized (lock) {
                    if (clearAll) {
                        for (String existingKey : data.keySet()) {
                            if (!pending.containsKey(existingKey)) {
                                changed.add(existingKey);
                            }
                        }
                        data.clear();
                    }
                    for (String k : removals) {
                        if (data.remove(k) != null && !changed.contains(k)) {
                            changed.add(k);
                        }
                    }
                    for (Map.Entry<String, Object> e : pending.entrySet()) {
                        data.put(e.getKey(), e.getValue());
                        if (!changed.contains(e.getKey())) {
                            changed.add(e.getKey());
                        }
                    }
                    ok = saveLocked();
                }
                for (String k : changed) {
                    for (OnSharedPreferenceChangeListener l : listeners) {
                        l.onSharedPreferenceChanged(JsonSharedPreferences.this, k);
                    }
                }
                return ok;
            }
            @Override public void apply() { commit(); }
        }
    }
}
