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
package com.dbeaver.datadam.dam.remote.api.transport;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;

public final class DDRemoteDamStreamRefs {
    public static final String FIELD = "$stream";

    private DDRemoteDamStreamRefs() {
    }

    @Nullable
    public static UUID parse(@Nullable Object value) {
        if (value instanceof Map<?, ?> map && map.size() == 1 && map.get(FIELD) instanceof String id) {
            try {
                return UUID.fromString(id);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }

    @NotNull
    public static List<UUID> find(@Nullable Object payload) {
        List<UUID> found = new ArrayList<>();
        collect(payload, found);
        return found;
    }

    @Nullable
    public static Object replace(@Nullable Object payload, @NotNull UnaryOperator<UUID> mapper) {
        UUID id = parse(payload);
        if (id != null) {
            return Map.of(FIELD, mapper.apply(id).toString());
        }
        if (payload instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> result.put(key, replace(value, mapper)));
            return result;
        }
        if (payload instanceof List<?> list) {
            return list.stream().map(item -> replace(item, mapper)).toList();
        }
        return payload;
    }

    private static void collect(@Nullable Object value, @NotNull List<UUID> found) {
        UUID id = parse(value);
        if (id != null) {
            found.add(id);
        } else if (value instanceof Map<?, ?> map) {
            map.keySet().stream().map(String::valueOf).sorted().forEach(key -> collect(map.get(key), found));
        } else if (value instanceof List<?> list) {
            list.forEach(item -> collect(item, found));
        }
    }
}
