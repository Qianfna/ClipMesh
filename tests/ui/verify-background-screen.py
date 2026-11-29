"""Bounded screen-off pause/resume on the existing owned lifecycle fixture, without resetting data."""
from pathlib import Path
import importlib.util,json,subprocess,time,urllib.request
ROOT=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('life',ROOT/'tests/ui/verify-background-lifecycle.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
h.guard();cfg=h.OUT/'network-fixture.private';config=json.loads(cfg.read_text(encoding='utf-8'));port=int(config['endpoint'].split(':')[2].split('/')[0])
old_background=h.adb('shell','cmd','appops','get',h.PKG,'RUN_ANY_IN_BACKGROUND')
# This owned AVD retains app-op choices across pm clear. Explicitly model the
# user's per-app "allow background" choice; never change a physical device.
h.adb('shell','cmd','appops','set',h.PKG,'RUN_ANY_IN_BACKGROUND','allow')
relay=h.process([str(ROOT/'build/qa/security-060/clipmesh-relay.exe'),'-listen',f'127.0.0.1:{port}','-data',str(h.OUT/'screen-relay'),'-desktop-session'],stdin=subprocess.PIPE,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,text=True)
relay.stdin.write(json.dumps({'owner':'desktop-lifecycle-fixture','token':config['token']})+'\n');relay.stdin.flush()
def healthy():
 try:
  with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(f'http://127.0.0.1:{port}/health',timeout=1) as r:return r.status==200
 except Exception:return False
h.wait('private relay ready',healthy,15)
desktop=h.process([h.DOTNET,str(ROOT/'tests/security/bin/Release/net8.0/ClipMesh.SecurityChecks.dll'),'--network-fixture',str(cfg)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True,encoding='utf-8')
assert json.loads(desktop.stdout.readline())['ready']
results={}
def checked(ok,name):
 assert ok,name
 results[name]=True;print('PASS '+name,flush=True)
try:
 h.unlock();h.launch();before=h.profile();pid=h.pid()
 h.adb('shell','input','keyevent','3');start_observation=time.monotonic();samples=0;locked_samples=0;ready_samples=0
 print('Observing actual service liveness separately from lock/session state for 180 seconds...',flush=True)
 while time.monotonic()-start_observation<180:
  state=h.service()
  assert state is not None and h.pid(),'Actual foreground service disappeared during observation'
  assert h.profile()==before
  locked_samples+=int(state.get('unlocked') is False)
  ready_samples+=int(any(x.get('ready') for x in state.get('lan',{}).get('sessions',[])))
  samples+=1;time.sleep(3)
 background_seconds=round(time.monotonic()-start_observation,2)
 checked(True,'hidden_background_service_survives_bounded_observation')
 h.unlock();h.wait('unlock resumes after background observation',h.ready,45)
 h.adb('shell','input','keyevent','3');h.adb('shell','input','keyevent','223')
 h.wait('screen-off pauses secure transport',lambda:(lambda s:s and s.get('unlocked') is False and s.get('transportReady') is False)(h.service()),15)
 start=time.monotonic();time.sleep(20)
 checked(h.service() is not None and h.pid()==pid,'foreground_service_survives_20_second_screen_off_window')
 observed=round(time.monotonic()-start,2)
 h.unlock();h.wait('unlock resumes secure session without opening app',h.ready,45)
 checked(h.profile()==before,'unlock_reestablishes_security_with_original_identity')
 report={'version':'0.6.4','checks':results,'screen_off_seconds':observed,'background_observation_seconds':background_seconds,'background_samples':samples,'locked_samples':locked_samples,'secure_ready_samples':ready_samples,'background_app_op':'allow (explicit per-app user-choice simulation)','serial':h.SERIAL,'sdk':int(h.adb('shell','getprop','ro.build.version.sdk')),'physical_phone_used':False,'scope':'Bounded service-liveness and 20-second screen-off observation with background allowed; capture/decryption pause while locked, no overnight survival claim'}
 (h.OUT/'screen-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
 print('Bounded screen-off lifecycle verification passed',flush=True)
finally:
 h.unlock();h.adb('shell','am','force-stop',h.PKG,check=False)
 mode='ignore' if 'RUN_ANY_IN_BACKGROUND: ignore' in old_background else 'allow' if 'RUN_ANY_IN_BACKGROUND: allow' in old_background else 'default'
 h.adb('shell','cmd','appops','set',h.PKG,'RUN_ANY_IN_BACKGROUND',mode)
 try:desktop.stdin.write('{"op":"stop"}\n');desktop.stdin.flush()
 except Exception:pass
 for p in reversed(h.processes):
  if p.poll() is None:
   try:
    if p.stdin:p.stdin.close()
    p.wait(timeout=5)
   except Exception:p.terminate()
