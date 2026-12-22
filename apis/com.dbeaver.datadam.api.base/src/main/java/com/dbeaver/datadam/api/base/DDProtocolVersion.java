/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp and others
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.dbeaver.datadam.api.base;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.utils.DBeaverVersion;

import java.math.BigInteger;

public final class DDProtocolVersion {
    /** First release with explicit protocol versioning. */
    public static final String BASELINE = "26.3.1";
    public static final String VERSION_26_3_2 = "26.3.2";
    public static final String HTTP_HEADER = "X-DBeaver-Protocol-Version";

    private DDProtocolVersion() {
    }

    /** The build's protocol version, or null when build resources have not been filtered. */
    @Nullable
    public static String current() {
        return DBeaverVersion.CURRENT;
    }

    public static boolean isValid(@NotNull String version) {
        return version.length() <= 32 && version.matches("[0-9]+\\.[0-9]+\\.[0-9]+");
    }

    /** Compares two validated protocol versions numerically, component by component. */
    public static int compare(@NotNull String first, @NotNull String second) {
        String[] firstParts = first.split("\\.");
        String[] secondParts = second.split("\\.");
        for (int i = 0; i < firstParts.length; i++) {
            int comparison = new BigInteger(firstParts[i]).compareTo(new BigInteger(secondParts[i]));
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }
}
