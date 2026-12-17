# Plan: Conector binjr para Apache IoTDB (`binjr-adapter-iotdb`)

## Contexto (hallazgos en el código de binjr)
- Cada fuente es un módulo Gradle `binjr-adapter-*` con dependencia `compileOnly project(':binjr-core')`.
- Patrón de 4 clases (ver `binjr-adapter-netdata`): `XxxAdapter`, `XxxAdapterInfo` (extends `BaseDataAdapterInfo`), `XxxAdapterDialog` (extends `DataAdapterDialog`), `XxxAdapterPreferences` (extends `DataAdapterPreferences`), registrado vía `META-INF/services/eu.binjr.core.data.adapters.DataAdapterInfo`.
- Netdata usa `HttpDataAdapter` (HTTP). IoTDB usa protocolo Thrift nativo, así que el adaptador extenderá **`BaseDataAdapter<Double>`** directamente (como `Rrd4jFileAdapter`), implementando `getBindingTree()`, `fetchData(...)`, `getParams()/loadParams()`, `onStart()`, `close()`.

## Diseño propuesto

### Módulo
- `binjr-adapter-iotdb/build.gradle`: `compileOnly project(':binjr-core')` + `implementation 'org.apache.iotdb:iotdb-session:<versión>'` (librería de `iotdb-client/session`).
- Añadir `include 'binjr-adapter-iotdb'` en `settings.gradle` y al empaquetado de `distribution`.

### Clases (`eu.binjr.sources.iotdb.adapters`)
| Clase | Responsabilidad |
|---|---|
| `IotdbAdapter` | Abre `SessionPool` (host, puerto 6667, usuario, contraseña ofuscada con `ObfuscatedString`, zona horaria). Árbol: `SHOW DATABASES` → `SHOW DEVICES <db>.**` → `SHOW TIMESERIES <device>.*` crea `TimeSeriesBinding` por medición numérica. Datos: `SELECT <m> FROM <device> WHERE time >= b AND time < e`, con downsampling vía `GROUP BY ([b,e), step)` + `AVG` cuando el rango supera N puntos. Convierte `SessionDataSet` → `XYChart.Data<ZonedDateTime, Double>`. |
| `IotdbAdapterInfo` | Nombre, descripción, versión, dialog y preferencias. |
| `IotdbAdapterDialog` | Formulario: host/puerto (o lista de nodos para cluster), usuario, contraseña, BD filtro opcional, zona horaria. Historial de URIs como en Netdata. |
| `IotdbAdapterPreferences` | Timeout, tamaño de pool, fetch size, máx. puntos antes de agregar, usar agregación sí/no. |

### "Una o varias bases de datos"
- Una instancia de adaptador = una conexión a un servidor/cluster; el árbol muestra **todas las databases** (`root.xxx`) como nodos raíz. Varias instancias IoTDB → se añaden varias fuentes en binjr (comportamiento nativo).

### Detalles
- Tipos soportados: INT32/INT64/FLOAT/DOUBLE/BOOLEAN(0/1); TEXT ignorado.
- `getInitialTimeRange`: `SELECT last_value(...)`/`max_time` para centrar la vista.
- Rutas con caracteres especiales escapadas con backticks.
- Tests: unitarios de mapeo + integración con contenedor Docker `apache/iotdb` (datos sintéticos insertados vía `insertTablet`).

## Pasos
1. Crear módulo y dependencias; compilar vacío.
2. `IotdbAdapter` (conexión, árbol, fetch, params).
3. Info, Dialog, Preferences y registro SPI.
4. Downsampling/agregación y rango inicial.
5. Pruebas con IoTDB en Docker; `./gradlew build`.
6. README del adaptador.

## Decisiones acordadas
- IoTDB **2.x**, solo modelo árbol (`root.*`) con `SessionPool`.
- Módulo `binjr-adapter-iotdb` dentro de un **fork de binjr**.
- Usuario/contraseña + **SSL/TLS opcional** (checkbox + truststore).
- **Agregación en servidor** (`GROUP BY` + `AVG`) por encima de un máximo de puntos configurable; datos crudos en zoom cercano.
- Árbol **jerárquico** Database → niveles de ruta → mediciones, con **carga perezosa** y filtro opcional de databases.
- Una fuente = un servidor/cluster (lista de nodos `host:puerto`).
- Tipos: numéricos + BOOLEAN (0/1); TEXT/BLOB ignorados.
- Tests unitarios + integración con **Testcontainers** (`apache/iotdb:2.x`).

## Preguntas originales (resueltas)
1. **Versión de IoTDB** objetivo (1.3.x / 2.x)? En 2.x existe además el *modelo tabla* (`TableSession`); ¿soporte solo para modelo árbol (`root.*`) o ambos?
2. ¿Dónde se desarrolla: fork de binjr (módulo dentro del repo) o plugin independiente que se carga como jar externo?
3. ¿Se requiere SSL/TLS o autenticación distinta de usuario/contraseña?
4. ¿Agregación del lado servidor (GROUP BY) aceptable, o se quieren siempre datos crudos?
