/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp
 *
 * All Rights Reserved.
 *
 * NOTICE:  All information contained herein is, and remains
 * the property of DBeaver Corp and its suppliers, if any.
 * The intellectual and technical concepts contained
 * herein are proprietary to DBeaver Corp and its suppliers
 * and may be covered by U.S. and Foreign Patents,
 * patents in process, and are protected by trade secret or copyright law.
 * Dissemination of this information or reproduction of this material
 * is strictly forbidden unless prior written permission is obtained
 * from DBeaver Corp.
 */
package com.dbeaver.datadam.mcp.api.model;

import com.google.gson.Gson;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonParseException;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Type;
import java.util.AbstractMap;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

@JsonAdapter(DDMcpFunctionCall.WireAdapter.class)
public record DDMcpFunctionCall(@NotNull String functionId, @NotNull Map<String, Object> arguments) {
    public DDMcpFunctionCall(@NotNull String functionId, @NotNull Map<String, Object> arguments, @Nullable String clientBinding) {
        this(functionId, withBinding(arguments, clientBinding));
    }

    @NotNull
    private static Map<String, Object> withBinding(@NotNull Map<String, Object> arguments, @Nullable String clientBinding) {
        var backing = arguments instanceof BoundArguments bound ? bound.arguments : arguments;
        return clientBinding == null ? backing : new BoundArguments(backing, clientBinding);
    }

