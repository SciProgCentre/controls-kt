# Controls Server Endpoints

The `controls-server` module exposes HTTP, WebSocket, and Magix communication interfaces for interacting with Controls-kt device trees (`DeviceManager`), historical message storages (`ControlsStoragePlugin`), and OpenAPI schemas.

---

## 1. Device Tree Endpoints (`/devices`)

When `DeviceManager` is installed in the DataForge `Context`, device management routes are registered under the `/devices` path prefix.

### 1.1 Device Dashboard
- **Method & Path**: `GET /devices`
- **Description**: Renders an HTML overview of all registered devices in the device tree, showing their property descriptors (with inspection links) and action descriptors.
- **Response**: `200 OK` (`text/html`)

---

### 1.2 Device Tree Structure
- **Method & Path**: `GET /devices/tree`
- **Description**: Returns the hierarchical device tree in JSON format.
- **Query Parameters**:
  - `expand` (*optional, boolean, default: `false`*): When set to `true`, includes device attributes (`meta`), property descriptors (`properties`), and action descriptors (`actions`) for each device.

#### Example Request
```http
GET /devices/tree?expand=true HTTP/1.1
Host: localhost:8080
```

#### Example Response (`200 OK`)
```json
{
  "name": "",
  "motor": {
    "name": "motor",
    "meta": {},
    "properties": [
      {
        "name": "position",
        "readable": true,
        "writable": true,
        "valueType": "NUMBER"
      }
    ],
    "actions": [
      {
        "name": "reset",
        "description": "Reset motor position to zero"
      }
    ]
  }
}
```

---

### 1.3 Device Description
- **Method & Path**: `GET /devices/description`
- **Description**: Retrieves description messages for a specific device or all devices in the tree.
- **Query Parameters**:
  - `deviceName` (*optional, string*): Target device name (e.g. `motor` or `sensors.temperature`). If omitted, returns descriptions for all devices in the tree.

#### Example Request
```http
GET /devices/description?deviceName=motor HTTP/1.1
Host: localhost:8080
```

#### Example Response (`200 OK`)
```json
[
  {
    "type": "description",
    "sourceDevice": "motor",
    "targetDevice": "@webServer",
    "time": "2026-12-01T12:00:00Z",
    "properties": [
      {
        "name": "position",
        "readable": true,
        "writable": true
      }
    ],
    "actions": [
      {
        "name": "reset",
        "description": "Reset motor position to zero"
      }
    ]
  }
]
```

---

### 1.4 Read Property
- **Method & Path**: `GET /devices/readProperty`
- **Description**: Reads the current value of a device property.
- **Query Parameters**:
  - `deviceName` (*required, string*): Target device name.
  - `property` (*required, string*): Property name.
- **Response Codes**:
  - `200 OK`: Property successfully read. Returns a JSON array containing `PropertyChangedMessage`.
  - `404 Not Found`: Target device does not exist or did not respond.

#### Example Request
```http
GET /devices/readProperty?deviceName=motor&property=position HTTP/1.1
Host: localhost:8080
```

#### Example Response (`200 OK`)
```json
[
  {
    "type": "propertyChanged",
    "sourceDevice": "motor",
    "targetDevice": "@webServer",
    "property": "position",
    "value": 12.5,
    "time": "2026-12-01T12:00:00Z"
  }
]
```

---

### 1.5 Write Property
- **Method & Path**: `POST /devices/writeProperty`
- **Description**: Sets a new value for a device property.
- **Query Parameters**:
  - `deviceName` (*required, string*): Target device name.
  - `property` (*required, string*): Property name.
- **Request Body**: JSON representation of the value (number, string, boolean, object, or array).
- **Response Codes**:
  - `200 OK`: Property updated. Returns a JSON array containing `PropertyChangedMessage`.
  - `404 Not Found`: Target device does not exist or did not respond.

#### Example Request (Primitive Value)
```http
POST /devices/writeProperty?deviceName=motor&property=position HTTP/1.1
Host: localhost:8080
Content-Type: application/json

25.0
```

#### Example Request (Structured Value)
```http
POST /devices/writeProperty?deviceName=pidController&property=gains HTTP/1.1
Host: localhost:8080
Content-Type: application/json

{
  "p": 1.2,
  "i": 0.05,
  "d": 0.1
}
```

#### Example Response (`200 OK`)
```json
[
  {
    "type": "propertyChanged",
    "sourceDevice": "motor",
    "targetDevice": "@webServer",
    "property": "position",
    "value": 25.0,
    "time": "2026-12-01T12:00:01Z"
  }
]
```

---

### 1.6 Send Generic Device Message
- **Method & Path**: `POST /devices/send`
- **Description**: Sends a single polymorphic `DeviceMessage` (e.g. `PropertyGetMessage`, `PropertySetMessage`, `ActionExecuteMessage`) to the device tree.
- **Request Body**: JSON `DeviceMessage` with `type` discriminator.
- **Response**: `200 OK` JSON array of response `DeviceMessage` objects.

#### Example Request (Execute Action)
```http
POST /devices/send HTTP/1.1
Host: localhost:8080
Content-Type: application/json

{
  "type": "actionExecute",
  "action": "reset",
  "targetDevice": "motor",
  "time": "2026-12-01T12:00:00Z"
}
```

