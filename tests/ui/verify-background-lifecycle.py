"""Actual service death, task removal and AVD reboot. Never operate on a physical device."""
from pathlib import Path
import base64,hashlib,importlib.util,json,os,re,socket,subprocess,time,urllib.request,uuid,xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[2];OUT=ROOT/'build/qa/lifecycle-064';OUT.mkdir(parents=True,exist_ok=True)
ADB=r'J:\Android studio-sdk\platform-tools\adb.exe';DOTNET=r'J:\dotnet\dotnet.exe'
SERIAL='emulator-5588';PKG='com.clipmesh.android';checks={};observations={};processes=[]
ENV={**os.environ,'DOTNET_CLI_HOME':str(ROOT/'build/dotnet-home')}
def raw(*args,check=True,timeout=15):
 p=subprocess.run([ADB,'-s',SERIAL,*args],capture_output=True,timeout=timeout)
 if check and p.returncode:raise RuntimeError('ADB '+args[0]+' failed')
 return p.stdout.decode('utf-8','replace').strip()
def guard():assert raw('shell','getprop','ro.boot.qemu.avd_name')=='ClipMeshSecurity060','Owned test AVD required'
def adb(*args,**kw):guard();return raw(*args,**kw)
def wait(name,fn,seconds=55):
 end=time.monotonic()+seconds
 while time.monotonic()<end:
  v=fn()
  if v:return v
  time.sleep(.3)
 raise AssertionError(name)
