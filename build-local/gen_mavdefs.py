import sys
from pymavlink.dialects.v20 import ardupilotmega as m
want = ["HEARTBEAT","SYS_STATUS","SET_MODE","PARAM_REQUEST_READ","PARAM_VALUE","PARAM_SET","GPS_RAW_INT","ATTITUDE",
 "GLOBAL_POSITION_INT","MISSION_REQUEST","MISSION_CURRENT","MISSION_REQUEST_LIST","MISSION_COUNT","MISSION_CLEAR_ALL",
 "MISSION_ITEM_REACHED","MISSION_ACK","MISSION_REQUEST_INT","REQUEST_DATA_STREAM","MISSION_ITEM_INT","VFR_HUD","COMMAND_LONG",
 "COMMAND_ACK","RADIO_STATUS","BATTERY_STATUS","STATUSTEXT","HOME_POSITION","EKF_STATUS_REPORT","WIND","CAMERA_FEEDBACK",
 "MAG_CAL_PROGRESS","MAG_CAL_REPORT","EXTENDED_SYS_STATE","TIMESYNC","SYSTEM_TIME","AUTOPILOT_VERSION"]
tmap = {"uint8_t":"U8","int8_t":"I8","char":"CH","uint16_t":"U16","int16_t":"I16","uint32_t":"U32","int32_t":"I32",
        "float":"F32","uint64_t":"U64","int64_t":"I64","double":"F64","uint8_t_mavlink_version":"U8"}
out = ["package com.racoonair.mapper.mav","","// GENERADO desde pymavlink (dialecto ardupilotmega, MAVLink v2). No editar a mano.","",
       "internal object MavDefs {","    val all: Map<Int, MsgDef> = listOf("]
for name in want:
    cls = getattr(m, "MAVLink_%s_message" % name.lower())
    mid = cls.id; crc = cls.crc_extra
    fields = []
    n_base = len(cls.fieldnames) - len(getattr(cls,'extensions_fieldnames',[]) if hasattr(cls,'extensions_fieldnames') else [])
    ext = set(getattr(cls, 'extensions', []) or [])
    for k, fn in enumerate(cls.ordered_fieldnames):
        t = cls.fieldtypes[cls.fieldnames.index(fn)]
        alen = cls.array_lengths[k]
        fields.append('F("%s", T.%s, %d)' % (fn, tmap[t], alen))
    # extension detection via orders: fields after cls.orders? pymavlink: unpacker uses crc over base fields
    out.append('        MsgDef(%d, "%s", %d, listOf(%s)),' % (mid, name, crc, ", ".join(fields)))
out[-1] = out[-1].rstrip(",")
out += ["    ).associateBy { it.id }","    val byName: Map<String, MsgDef> = all.values.associateBy { it.name }","}"]
open(sys.argv[1],"w").write("\n".join(out)+"\n")
# extension info
for name in want:
    cls = getattr(m, "MAVLink_%s_message" % name.lower())
    print(name, cls.id, cls.crc_extra, [ (f) for f in cls.ordered_fieldnames], getattr(cls,'extensions',None) is not None, cls.unpacker.size if hasattr(cls,'unpacker') else None)
