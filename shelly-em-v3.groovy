/**
 * Shelly EM Gen3 - Hubitat Driver
 *
 * Supports the Shelly EM Gen3 energy monitor via local HTTP RPC (Gen2+ API).
 * Features:
 *   - Two EM1 measurement channels (CT1 / CT2)
 *   - Onboard relay (switch:0) control
 *   - Active power, apparent power, reactive power, voltage, current, power factor
 *   - Cumulative energy (total kWh) per channel
 *   - Periodic polling with configurable interval
 *   - Device info and firmware version reporting
 *
 * API Reference: https://shelly-api-docs.shelly.cloud/gen2/Devices/Gen3/ShellyEMG3
 *
 * Author: Dale Myszewski
 * Version: 1.2.0
 * Changelog:
 *   1.2.0 - Added online/offline presence detection with configurable offline threshold
 *           and Health Check capability. Device marked offline after N consecutive
 *           failed polls; recovers automatically on next successful response.
 *   1.1.0 - Fixed energy parsing: em1data:0/em1data:1 blocks in GetStatus response
 *           contain total_act_energy / total_act_ret_energy (not aenergy.total).
 *           Also fixed reactive power field (react_power does not exist in EM1;
 *           derived from act_power and aprt_power instead).
 */

metadata {
    definition(
        name: "Shelly EM Gen3",
        namespace: "community",
        author: "Dale Myszewski",
        description: "Driver for Shelly EM Gen3 Energy Monitor",
        importUrl: ""
    ) {
        capability "Refresh"
        capability "Switch"
        capability "PowerMeter"
        capability "EnergyMeter"
        capability "VoltageMeasurement"
        capability "Initialize"
        capability "HealthCheck"

        // Channel 1 (CT1 / em1:0)
        attribute "ch1_power",          "number"   // Active power (W)
        attribute "ch1_apparentPower",  "number"   // Apparent power (VA)
        attribute "ch1_reactivePower",  "number"   // Reactive power (VAR)
        attribute "ch1_voltage",        "number"   // Voltage (V)
        attribute "ch1_current",        "number"   // Current (A)
        attribute "ch1_powerFactor",    "number"   // Power factor (0–1)
        attribute "ch1_energy",         "number"   // Total energy (Wh)
        attribute "ch1_returnedEnergy", "number"   // Total returned energy (Wh)
        attribute "ch1_frequency",      "number"   // Frequency (Hz)

        // Channel 2 (CT2 / em1:1)
        attribute "ch2_power",          "number"
        attribute "ch2_apparentPower",  "number"
        attribute "ch2_reactivePower",  "number"
        attribute "ch2_voltage",        "number"
        attribute "ch2_current",        "number"
        attribute "ch2_powerFactor",    "number"
        attribute "ch2_energy",         "number"
        attribute "ch2_returnedEnergy", "number"
        attribute "ch2_frequency",      "number"

        // Combined totals
        attribute "totalPower",         "number"   // ch1 + ch2 active power (W)
        attribute "totalEnergy",        "number"   // ch1 + ch2 total energy (Wh)

        // Device info
        attribute "deviceModel",        "string"
        attribute "firmwareVersion",    "string"
        attribute "ipAddress",          "string"
        attribute "lastUpdated",        "string"
        attribute "wifiRSSI",           "number"

        // Health
        attribute "healthStatus",       "enum", ["online", "offline", "unknown"]
        attribute "consecutiveFailures","number"

        command "switchOn"
        command "switchOff"
        command "resetEnergyCounters"
        command "getDeviceInfo"
    }

    preferences {
        input name: "ipAddress",
              type: "text",
              title: "Device IP Address",
              description: "IP address of the Shelly EM Gen3 (e.g. 192.168.1.100)",
              required: true

        input name: "username",
              type: "text",
              title: "Username (if auth enabled)",
              description: "Leave blank if authentication is not configured",
              required: false,
              defaultValue: ""

        input name: "password",
              type: "password",
              title: "Password (if auth enabled)",
              description: "Leave blank if authentication is not configured",
              required: false,
              defaultValue: ""

        input name: "pollInterval",
              type: "enum",
              title: "Polling Interval",
              description: "How often to poll the device for updates",
              options: [
                  "0"  : "Disabled",
                  "10" : "Every 10 seconds",
                  "30" : "Every 30 seconds",
                  "60" : "Every 1 minute",
                  "300": "Every 5 minutes",
                  "600": "Every 10 minutes"
              ],
              defaultValue: "30",
              required: true

        input name: "enableDebugLog",
              type: "bool",
              title: "Enable Debug Logging",
              defaultValue: false

        input name: "enableInfoLog",
              type: "bool",
              title: "Enable Info Logging",
              defaultValue: true

        input name: "offlineThreshold",
              type: "number",
              title: "Offline Detection Threshold",
              description: "Number of consecutive failed polls before marking device offline (1–10)",
              defaultValue: 3,
              range: "1..10",
              required: true
    }
}

