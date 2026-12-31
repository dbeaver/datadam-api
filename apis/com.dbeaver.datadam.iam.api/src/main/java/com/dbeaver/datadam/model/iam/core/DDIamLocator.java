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
package com.dbeaver.datadam.model.iam.core;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.utils.CommonUtils;

import java.io.Serializable;
import java.util.List;
import java.util.function.Predicate;

public record DDIamLocator(@NotNull String path) implements Serializable {
    @NotNull
    public static DDIamLocator root(@NotNull String type, @NotNull String id) {
        return new DDIamLocator(encode(type) + "/" + encode(id));
    }

    @NotNull
    public DDIamLocator child(@NotNull String type, @NotNull String id) {
        return new DDIamLocator(path + ":" + encode(type) + "/" + encode(id));
    }

    @Nullable
    public String rootId(@NotNull String type) {
        return segmentId(0, type);
    }

    @Nullable
    public String childId(@NotNull DDIamLocator parent, @NotNull String type) {
        int length = parent.path.length();
        return path.length() > length && parent.contains(this) ? segmentId(length + 1, type) : null;
    }

    @Nullable
    private String segmentId(int start, @NotNull String type) {
        String encodedType = encode(type);
        int separator = start + encodedType.length();
        if (separator >= path.length() || !path.startsWith(encodedType, start) || path.charAt(separator) != '/') {
            return null;
        }
        int end = path.indexOf(':', separator + 1);
        String id = path.substring(separator + 1, end < 0 ? path.length() : end);
        if (id.indexOf('*') >= 0) {
            return null;
        }
        return id.indexOf('%') < 0 ? id : id.replace("%2A", "*").replace("%2F", "/").replace("%3A", ":").replace("%25", "%");
    }

    @NotNull
    private static String encode(@NotNull String value) {
        return value.replace("%", "%25").replace(":", "%3A").replace("/", "%2F").replace("*", "%2A");
    }

    public boolean contains(@NotNull DDIamLocator other) {
        return other.path.startsWith(path) && atBoundary(other.path, path.length());
    }

    @NotNull
    Predicate<DDIamLocator> matcher() {
        int first = path.indexOf('*');
        if (first < 0) {
            return this::contains;
        }
        int last = path.lastIndexOf('*');
        String prefix = path.substring(0, first);
        List<String> middle = first == last ? List.of() : CommonUtils.splitString(path.substring(first + 1, last), '*');
        String suffix = path.substring(last + 1);
        return locator -> {
            String candidate = locator.path;
            if (!candidate.startsWith(prefix)) {
                return false;
            }
            int offset = prefix.length();
            for (int i = 0; i < middle.size(); i++) {
                String part = middle.get(i);
                int start = candidate.indexOf(part, offset);
                if (start < 0) {
                    return false;
                }
                offset = start + part.length();
            }
            return suffix.isEmpty() || matchesSuffix(candidate, offset, suffix);
        };
    }

    private static boolean matchesSuffix(@NotNull String path, int offset, @NotNull String suffix) {
        for (int i = path.indexOf(suffix, offset); i >= 0; i = path.indexOf(suffix, i + 1)) {
            if (atBoundary(path, i + suffix.length())) {
                return true;
            }
        }
        return false;
    }

    private static boolean atBoundary(@NotNull String path, int offset) {
        return offset == path.length() || path.charAt(offset) == ':';
    }
}
