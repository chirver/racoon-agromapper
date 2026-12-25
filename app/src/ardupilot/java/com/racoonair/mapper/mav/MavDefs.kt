package com.racoonair.mapper.mav

// GENERADO desde pymavlink (dialecto ardupilotmega, MAVLink v2). No editar a mano.

internal object MavDefs {
    val all: Map<Int, MsgDef> = listOf(
        MsgDef(0, "HEARTBEAT", 50, listOf(F("custom_mode", T.U32, 0), F("type", T.U8, 0), F("autopilot", T.U8, 0), F("base_mode", T.U8, 0), F("system_status", T.U8, 0), F("mavlink_version", T.U8, 0))),
        MsgDef(1, "SYS_STATUS", 124, listOf(F("onboard_control_sensors_present", T.U32, 0), F("onboard_control_sensors_enabled", T.U32, 0), F("onboard_control_sensors_health", T.U32, 0), F("load", T.U16, 0), F("voltage_battery", T.U16, 0), F("current_battery", T.I16, 0), F("drop_rate_comm", T.U16, 0), F("errors_comm", T.U16, 0), F("errors_count1", T.U16, 0), F("errors_count2", T.U16, 0), F("errors_count3", T.U16, 0), F("errors_count4", T.U16, 0), F("battery_remaining", T.I8, 0), F("onboard_control_sensors_present_extended", T.U32, 0), F("onboard_control_sensors_enabled_extended", T.U32, 0), F("onboard_control_sensors_health_extended", T.U32, 0))),
        MsgDef(158, "MOUNT_STATUS", 134, listOf(F("pointing_a", T.I32, 0), F("pointing_b", T.I32, 0), F("pointing_c", T.I32, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("mount_mode", T.U8, 0))),
        MsgDef(41, "MISSION_SET_CURRENT", 28, listOf(F("seq", T.U16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0))),
        MsgDef(65, "RC_CHANNELS", 118, listOf(F("time_boot_ms", T.U32, 0)) + (1..18).map { F("chan${it}_raw", T.U16, 0) } + listOf(F("chancount", T.U8, 0), F("rssi", T.U8, 0))),
        MsgDef(11, "SET_MODE", 89, listOf(F("custom_mode", T.U32, 0), F("target_system", T.U8, 0), F("base_mode", T.U8, 0))),
        MsgDef(20, "PARAM_REQUEST_READ", 214, listOf(F("param_index", T.I16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("param_id", T.CH, 16))),
        MsgDef(22, "PARAM_VALUE", 220, listOf(F("param_value", T.F32, 0), F("param_count", T.U16, 0), F("param_index", T.U16, 0), F("param_id", T.CH, 16), F("param_type", T.U8, 0))),
        MsgDef(23, "PARAM_SET", 168, listOf(F("param_value", T.F32, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("param_id", T.CH, 16), F("param_type", T.U8, 0))),
        MsgDef(24, "GPS_RAW_INT", 24, listOf(F("time_usec", T.U64, 0), F("lat", T.I32, 0), F("lon", T.I32, 0), F("alt", T.I32, 0), F("eph", T.U16, 0), F("epv", T.U16, 0), F("vel", T.U16, 0), F("cog", T.U16, 0), F("fix_type", T.U8, 0), F("satellites_visible", T.U8, 0), F("alt_ellipsoid", T.I32, 0), F("h_acc", T.U32, 0), F("v_acc", T.U32, 0), F("vel_acc", T.U32, 0), F("hdg_acc", T.U32, 0), F("yaw", T.U16, 0))),
        MsgDef(30, "ATTITUDE", 39, listOf(F("time_boot_ms", T.U32, 0), F("roll", T.F32, 0), F("pitch", T.F32, 0), F("yaw", T.F32, 0), F("rollspeed", T.F32, 0), F("pitchspeed", T.F32, 0), F("yawspeed", T.F32, 0))),
        MsgDef(33, "GLOBAL_POSITION_INT", 104, listOf(F("time_boot_ms", T.U32, 0), F("lat", T.I32, 0), F("lon", T.I32, 0), F("alt", T.I32, 0), F("relative_alt", T.I32, 0), F("vx", T.I16, 0), F("vy", T.I16, 0), F("vz", T.I16, 0), F("hdg", T.U16, 0))),
        MsgDef(40, "MISSION_REQUEST", 230, listOf(F("seq", T.U16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("mission_type", T.U8, 0))),
        MsgDef(42, "MISSION_CURRENT", 28, listOf(F("seq", T.U16, 0), F("total", T.U16, 0), F("mission_state", T.U8, 0), F("mission_mode", T.U8, 0))),
        MsgDef(43, "MISSION_REQUEST_LIST", 132, listOf(F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("mission_type", T.U8, 0))),
        MsgDef(44, "MISSION_COUNT", 221, listOf(F("count", T.U16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("mission_type", T.U8, 0))),
        MsgDef(45, "MISSION_CLEAR_ALL", 232, listOf(F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("mission_type", T.U8, 0))),
        MsgDef(46, "MISSION_ITEM_REACHED", 11, listOf(F("seq", T.U16, 0))),
        MsgDef(47, "MISSION_ACK", 153, listOf(F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("type", T.U8, 0), F("mission_type", T.U8, 0))),
        MsgDef(51, "MISSION_REQUEST_INT", 196, listOf(F("seq", T.U16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("mission_type", T.U8, 0))),
        MsgDef(66, "REQUEST_DATA_STREAM", 148, listOf(F("req_message_rate", T.U16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("req_stream_id", T.U8, 0), F("start_stop", T.U8, 0))),
        MsgDef(73, "MISSION_ITEM_INT", 38, listOf(F("param1", T.F32, 0), F("param2", T.F32, 0), F("param3", T.F32, 0), F("param4", T.F32, 0), F("x", T.I32, 0), F("y", T.I32, 0), F("z", T.F32, 0), F("seq", T.U16, 0), F("command", T.U16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("frame", T.U8, 0), F("current", T.U8, 0), F("autocontinue", T.U8, 0), F("mission_type", T.U8, 0))),
        MsgDef(74, "VFR_HUD", 20, listOf(F("airspeed", T.F32, 0), F("groundspeed", T.F32, 0), F("alt", T.F32, 0), F("climb", T.F32, 0), F("heading", T.I16, 0), F("throttle", T.U16, 0))),
        MsgDef(76, "COMMAND_LONG", 152, listOf(F("param1", T.F32, 0), F("param2", T.F32, 0), F("param3", T.F32, 0), F("param4", T.F32, 0), F("param5", T.F32, 0), F("param6", T.F32, 0), F("param7", T.F32, 0), F("command", T.U16, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0), F("confirmation", T.U8, 0))),
        MsgDef(77, "COMMAND_ACK", 143, listOf(F("command", T.U16, 0), F("result", T.U8, 0), F("progress", T.U8, 0), F("result_param2", T.I32, 0), F("target_system", T.U8, 0), F("target_component", T.U8, 0))),
        MsgDef(109, "RADIO_STATUS", 185, listOf(F("rxerrors", T.U16, 0), F("fixed", T.U16, 0), F("rssi", T.U8, 0), F("remrssi", T.U8, 0), F("txbuf", T.U8, 0), F("noise", T.U8, 0), F("remnoise", T.U8, 0))),
        MsgDef(147, "BATTERY_STATUS", 154, listOf(F("current_consumed", T.I32, 0), F("energy_consumed", T.I32, 0), F("temperature", T.I16, 0), F("voltages", T.U16, 10), F("current_battery", T.I16, 0), F("id", T.U8, 0), F("battery_function", T.U8, 0), F("type", T.U8, 0), F("battery_remaining", T.I8, 0), F("time_remaining", T.I32, 0), F("charge_state", T.U8, 0), F("voltages_ext", T.U16, 4), F("mode", T.U8, 0), F("fault_bitmask", T.U32, 0))),
        MsgDef(253, "STATUSTEXT", 83, listOf(F("severity", T.U8, 0), F("text", T.CH, 50), F("id", T.U16, 0), F("chunk_seq", T.U8, 0))),
        MsgDef(242, "HOME_POSITION", 104, listOf(F("latitude", T.I32, 0), F("longitude", T.I32, 0), F("altitude", T.I32, 0), F("x", T.F32, 0), F("y", T.F32, 0), F("z", T.F32, 0), F("q", T.F32, 4), F("approach_x", T.F32, 0), F("approach_y", T.F32, 0), F("approach_z", T.F32, 0), F("time_usec", T.U64, 0))),
        MsgDef(193, "EKF_STATUS_REPORT", 71, listOf(F("velocity_variance", T.F32, 0), F("pos_horiz_variance", T.F32, 0), F("pos_vert_variance", T.F32, 0), F("compass_variance", T.F32, 0), F("terrain_alt_variance", T.F32, 0), F("flags", T.U16, 0), F("airspeed_variance", T.F32, 0))),
        MsgDef(168, "WIND", 1, listOf(F("direction", T.F32, 0), F("speed", T.F32, 0), F("speed_z", T.F32, 0))),
        MsgDef(180, "CAMERA_FEEDBACK", 52, listOf(F("time_usec", T.U64, 0), F("lat", T.I32, 0), F("lng", T.I32, 0), F("alt_msl", T.F32, 0), F("alt_rel", T.F32, 0), F("roll", T.F32, 0), F("pitch", T.F32, 0), F("yaw", T.F32, 0), F("foc_len", T.F32, 0), F("img_idx", T.U16, 0), F("target_system", T.U8, 0), F("cam_idx", T.U8, 0), F("flags", T.U8, 0), F("completed_captures", T.U16, 0))),
        MsgDef(191, "MAG_CAL_PROGRESS", 92, listOf(F("direction_x", T.F32, 0), F("direction_y", T.F32, 0), F("direction_z", T.F32, 0), F("compass_id", T.U8, 0), F("cal_mask", T.U8, 0), F("cal_status", T.U8, 0), F("attempt", T.U8, 0), F("completion_pct", T.U8, 0), F("completion_mask", T.U8, 10))),
        MsgDef(192, "MAG_CAL_REPORT", 36, listOf(F("fitness", T.F32, 0), F("ofs_x", T.F32, 0), F("ofs_y", T.F32, 0), F("ofs_z", T.F32, 0), F("diag_x", T.F32, 0), F("diag_y", T.F32, 0), F("diag_z", T.F32, 0), F("offdiag_x", T.F32, 0), F("offdiag_y", T.F32, 0), F("offdiag_z", T.F32, 0), F("compass_id", T.U8, 0), F("cal_mask", T.U8, 0), F("cal_status", T.U8, 0), F("autosaved", T.U8, 0), F("orientation_confidence", T.F32, 0), F("old_orientation", T.U8, 0), F("new_orientation", T.U8, 0), F("scale_factor", T.F32, 0))),
        MsgDef(245, "EXTENDED_SYS_STATE", 130, listOf(F("vtol_state", T.U8, 0), F("landed_state", T.U8, 0))),
        MsgDef(111, "TIMESYNC", 34, listOf(F("tc1", T.I64, 0), F("ts1", T.I64, 0))),
        MsgDef(2, "SYSTEM_TIME", 137, listOf(F("time_unix_usec", T.U64, 0), F("time_boot_ms", T.U32, 0))),
        MsgDef(148, "AUTOPILOT_VERSION", 178, listOf(F("capabilities", T.U64, 0), F("uid", T.U64, 0), F("flight_sw_version", T.U32, 0), F("middleware_sw_version", T.U32, 0), F("os_sw_version", T.U32, 0), F("board_version", T.U32, 0), F("vendor_id", T.U16, 0), F("product_id", T.U16, 0), F("flight_custom_version", T.U8, 8), F("middleware_custom_version", T.U8, 8), F("os_custom_version", T.U8, 8), F("uid2", T.U8, 18)))
    ).associateBy { it.id }
    val byName: Map<String, MsgDef> = all.values.associateBy { it.name }
}