// ─── Lifecycle ────────────────────────────────────────────────────────────────

def installed() {
    logInfo "Shelly EM Gen3 driver installed"
    initialize()
}

def updated() {
    logInfo "Shelly EM Gen3 driver preferences updated"
    unschedule()
    initialize()
}

def initialize() {
    logInfo "Initializing Shelly EM Gen3 driver"
    sendEvent(name: "ipAddress",            value: ipAddress ?: "Not configured")
    sendEvent(name: "healthStatus",         value: "unknown")
    sendEvent(name: "consecutiveFailures",  value: 0)
    state.consecutiveFailures = 0
    schedulePoll()
    if (ipAddress) refresh()
}

// ─── Scheduling ───────────────────────────────────────────────────────────────

private void schedulePoll() {
    unschedule("poll")
    int interval = (pollInterval ?: "30").toInteger()
    if (interval == 0) {
        logInfo "Polling disabled"
        return
    }
    if (interval < 60) {
        schedule("0/${interval} * * * * ?", "poll")
    } else {
        int mins = interval / 60
        schedule("0 */${mins} * * * ?", "poll")
    }
    logInfo "Polling scheduled every ${interval} seconds"
}

def poll() {
    refresh()
}

// ─── Commands ─────────────────────────────────────────────────────────────────

def refresh() {
    logDebug "refresh() called"
    if (!ipAddress) {
        logWarn "IP address not configured — skipping refresh"
        return
    }
    fetchStatus()
}

def on() {
    switchOn()
}

def off() {
    switchOff()
}

def switchOn() {
    logInfo "Turning relay ON"
    rpcPost("Switch.Set", [id: 0, on: true]) { resp ->
        if (resp?.wasOk == true) {
            sendEvent(name: "switch", value: "on")
        }
    }
}

def switchOff() {
    logInfo "Turning relay OFF"
    rpcPost("Switch.Set", [id: 0, on: false]) { resp ->
        if (resp?.wasOk == true) {
            sendEvent(name: "switch", value: "off")
        }
    }
}

def resetEnergyCounters() {
    logInfo "Resetting energy counters for both channels"
    rpcPost("EM1.ResetCounters", [id: 0])
    rpcPost("EM1.ResetCounters", [id: 1])
}

def getDeviceInfo() {
    logDebug "Fetching device info"
    rpcGet("Shelly.GetDeviceInfo") { data ->
        if (data) {
            sendEvent(name: "deviceModel",      value: data.model     ?: "Unknown")
            sendEvent(name: "firmwareVersion",  value: data.fw_id     ?: "Unknown")
            logInfo "Device: ${data.model}, Firmware: ${data.fw_id}, MAC: ${data.mac}"
        }
    }
}

def ping() {
    logDebug "ping() called"
    refresh()
}

// ─── Presence / Health ────────────────────────────────────────────────────────

private void markOnline() {
    int prev = (state.consecutiveFailures ?: 0) as int
    state.consecutiveFailures = 0
    sendEvent(name: "consecutiveFailures", value: 0)

    if (device.currentValue("healthStatus") != "online") {
        logInfo "Device is back ONLINE"
        sendEvent(name: "healthStatus", value: "online", descriptionText: "${device.displayName} is online")
    }
}

private void markFailure() {
    int failures = ((state.consecutiveFailures ?: 0) as int) + 1
    state.consecutiveFailures = failures
    sendEvent(name: "consecutiveFailures", value: failures)
    logWarn "Poll failed — consecutive failures: ${failures}"

    int threshold = (offlineThreshold ?: 3) as int
    if (failures >= threshold && device.currentValue("healthStatus") != "offline") {
        logWarn "Device appears OFFLINE after ${failures} consecutive failures — clearing stale power data"
        sendEvent(name: "healthStatus", value: "offline", descriptionText: "${device.displayName} is offline")
        clearPowerAttributes()
    }
}

