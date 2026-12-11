from pymavlink import mavutil
import time
m=mavutil.mavlink_connection('udpin:0.0.0.0:14550',source_system=250)
m.wait_heartbeat(timeout=30)
for n,v,t in (("COM_ARM_EKF_VEL",1.0,9),("COM_ARM_EKF_POS",1.0,9),("COM_ARM_EKF_HGT",1.0,9),("COM_ARM_EKF_YAW",1.0,9)):
    m.mav.param_set_send(1,1,n.encode(),v,t); time.sleep(0.3)
    r=m.recv_match(type='PARAM_VALUE',blocking=True,timeout=3); print(n, r.param_value if r else None)
