/*
 *    Copyright 2026 Frederic Thevenet
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package eu.binjr.sources.iotdb.api;

import java.time.Instant;

/**
 * Timestamp precision configured on the IoTDB server ({@code timestamp_precision}).
 */
public enum TimestampPrecision {
    MS("Milliseconds", 1L),
    US("Microseconds", 1_000L),
    NS("Nanoseconds", 1_000_000L);

    private final String label;
    private final long perMilli;

    TimestampPrecision(String label, long perMilli) {
        this.label = label;
        this.perMilli = perMilli;
    }

    public long fromInstant(Instant instant) {
        return switch (this) {
            case MS -> instant.toEpochMilli();
            case US -> Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000L), instant.getNano() / 1_000L);
            case NS -> Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000_000L), instant.getNano());
        };
    }

    public Instant toInstant(long ts) {
        return switch (this) {
            case MS -> Instant.ofEpochMilli(ts);
            case US -> Instant.ofEpochSecond(Math.floorDiv(ts, 1_000_000L), Math.floorMod(ts, 1_000_000L) * 1_000L);
            case NS -> Instant.ofEpochSecond(Math.floorDiv(ts, 1_000_000_000L), Math.floorMod(ts, 1_000_000_000L));
        };
    }

    /**
     * Number of server time units in one millisecond.
     */
    public long unitsPerMilli() {
        return perMilli;
    }

    @Override
    public String toString() {
        return label;
    }
}