private void clearPowerAttributes() {
    // Channel 1
    ["ch1_power", "ch1_apparentPower", "ch1_reactivePower",
     "ch1_current", "ch1_powerFactor"].each { sendEvent(name: it, value: 0) }

    // Channel 2
    ["ch2_power", "ch2_apparentPower", "ch2_reactivePower",
     "ch2_current", "ch2_powerFactor"].each { sendEvent(name: it, value: 0) }

    // Standard capability attributes and totals
    ["power", "totalPower", "totalEnergy", "energy"].each { sendEvent(name: it, value: 0) }

    // Note: voltage, frequency, wifiRSSI, and cumulative energy counters
    // (ch1_energy, ch2_energy) are intentionally NOT zeroed — voltage and
    // frequency are meaningless when offline, but energy totals are
    // historical accumulators that should be preserved.
}

// ─── Status Parsing ───────────────────────────────────────────────────────────

private void fetchStatus() {
    rpcGet("Shelly.GetStatus") { data ->
        if (!data) {
            markFailure()
            return
        }
        markOnline()
        parseShellyStatus(data)
    }
}

private void parseShellyStatus(Map data) {
    logDebug "Parsing status: ${data}"

    // ── Channel 1 live measurements (em1:0) ──
    def em1_0     = data["em1:0"]
    // ── Channel 1 cumulative energy (em1data:0) ──
    def em1data_0 = data["em1data:0"]

    if (em1_0) {
        updateChannelAttributes("ch1", em1_0, em1data_0)
    }

    // ── Channel 2 live measurements (em1:1) ──
    def em1_1     = data["em1:1"]
    // ── Channel 2 cumulative energy (em1data:1) ──
    def em1data_1 = data["em1data:1"]

    if (em1_1) {
        updateChannelAttributes("ch2", em1_1, em1data_1)
    }

    // ── Combined totals ──
    if (em1_0 != null || em1_1 != null) {
        double ch1Pwr = safeDouble(em1_0?.act_power)
        double ch2Pwr = safeDouble(em1_1?.act_power)
        double totalPwr = ch1Pwr + ch2Pwr

        double ch1Egy = safeDouble(em1data_0?.total_act_energy)
        double ch2Egy = safeDouble(em1data_1?.total_act_energy)
        double totalEgy = ch1Egy + ch2Egy

        sendEvent(name: "totalPower",  value: Math.round(totalPwr * 10) / 10, unit: "W")
        sendEvent(name: "totalEnergy", value: Math.round(totalEgy * 10) / 10, unit: "Wh")

        // Hubitat PowerMeter should reflect total load across both CT channels.
        sendEvent(name: "power",  value: Math.round(totalPwr * 10) / 10, unit: "W")
        sendEvent(name: "energy", value: Math.round(totalEgy * 10) / 10, unit: "Wh")

        // Prefer channel 1 voltage when present, otherwise fall back to channel 2.
        double stdVoltage = (em1_0?.voltage != null) ? safeDouble(em1_0.voltage) : safeDouble(em1_1?.voltage)
        sendEvent(name: "voltage", value: Math.round(stdVoltage * 10) / 10, unit: "V")
    }

    // ── Relay (switch:0) ──
    def sw0 = data["switch:0"]
    if (sw0 != null) {
        sendEvent(name: "switch", value: sw0.output ? "on" : "off")
    }

    // ── WiFi RSSI ──
    def wifi = data["wifi"]
    if (wifi?.rssi != null) {
        sendEvent(name: "wifiRSSI", value: wifi.rssi, unit: "dBm")
    }

    sendEvent(name: "lastUpdated", value: new Date().format("yyyy-MM-dd HH:mm:ss"))
}

private void updateChannelAttributes(String prefix, Map channel, Map em1data = null) {
    double actPwr  = safeDouble(channel.act_power)
    double aprtPwr = safeDouble(channel.aprt_power)
    // EM1 component does not expose react_power directly — derive it
    // reactive = sqrt(apparent² - active²)  (always >= 0 by convention)
    double reactPwr = 0.0
    double radicand = (aprtPwr * aprtPwr) - (actPwr * actPwr)
    if (radicand > 0) reactPwr = Math.sqrt(radicand)

    sendEvent(name: "${prefix}_power",         value: roundVal(actPwr),              unit: "W")
    sendEvent(name: "${prefix}_apparentPower", value: roundVal(aprtPwr),             unit: "VA")
    sendEvent(name: "${prefix}_reactivePower", value: roundVal(reactPwr),            unit: "VAR")
    sendEvent(name: "${prefix}_voltage",       value: roundVal(channel.voltage),     unit: "V")
    sendEvent(name: "${prefix}_current",       value: roundVal(channel.current, 3),  unit: "A")
    sendEvent(name: "${prefix}_powerFactor",   value: roundVal(channel.pf, 3),       unit: "")
    sendEvent(name: "${prefix}_frequency",     value: roundVal(channel.freq, 1),     unit: "Hz")

    // Energy totals live in the em1data:<id> block of GetStatus
    if (em1data) {
        sendEvent(name: "${prefix}_energy",         value: roundVal(em1data.total_act_energy),     unit: "Wh")
        sendEvent(name: "${prefix}_returnedEnergy", value: roundVal(em1data.total_act_ret_energy), unit: "Wh")
    }
}

