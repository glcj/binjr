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

package eu.binjr.sources.iotdb.adapters;

import eu.binjr.common.preferences.ObservablePreference;
import eu.binjr.core.data.adapters.DataAdapter;
import eu.binjr.core.data.adapters.DataAdapterPreferences;
import eu.binjr.sources.iotdb.api.TimestampPrecision;

/**
 * Preferences for the IoTDB adapter.
 */
public class IotdbAdapterPreferences extends DataAdapterPreferences {
    /**
     * Set to true to disable server-side down-sampling (GROUP BY). Client-side down-sampling still applies.
     */
    public final ObservablePreference<Boolean> disableServerSideDownsampling = booleanPreference("disableServerSideDownsampling", false);

    /**
     * Maximum number of samples per series fetched raw; above this threshold, data is aggregated server side.
     */
    public final ObservablePreference<Number> maxSamplesAllowed = integerPreference("maxSamplesAllowed", 5000);

    /**
     * Timestamp precision configured on the IoTDB server.
     */
    public final ObservablePreference<TimestampPrecision> timestampPrecision =
            enumPreference(TimestampPrecision.class, "timestampPrecision", TimestampPrecision.MS);

    /**
     * Number of rows fetched per round trip.
     */
    public final ObservablePreference<Number> fetchSize = integerPreference("fetchSize", 10000);

    /**
     * Maximum number of sessions kept in the pool.
     */
    public final ObservablePreference<Number> maxPoolSize = integerPreference("maxPoolSize", 4);

    /**
     * Connection timeout in milliseconds.
     */
    public final ObservablePreference<Number> connectionTimeoutMs = integerPreference("connectionTimeoutMs", 10000);

    /**
     * Query timeout in milliseconds.
     */
    public final ObservablePreference<Number> queryTimeoutMs = integerPreference("queryTimeoutMs", 60000);

    public IotdbAdapterPreferences(Class<? extends DataAdapter<?>> dataAdapterClass) {
        super(dataAdapterClass);
    }
}