    @Nullable
    public String clientBinding() {
        return arguments instanceof BoundArguments bound ? bound.clientBinding : null;
    }

    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof DDMcpFunctionCall call
            && Objects.equals(functionId, call.functionId)
            && Objects.equals(clientBinding(), call.clientBinding())
            && Objects.equals(arguments, call.arguments);
    }

    @Override
    public int hashCode() {
        return Objects.hash(functionId, arguments, clientBinding());
    }

    // Keeps the routing context out of the tool arguments and preserves the public record components.
    private static final class BoundArguments extends AbstractMap<String, Object> {
        private final Map<String, Object> arguments;
        private final String clientBinding;

        private BoundArguments(@NotNull Map<String, Object> arguments, @NotNull String clientBinding) {
            this.arguments = arguments;
            this.clientBinding = clientBinding;
        }

        @Override
        @Nullable
        public Object get(@Nullable Object key) {
            return arguments.get(key);
        }

        @Override
        public boolean containsKey(@Nullable Object key) {
            return arguments.containsKey(key);
        }

        @Override
        @Nullable
        public Object remove(@Nullable Object key) {
            return arguments.remove(key);
        }

        @Override
        @Nullable
        public Object put(@NotNull String key, @Nullable Object value) {
            return arguments.put(key, value);
        }

        @Override
        public int size() {
            return arguments.size();
        }

        @Override
        public boolean isEmpty() {
            return arguments.isEmpty();
        }

        @Override
        public boolean containsValue(@Nullable Object value) {
            return arguments.containsValue(value);
        }

        @Override
        @Nullable
        public Object getOrDefault(@Nullable Object key, @Nullable Object defaultValue) {
            return arguments.getOrDefault(key, defaultValue);
        }

        @Override
        public void putAll(@NotNull Map<? extends String, ?> values) {
            arguments.putAll(values);
        }

        @Override
        public void clear() {
            arguments.clear();
        }

        @Override
        @NotNull
        public Collection<Object> values() {
            return arguments.values();
        }

        @Override
        public void forEach(@NotNull BiConsumer<? super String, ? super Object> action) {
            arguments.forEach(action);
        }

        @Override
        public void replaceAll(@NotNull BiFunction<? super String, ? super Object, ?> function) {
            arguments.replaceAll(function);
        }

        @Override
        @Nullable
        public Object putIfAbsent(@NotNull String key, @Nullable Object value) {
            return arguments.putIfAbsent(key, value);
        }

        @Override
        public boolean remove(@Nullable Object key, @Nullable Object value) {
            return arguments.remove(key, value);
        }

        @Override
        public boolean replace(@NotNull String key, @Nullable Object oldValue, @Nullable Object newValue) {
            return arguments.replace(key, oldValue, newValue);
        }

        @Override
        @Nullable
        public Object replace(@NotNull String key, @Nullable Object value) {
            return arguments.replace(key, value);
        }

        @Override
        @Nullable
        public Object computeIfAbsent(@NotNull String key, @NotNull Function<? super String, ?> function) {
            return arguments.computeIfAbsent(key, function);
        }

        @Override
        @Nullable
        public Object computeIfPresent(
            @NotNull String key, @NotNull BiFunction<? super String, ? super Object, ?> function
        ) {
            return arguments.computeIfPresent(key, function);
        }

        @Override
        @Nullable
        public Object compute(@NotNull String key, @NotNull BiFunction<? super String, ? super Object, ?> function) {
            return arguments.compute(key, function);
        }

        @Override
        @Nullable
        public Object merge(
            @NotNull String key, @NotNull Object value, @NotNull BiFunction<? super Object, ? super Object, ?> function
        ) {
            return arguments.merge(key, value, function);
        }

        @Override
        @NotNull
        public Set<String> keySet() {
            return arguments.keySet();
        }

        @Override
        @NotNull
        public Set<Entry<String, Object>> entrySet() {
            return arguments.entrySet();
        }
    }

    private record WireCall(
        @NotNull String functionId,
        @NotNull Map<String, Object> arguments,
        @JsonAdapter(BindingDeserializer.class) @SerializedName("clientBinding") @Nullable String clientBinding
    ) {
    }

    private record Binding(@SerializedName("clientBinding") @NotNull String clientBinding) {
    }

    private static final class BindingDeserializer implements JsonDeserializer<String> {
        @Override
        @Nullable
        public String deserialize(@NotNull JsonElement json, @NotNull Type type, @NotNull JsonDeserializationContext context) {
            if (json instanceof JsonPrimitive primitive && primitive.isString()) {
                return context.deserialize(json, String.class);
            }
            throw new JsonParseException("Expected a string for clientBinding");
        }
    }

    static final class WireAdapter implements TypeAdapterFactory {
        @Override
        @NotNull
        @SuppressWarnings("unchecked")
        public <T> TypeAdapter<T> create(@NotNull Gson gson, @NotNull TypeToken<T> type) {
            var reader = gson.getAdapter(WireCall.class);
            var writer = gson.getDelegateAdapter(this, TypeToken.get(DDMcpFunctionCall.class));
            return (TypeAdapter<T>) new TypeAdapter<DDMcpFunctionCall>() {
                @Override
                public void write(@NotNull JsonWriter out, @NotNull DDMcpFunctionCall call) throws IOException {
                    String binding = call.clientBinding();
                    if (binding == null) {
                        writer.write(out, call);
                    } else {
                        var fields = gson.toJsonTree(new Binding(binding)).getAsJsonObject();
                        writer.write(new BindingWriter(out, fields, gson.getAdapter(JsonElement.class)), call);
                    }
                }

                @Override
                @NotNull
                public DDMcpFunctionCall read(@NotNull JsonReader in) throws IOException {
                    WireCall call = reader.read(in);
                    if (call.clientBinding() != null && call.arguments() == null) {
                        throw new JsonParseException("Bound function call requires arguments");
                    }
                    return new DDMcpFunctionCall(call.functionId(), call.arguments(), call.clientBinding());
                }
            };
        }
    }

    // let the reflective adapter apply field rules to the original record and stream its values
    private static final class BindingWriter extends JsonWriter {
        private final JsonWriter out;
        private final JsonObject fields;
        private final TypeAdapter<JsonElement> elementAdapter;
        private boolean root = true;

        private BindingWriter(JsonWriter out, JsonObject fields, TypeAdapter<JsonElement> elementAdapter) {
            super(Writer.nullWriter());
            this.out = out;
            this.fields = fields;
            this.elementAdapter = elementAdapter;
            setStrictness(out.getStrictness());
            setFormattingStyle(out.getFormattingStyle());
            setHtmlSafe(out.isHtmlSafe());
            setSerializeNulls(out.getSerializeNulls());
        }

        @Override
        @NotNull
        public JsonWriter beginObject() throws IOException {
            out.beginObject();
            if (root) {
                root = false;
                for (var entry : fields.entrySet()) {
                    out.name(entry.getKey());
                    elementAdapter.write(out, entry.getValue());
                }
            }
            return this;
        }

        @Override
        @NotNull
        public JsonWriter endObject() throws IOException {
            out.endObject();
            return this;
        }

        @Override
        @NotNull
        public JsonWriter beginArray() throws IOException {
            out.beginArray();
            return this;
        }

        @Override
        @NotNull
        public JsonWriter endArray() throws IOException {
            out.endArray();
            return this;
        }

        @Override
        @NotNull
        public JsonWriter name(@NotNull String name) throws IOException {
            out.name(name);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter nullValue() throws IOException {
            out.nullValue();
            return this;
        }

        @Override
        @NotNull
        public JsonWriter jsonValue(@Nullable String value) throws IOException {
            out.jsonValue(value);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter value(@Nullable String value) throws IOException {
            out.value(value);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter value(boolean value) throws IOException {
            out.value(value);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter value(@Nullable Boolean value) throws IOException {
            out.value(value);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter value(float value) throws IOException {
            out.value(value);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter value(double value) throws IOException {
            out.value(value);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter value(long value) throws IOException {
            out.value(value);
            return this;
        }

        @Override
        @NotNull
        public JsonWriter value(@Nullable Number value) throws IOException {
            out.value(value);
            return this;
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }
}