// ─── HTTP Helpers ─────────────────────────────────────────────────────────────

/**
 * HTTP GET to /rpc/<method>
 * Closure receives the parsed JSON Map (or null on error).
 */
private void rpcGet(String method, Closure callback = null) {
    if (!ipAddress) return
    String url = "http://${ipAddress}/rpc/${method}"
    Map params = [
        uri               : url,
        contentType       : "application/json",
        requestContentType: "application/json",
        timeout           : 10
    ]
    if (username) {
        params.headers = [Authorization: basicAuth()]
    }
    logDebug "GET ${url}"
    try {
        httpGet(params) { resp ->
            if (resp.status == 200 && resp.data) {
                logDebug "Response: ${resp.data}"
                if (callback) callback(resp.data)
            } else {
                logWarn "Unexpected response ${resp.status} from ${url}"
                if (callback) callback(null)
            }
        }
    } catch (groovyx.net.http.HttpResponseException e) {
        logError "HTTP error ${e.statusCode} calling ${url}: ${e.message}"
        if (callback) callback(null)
    } catch (java.net.SocketTimeoutException e) {
        logWarn "Timeout contacting ${url} — device may be offline"
        if (callback) callback(null)
    } catch (java.net.ConnectException e) {
        logWarn "Connection refused at ${url} — device may be offline"
        if (callback) callback(null)
    } catch (Exception e) {
        logError "Error calling ${url}: ${e.message}"
        if (callback) callback(null)
    }
}

/**
 * HTTP POST to /rpc  (JSON-RPC body)
 * Closure receives a map with wasOk:true when the call succeeded.
 */
private void rpcPost(String method, Map params = [:], Closure callback = null) {
    if (!ipAddress) return
    String url  = "http://${ipAddress}/rpc"
    Map body    = [id: 1, method: method, params: params]
    Map reqParams = [
        uri               : url,
        contentType       : "application/json",
        requestContentType: "application/json",
        body              : groovy.json.JsonOutput.toJson(body),
        timeout           : 10
    ]
    if (username) {
        reqParams.headers = [Authorization: basicAuth()]
    }
    logDebug "POST ${url} ${body}"
    try {
        httpPost(reqParams) { resp ->
            if (resp.status == 200) {
                logDebug "POST response: ${resp.data}"
                if (callback) callback([wasOk: true, data: resp.data])
            } else {
                logWarn "Unexpected POST response ${resp.status}"
            }
        }
    } catch (groovyx.net.http.HttpResponseException e) {
        logError "HTTP POST error ${e.statusCode} calling ${method}: ${e.message}"
    } catch (Exception e) {
        logError "Error calling POST ${method}: ${e.message}"
    }
}

// ─── Utility ──────────────────────────────────────────────────────────────────

private String basicAuth() {
    String creds = "${username}:${password}"
    "Basic " + creds.bytes.encodeBase64().toString()
}

private double safeDouble(val) {
    if (val == null) return 0.0
    try { return val.toDouble() } catch (e) { return 0.0 }
}

private double roundVal(val, int decimals = 2) {
    if (val == null) return 0.0
    double d = safeDouble(val)
    double factor = Math.pow(10, decimals)
    return Math.round(d * factor) / factor
}

private void logDebug(String msg) {
    if (enableDebugLog) log.debug "[Shelly EM Gen3] ${msg}"
}

private void logInfo(String msg) {
    if (enableInfoLog) log.info "[Shelly EM Gen3] ${msg}"
}

private void logWarn(String msg) {
    log.warn "[Shelly EM Gen3] ${msg}"
}

private void logError(String msg) {
    log.error "[Shelly EM Gen3] ${msg}"
}