def check(ok,name):
 assert ok,name
 checks[name]=True;print('PASS '+name,flush=True)
 (OUT/'lifecycle-progress.json').write_text(json.dumps({'checks':checks,'observations':observations},ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
def process(args,**kw):
 p=subprocess.Popen(args,cwd=ROOT,env=ENV,**kw);processes.append(p);return p
def prefs():
 text=adb('shell','run-as',PKG,'cat','shared_prefs/clipmesh.xml',check=False)
 try:return {n.get('name'):n.get('value',n.text or '') for n in ET.fromstring(text)}
 except ET.ParseError:return {}
def profile():
 p=prefs();keys=['endpoint','device_id','token','encryption_key','signing_seed_v2','peer_signing_public']
 assert all(p.get(k,'').startswith('CMPS1:') for k in keys),'Synthetic profile must remain protected'
 return hashlib.sha256(json.dumps({k:p[k] for k in keys},sort_keys=True).encode()).digest()
def pid():return adb('shell','pidof',PKG,check=False).split()[:1]
def service():
 raw_state=adb('shell','dumpsys','activity','service',PKG+'/.SyncService',check=False)
 for line in raw_state.splitlines():
  if line.strip().startswith('{'):
   try:return json.loads(line.strip())
   except ValueError:pass
 return None
def ready():
 s=service()
 return s if s and s.get('transportReady') and any(x.get('ready') for x in s.get('lan',{}).get('sessions',[])) else None
def launch():adb('shell','am','start','-n',PKG+'/.MainActivity');wait('secure service',ready)
def no_service_window(seconds):
 end=time.monotonic()+seconds
 while time.monotonic()<end:
  if service() is not None:return False
  time.sleep(.8)
 return True
def unlock():
 adb('shell','input','keyevent','224');adb('shell','wm','dismiss-keyguard');adb('shell','input','keyevent','82')
def reboot():
 guard();adb('reboot');time.sleep(2)
 wait('test AVD reboot completed',lambda:raw('shell','getprop','sys.boot_completed',check=False,timeout=8)=='1',210)
 guard();unlock()
def configure(boot,recover,hide,seed=False):
 adb('shell','am','force-stop',PKG)
 args=[ADB,'-s',SERIAL,'shell','am','instrument','-w','-e','scenario','lifecycle-config']
 for k,v in [('boot',boot),('recover',recover),('hide',hide),('seed',seed)]:args+=['-e',k,str(v).lower()]
 args+=[PKG+'.test/'+PKG+'.SecurityInstrumentation']
 guard();r=subprocess.run(args,capture_output=True,timeout=55).stdout.decode('utf-8','replace')
 m=re.search(r'lifecycle_results=(\{[^\r\n]+\})',r)
 if not m:
  e=re.search(r'lifecycle_error=([^\r\n]+)',r);raise AssertionError('Native lifecycle setup: '+(e.group(1) if e else 'no result'))
 result=json.loads(m.group(1));assert all(result.values());checks.update(result)
def main():
 guard();unlock()
 for file in ['android/app/build/outputs/apk/debug/app-debug.apk','android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
  check('Success' in adb('install','-r',str(ROOT/file),timeout=120),'installed_'+Path(file).name)
 adb('shell','am','force-stop',PKG);check('Success' in adb('shell','pm','clear',PKG),'reset_only_owned_synthetic_avd_app')
 adb('shell','run-as',PKG,'mkdir','-p','files')
 old_wifi=adb('shell','settings','get','global','wifi_on');old_data=adb('shell','settings','get','global','mobile_data')
 adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
 with socket.socket() as s:s.bind(('127.0.0.1',0));port=s.getsockname()[1]
 token=uuid.uuid4().hex+uuid.uuid4().hex
 config={'root':str(OUT/('desktop-'+uuid.uuid4().hex)),'endpoint':f'ws://127.0.0.1:{port}/v1/connect','token':token,'key':base64.b64encode(os.urandom(32)).decode(),'seed':base64.b64encode(os.urandom(32)).decode()}
 cfg=OUT/'network-fixture.private';cfg.write_text(json.dumps(config),encoding='utf-8')
 relay=process([str(ROOT/'build/qa/security-060/clipmesh-relay.exe'),'-listen',f'127.0.0.1:{port}','-data',str(OUT/('relay-'+uuid.uuid4().hex)),'-desktop-session'],stdin=subprocess.PIPE,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,text=True)
 relay.stdin.write(json.dumps({'owner':'desktop-lifecycle-fixture','token':token})+'\n');relay.stdin.flush()
 def health():
  try:
   with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(f'http://127.0.0.1:{port}/health',timeout=1) as r:return r.status==200
  except Exception:return False
 wait('private relay',health,15)
 desktop=process([DOTNET,str(ROOT/'tests/security/bin/Release/net8.0/ClipMesh.SecurityChecks.dll'),'--network-fixture',str(cfg)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True,encoding='utf-8')
 initial=json.loads(desktop.stdout.readline());assert initial['ready']
 def command(op,**values):
  desktop.stdin.write(json.dumps({'op':op,**values})+'\n');desktop.stdin.flush()
  if op=='stop':return {}
  return json.loads(desktop.stdout.readline())
 seed_value='synthetic-lifecycle-'+uuid.uuid4().hex
 fixture={'endpoint':f'ws://10.0.2.2:{port}/v1/connect','token':token,'key':config['key'],'desktopPublic':initial['publicKey'],'payload':seed_value}
 f=OUT/'mobile-fixture.private';f.write_text(json.dumps(fixture),encoding='utf-8')
 adb('push',str(f),'/data/local/tmp/clipmesh-lifecycle-fixture.json');adb('shell','run-as',PKG,'cp','/data/local/tmp/clipmesh-lifecycle-fixture.json','files/qa-lifecycle-fixture.json')
 try:
  configure(True,True,True,seed=True);launch();expected=profile()
  wait('seed delivered',lambda:hashlib.sha256(seed_value.encode()).hexdigest() in command('stats')['received'])
  check(profile()==expected,'initial_synthetic_delivery_and_identity_preserved')
  adb('shell','input','keyevent','3');old_pid=pid();assert len(old_pid)==1
  started=time.monotonic();adb('shell','run-as',PKG,'kill','-9',old_pid[0])
  wait('sticky foreground service restarted without launching UI',lambda:pid() and pid()!=old_pid and ready(),75)
  observations['abrupt_process_death_restart_seconds']=round(time.monotonic()-started,2)
  check(profile()==expected,'enabled_recovery_restarts_after_abrupt_process_death')
  # Keep a random item queued through a real AVD reboot, then restore its network.
  adb('shell','svc','wifi','disable');adb('shell','svc','data','disable');time.sleep(1)
  held='synthetic-boot-held-'+uuid.uuid4().hex;held_hash=hashlib.sha256(held.encode()).hexdigest()
  adb('shell','am','start','-n',PKG+'/.MainActivity','-a','android.intent.action.SEND','-t','text/plain','--es','android.intent.extra.TEXT',held)
  wait('offline item persisted before reboot',lambda:(service() or {}).get('pendingCount',0)>0)
  reboot();wait('BOOT_COMPLETED starts service without opening app',lambda:(service() or {}).get('lastRecoveryRequest')=='BOOT',65)
  check(profile()==expected,'actual_avd_boot_restores_with_original_profile')
  adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
  wait('held item delivered after boot',lambda:held_hash in command('stats')['received'],65)
  wait('queue cleared only after receipt',lambda:(service() or {}).get('pendingCount',-1)==0)
  check(profile()==expected,'pending_item_survives_boot_and_receives_authenticated_receipt')
  configure(False,True,False);launch()
  adb('shell','input','keyevent','187');time.sleep(1)
  adb('shell','input','swipe','540','1200','540','100','350')
  wait('task removal callback continued',lambda:prefs().get('recovery_task_removed')=='continued',15)
  check(ready() is not None,'swiping_task_with_recovery_enabled_keeps_service')
  configure(False,False,False);launch();old_pid=pid();adb('shell','input','keyevent','3');adb('shell','run-as',PKG,'kill','-9',old_pid[0])
  check(no_service_window(25),'disabled_recovery_does_not_restart_killed_service')
  launch();adb('shell','input','keyevent','187');time.sleep(1);adb('shell','input','swipe','540','1200','540','100','350')
  wait('task removal stops by user choice',lambda:prefs().get('recovery_task_removed')=='stopped_by_choice',15)
  check(no_service_window(12) and prefs().get('sync_enabled')=='false','swiping_task_with_recovery_disabled_stops_sync')
  configure(True,True,False);launch()
  # Actual Android Task Manager stop semantics: no callbacks are assumed.
  adb('shell','am','stop-app',PKG)
  check(no_service_window(15),'android_task_manager_stop_is_not_resurrected')
  reboot();check(no_service_window(20),'task_manager_user_stop_is_respected_after_boot')
  # A direct launch is the user's explicit permission to resume.
  launch();check(profile()==expected,'manual_launch_resumes_after_user_stop')
  # Tap the app's real stop button, rather than invoking an internal service action.
  spec=importlib.util.spec_from_file_location('ui',ROOT/'tests/ui/verify-mobile-home.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
  h.OUT=OUT/'ui';h.OUT.mkdir(exist_ok=True)
  h.tap('设置');h.reveal('设备连接');h.tap('设备连接');h.reveal('停止同步');h.tap('停止同步')
  check(no_service_window(12) and prefs().get('sync_enabled')=='false','in_app_stop_cancels_all_automatic_restore_intent')
  # Re-enable through the user's native controls, then exercise genuine force-stop.
  configure(True,True,True);launch();adb('shell','am','force-stop',PKG)
  check(no_service_window(15),'force_stop_is_not_bypassed')
  reboot();check(no_service_window(20),'force_stop_remains_stopped_after_reboot')
  # A bounded survival observation, never represented as hours or OEM validation.
  launch();adb('shell','input','keyevent','3');start=time.monotonic();samples=0
  print('Observing hidden background service for 180 seconds...',flush=True)
  locked_samples=0
  while time.monotonic()-start<180:
   current=service()
   assert current is not None and pid(),'service stopped during bounded background observation'
   if(current.get('unlocked') is False):locked_samples+=1
   assert profile()==expected; samples+=1;time.sleep(3)
  unlock();wait('secure session ready after observation unlock',ready,45)
  observations['background_observation_seconds']=round(time.monotonic()-start,2);observations['background_samples']=samples
  observations['locked_samples_during_observation']=locked_samples
  check(True,'hidden_background_service_survives_bounded_observation')
  report={'version':'0.6.4','serial':SERIAL,'avd':'ClipMeshSecurity060','sdk':int(adb('shell','getprop','ro.build.version.sdk')),
   'checks':checks,'observations':observations,'debug_apk_sha256':hashlib.sha256((ROOT/'android/app/build/outputs/apk/debug/app-debug.apk').read_bytes()).hexdigest(),
   'physical_phone_used':False,'real_accounts_or_clipboard_used':False,'limits':['Only a project-owned SDK-specific AVD; no OEM physical phone or hours-long endurance result.','Abrupt process death uses run-as kill -9 on the test app, not a real low-memory killer event.','User force-stop intentionally requires direct user launch; no workaround is installed.']}
  (OUT/'lifecycle-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
  print('Native lifecycle and actual AVD reboot verification passed',flush=True)
 finally:
  guard();adb('shell','svc','wifi','enable' if old_wifi in ('1','2') else 'disable');adb('shell','svc','data','enable' if old_data=='1' else 'disable')
  adb('shell','am','force-stop',PKG,check=False)
  try:command('stop')
  except Exception:pass
  for p in reversed(processes):
   if p.poll() is None:
    try:
     if p.stdin:p.stdin.close()
     p.wait(timeout=5)
    except Exception:p.terminate()
if __name__=='__main__':main()
