import time,sys
from pymavlink import mavutil
time.sleep(2)
m=mavutil.mavlink_connection('tcp:127.0.0.1:5762',source_system=254)
m.wait_heartbeat()
# esperar a que esté armado en AUTO
while True:
    hb=m.recv_match(type='HEARTBEAT',blocking=True,timeout=600)
    if hb and hb.get_srcSystem()==1 and hb.type==1 and hb.base_mode&128: break
print("SHOVE: armado, lanzo en 3 s",flush=True); time.sleep(3)
for n,v in (("TKOFF_THR_MINACC",0.0),):
    m.mav.param_set_send(1,1,n.encode(),v,mavutil.mavlink.MAV_PARAM_TYPE_REAL32); time.sleep(0.3)
print("SHOVE: lanzado",flush=True)