#### Example Response (`200 OK`)
```json
[
  {
    "type": "actionResult",
    "action": "reset",
    "sourceDevice": "motor",
    "result": {
      "status": "OK"
    },
    "time": "2026-12-01T12:00:01Z"
  }
]
```

---

### 1.7 Subscribe to Property Changes (WebSocket)
- **Protocol & Path**: `ws://<host>:<port>/devices/subscribeToProperty`
- **Description**: Opens a WebSocket connection to receive real-time property change events. Upon connection, the server sends the current property value as the initial message, followed by subsequent changes.
- **Query Parameters**:
  - `deviceName` (*required, string*): Target device name.
  - `property` (*required, string*): Property name.

#### Example Received Frame (JSON)
```json
{
  "type": "propertyChanged",
  "sourceDevice": "motor",
  "property": "position",
  "value": 25.0,
  "time": "2026-12-01T12:00:01Z"
}
```

---

## 2. Storage Endpoints (`/storage`)

When `ControlsStoragePlugin` is installed in the DataForge `Context`, storage routes are registered under `/storage`.

### 2.1 List Storages
- **Method & Path**: `GET /storage`
- **Description**: Lists all registered `DeviceMessageStorage` instances and their metadata configuration.
- **Response**: `200 OK` (`application/json`) DataForge `Meta` tree.

#### Example Request
```http
GET /storage HTTP/1.1
Host: localhost:8080
```

#### Example Response (`200 OK`)
```json
{
  "testStorage": {
    "type": "file",
    "directory": "data/messages",
    "compressHistory": true
  }
}
```

---

### 2.2 Read Raw Stored Messages
- **Method & Path**: `GET /storage/{storageName}/read`
- **Description**: Queries stored `DeviceMessage` records within a time range, with optional source and target device filtering.
- **Request Body** (`StorageReadRequest`):
  - `rangeFrom` (*required, ISO-8601 string*): Start of query interval.
  - `rangeTo` (*required, ISO-8601 string*): End of query interval.
  - `sourceDevice` (*optional, string*): Filter messages by source device name.
  - `targetDevice` (*optional, string*): Filter messages by target device name.
- **Response**: `200 OK` (`application/json`) Array of `DeviceMessage` objects.

#### Example Request
```http
GET /storage/testStorage/read HTTP/1.1
Host: localhost:8080
Content-Type: application/json

{
  "rangeFrom": "2026-12-01T10:00:00Z",
  "rangeTo": "2026-12-01T12:00:00Z",
  "sourceDevice": "motor"
}
```

#### Example Response (`200 OK`)
```json
[
  {
    "type": "propertyChanged",
    "sourceDevice": "motor",
    "property": "position",
    "value": 10.0,
    "time": "2026-12-01T10:15:00Z"
  },
  {
    "type": "propertyChanged",
    "sourceDevice": "motor",
    "property": "position",
    "value": 20.0,
    "time": "2026-12-01T11:00:00Z"
  }
]
```

---

### 2.3 Export Aligned Property Table
- **Method & Path**: `GET /storage/{storageName}/propertyTable`
- **Description**: Reads historical property values from storage and aligns them into a tabular structure.
- **Request Body** (`StorageExportRequest`):
  - `rangeFrom` (*required, ISO-8601 string*): Start of query interval.
  - `rangeTo` (*required, ISO-8601 string*): End of query interval.
  - `minimalRowInterval` (*optional, duration string, default: `"PT0S"`*): Minimum time step between consecutive rows.
  - `columns` (*required, array*): List of export columns with `device` and `property`.
- **Response**: `200 OK` (`application/json`) DataForge `Table<Meta>` format.

#### Example Request
```http
GET /storage/testStorage/propertyTable HTTP/1.1
Host: localhost:8080
Content-Type: application/json

{
  "rangeFrom": "2026-12-01T10:00:00Z",
  "rangeTo": "2026-12-01T12:00:00Z",
  "minimalRowInterval": "PT1S",
  "columns": [
    {
      "device": "motor",
      "property": "position"
    },
    {
      "device": "sensors.temperature",
      "property": "value"
    }
  ]
}
```

#### Example Response (`200 OK`)
```json
{
  "header": {
    "columns": [
      {
        "name": "timestamp",
        "type": "STRING"
      },
      {
        "name": "motor.position",
        "type": "NUMBER"
      },
      {
        "name": "sensors.temperature.value",
        "type": "NUMBER"
      }
    ]
  },
  "rows": [
    {
      "timestamp": "2026-12-01T10:15:00Z",
      "motor.position": 10.0,
      "sensors.temperature.value": 23.4
    },
    {
      "timestamp": "2026-12-01T11:00:00Z",
      "motor.position": 20.0,
      "sensors.temperature.value": 24.1
    }
  ]
}
```

---

## 3. OpenAPI Documentation (`/openAPI`)

- **Method & Path**: `GET /openAPI`
- **Description**: Serves the OpenAPI specification interface describing device server endpoints and schemas.

---

## 4. Server Configuration Example

```kotlin
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import space.kscience.controls.manager.DeviceManager
import space.kscience.controls.server.controlsModule
import space.kscience.controls.storage.ControlsStoragePlugin
import space.kscience.dataforge.context.Context

fun main() {
    val context = Context("server") {
        plugin(DeviceManager)
        plugin(ControlsStoragePlugin)
    }

    embeddedServer(Netty, port = 8080) {
        controlsModule(context)
    }.start(wait = true)
}
```
