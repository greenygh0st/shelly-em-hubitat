# Shelly EM Gen3 Hubitat Driver

Local LAN Hubitat driver for the **Shelly EM Gen3** using Shelly Gen2/Gen3 RPC APIs.

This driver supports:
- Two measurement channels (`em1:0`, `em1:1`)
- Shelly onboard relay control (`switch:0`)
- Live electrical measurements and cumulative energy
- Combined totals across both channels
- Online/offline health detection with automatic recovery

## Version
- Current driver version: `1.2.0`
- Driver file: `shelly-em-v3.groovy`

## Key Behavior
- `power` (Hubitat `PowerMeter` capability) reports **combined total power** across both channels.
- `energy` (Hubitat `EnergyMeter` capability) reports **combined total energy** across both channels.
- `totalPower` and `totalEnergy` are also exposed as explicit aggregate attributes.
- Per-channel metrics are available under `ch1_*` and `ch2_*` attributes.

## Requirements
- Hubitat Elevation hub
- Shelly EM Gen3 on the same network (or routable network)
- Shelly IP address reserved/static recommended
- Optional: Shelly local auth credentials if enabled on device

## Installation
1. In Hubitat, go to `Drivers Code`.
2. Click `New Driver`.
3. Paste contents of `shelly-em-v3.groovy`.
4. Click `Save`.
5. Go to `Devices` and create a new virtual/device entry (or assign to existing device).
6. Set type to `Shelly EM Gen3`.
7. Open the device page and configure preferences.
8. Click `Save Preferences`.
9. Click `Initialize` or `Refresh`.

## Preferences
- `ipAddress` (required): Shelly device IP, for example `192.168.1.100`
- `username` (optional): Shelly username if local auth enabled
- `password` (optional): Shelly password if local auth enabled
- `pollInterval`:
  - `0` disabled
  - `10` seconds
  - `30` seconds
  - `60` seconds
  - `300` seconds
  - `600` seconds
- `enableDebugLog`: detailed debug logs
- `enableInfoLog`: informational logs
- `offlineThreshold`: consecutive failed polls before marking device offline (`1..10`)

## Capabilities
- `Refresh`
- `Switch`
- `PowerMeter`
- `EnergyMeter`
- `VoltageMeasurement`
- `Initialize`
- `HealthCheck`

## Custom Attributes
### Channel 1 (`ch1_*`)
- `ch1_power` (W)
- `ch1_apparentPower` (VA)
- `ch1_reactivePower` (VAR)
- `ch1_voltage` (V)
- `ch1_current` (A)
- `ch1_powerFactor`
- `ch1_frequency` (Hz)
- `ch1_energy` (Wh)
- `ch1_returnedEnergy` (Wh)

### Channel 2 (`ch2_*`)
- `ch2_power` (W)
- `ch2_apparentPower` (VA)
- `ch2_reactivePower` (VAR)
- `ch2_voltage` (V)
- `ch2_current` (A)
- `ch2_powerFactor`
- `ch2_frequency` (Hz)
- `ch2_energy` (Wh)
- `ch2_returnedEnergy` (Wh)

### Combined and Device Attributes
- `totalPower` (W)
- `totalEnergy` (Wh)
- `deviceModel`
- `firmwareVersion`
- `ipAddress`
- `lastUpdated`
- `wifiRSSI` (dBm)
- `healthStatus` (`online`, `offline`, `unknown`)
- `consecutiveFailures`

## Commands
- `Refresh` / `refresh()`: poll Shelly status now
- `Initialize` / `initialize()`: reset counters, schedule polling, initial refresh
- `on()` / `switchOn()`: set relay on (`Switch.Set id:0 on:true`)
- `off()` / `switchOff()`: set relay off (`Switch.Set id:0 on:false`)
- `resetEnergyCounters()`: reset EM counters for both channels
- `getDeviceInfo()`: query model and firmware
- `ping()`: alias to refresh (for health check integrations)

## Data Mapping
### Shelly RPC endpoints used
- `GET /rpc/Shelly.GetStatus`
- `GET /rpc/Shelly.GetDeviceInfo`
- `POST /rpc` with method:
  - `Switch.Set`
  - `EM1.ResetCounters`

### Status parsing
- Channel live measurements:
  - `em1:0` -> `ch1_*`
  - `em1:1` -> `ch2_*`
- Channel cumulative energy:
  - `em1data:0` -> `ch1_energy`, `ch1_returnedEnergy`
  - `em1data:1` -> `ch2_energy`, `ch2_returnedEnergy`

### Aggregate logic
- `power = ch1 act_power + ch2 act_power`
- `energy = ch1 total_act_energy + ch2 total_act_energy`
- `totalPower` and `totalEnergy` mirror those aggregate values
- `voltage` capability uses channel 1 voltage when present, otherwise channel 2

### Reactive power
Shelly EM does not expose `react_power` directly in this component. Driver computes:
- `reactivePower = sqrt(apparentPower^2 - activePower^2)`

## Health and Offline Behavior
- Every failed poll increments `consecutiveFailures`.
- When failures reach `offlineThreshold`, driver sets:
  - `healthStatus = offline`
- On offline transition, stale instantaneous power-related fields are zeroed:
  - `power`, `totalPower`, `energy`, `totalEnergy`
  - `ch1_power`, `ch1_apparentPower`, `ch1_reactivePower`, `ch1_current`, `ch1_powerFactor`
  - `ch2_power`, `ch2_apparentPower`, `ch2_reactivePower`, `ch2_current`, `ch2_powerFactor`
- Historical accumulators are preserved while offline:
  - `ch1_energy`, `ch2_energy`, returned-energy counters
- On next successful poll:
  - `consecutiveFailures` resets to `0`
  - `healthStatus` returns to `online`

## Logging
- Debug logs are gated by `enableDebugLog`.
- Info logs are gated by `enableInfoLog`.
- Warnings and errors are always logged.

## Troubleshooting
### Device does not update
- Verify `ipAddress` is correct and reachable from Hubitat.
- Confirm Shelly local auth settings match configured username/password.
- Ensure firewall/VLAN rules allow Hubitat to reach Shelly HTTP RPC.
- Set `enableDebugLog = true` and review driver logs.

### Device shows offline frequently
- Increase `offlineThreshold` to reduce sensitivity to transient network drops.
- Increase `pollInterval` if network is congested.
- Reserve DHCP address or set static IP on Shelly.

### Power seems wrong
- `power` is aggregate of both channels.
- Compare `ch1_power` and `ch2_power` against Shelly UI and ensure CT clamps are oriented and configured correctly.

### Energy reset expectations
- `resetEnergyCounters()` calls Shelly reset for both channels.
- Depending on Shelly firmware timing, updated totals may appear on next poll.

## Changelog
- `1.2.0`
  - Added online/offline presence detection and Health Check capability
  - Configurable offline threshold
  - Clears stale live power values when offline, auto-recovers when online
- `1.1.0`
  - Fixed energy parsing to use `em1data:<id>.total_act_energy`
  - Fixed reactive power handling by deriving from active/apparent power

## API Reference
- Shelly EM Gen3 API: `https://shelly-api-docs.shelly.cloud/gen2/Devices/Gen3/ShellyEMG3`

## Notes
- This driver uses local polling; no cloud dependency is required.
- Keep firmware up to date for best API compatibility.

## License
This project is licensed under the MIT License.

- See `LICENSE` for full text.
- Copyright (c) 2026 Dale Myszewski
- Redistribution must retain the copyright and permission notice.
