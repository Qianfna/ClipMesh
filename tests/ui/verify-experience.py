"""Ordinary Android app on owned AVD; real sockets, synthetic payloads and private profiles only."""
from pathlib import Path
import base64,hashlib,http.server,json,os,re,socket,subprocess,threading,time,urllib.request,uuid
ROOT=Path(__file__).resolve().parents[2]
OUT=ROOT/'build/qa/experience-063';OUT.mkdir(parents=True,exist_ok=True)
ADB=r'J:\Android studio-sdk\platform-tools\adb.exe';DOTNET=r'J:\dotnet\dotnet.exe'
SERIAL='emulator-5588';PKG='com.clipmesh.android'
ENV={**os.environ,'DOTNET_CLI_HOME':str(ROOT/'build/dotnet-home')}
checks={};processes=[]
def raw(*args,check=True,timeout=30):
 p=subprocess.run([ADB,'-s',SERIAL,*args],capture_output=True,timeout=timeout)
 if check and p.returncode:raise RuntimeError('ADB '+args[0]+' failed')
 return p.stdout.decode('utf-8','replace').strip()
def guard():assert raw('shell','getprop','ro.boot.qemu.avd_name')=='ClipMeshSecurity060','Owned synthetic AVD required'
def adb(*args,**kw):guard();return raw(*args,**kw)
def wait(name,fn,seconds=45):
 end=time.monotonic()+seconds
 while time.monotonic()<end:
  v=fn()
  if v:return v
  time.sleep(.25)
 raise AssertionError(name)
def check(ok,name):
 assert ok,name
 checks[name]=True;print('PASS '+name,flush=True)
def state():
 p=adb('shell','run-as',PKG,'cat','files/qa-experience-state.json',check=False)
 try:s=json.loads(p)
 except ValueError:return {}
 if 'error' in s:raise RuntimeError('Native check '+s.get('failedCheck','unknown')+' failed ('+s['error']+')')
 return s
def push_json(value,name):
 f=OUT/(name+'.private');f.write_text(json.dumps(value),encoding='utf-8')
 adb('push',str(f),'/data/local/tmp/'+name+'.json');adb('shell','run-as',PKG,'cp','/data/local/tmp/'+name+'.json','files/'+name+'.json')
def control(action,**values):
 v={'id':uuid.uuid4().hex,'action':action,**values};push_json(v,'qa-experience-control')
 wait('native command '+action,lambda:state().get('commandId')==v['id'],12)
def owned_process(args,**kw):
 p=subprocess.Popen(args,cwd=ROOT,env=ENV,**kw);processes.append(p);return p
class Reject(http.server.BaseHTTPRequestHandler):
 def do_POST(self):
  self.rfile.read(int(self.headers.get('Content-Length',0)));self.send_response(403);self.end_headers();self.wfile.write(b'{}')
 def log_message(self,*a):pass
def main():
 guard();adb('shell','input','keyevent','224');adb('shell','wm','dismiss-keyguard');adb('shell','input','keyevent','82');time.sleep(.6)
 for file in ['android/app/build/outputs/apk/debug/app-debug.apk','android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']:
  check('Success' in adb('install','-r',str(ROOT/file),timeout=120),'install_'+Path(file).name)
 # Only this guarded, project-owned emulator has synthetic data reset for this suite.
 adb('shell','am','force-stop',PKG);check('Success' in adb('shell','pm','clear',PKG),'reset_owned_synthetic_avd_app')
 adb('shell','run-as',PKG,'mkdir','-p','files')
 old_wifi=adb('shell','settings','get','global','wifi_on');old_data=adb('shell','settings','get','global','mobile_data')
 adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
 reject=http.server.ThreadingHTTPServer(('127.0.0.1',0),Reject);threading.Thread(target=reject.serve_forever,daemon=True).start()
 with socket.socket() as s:s.bind(('127.0.0.1',0));port=s.getsockname()[1]
 config={'root':str(OUT/('profile-'+uuid.uuid4().hex)),'endpoint':f'ws://127.0.0.1:{port}/v1/connect','token':uuid.uuid4().hex+uuid.uuid4().hex,'key':base64.b64encode(os.urandom(32)).decode(),'seed':base64.b64encode(os.urandom(32)).decode()}
 cfg=OUT/'network-fixture.private';cfg.write_text(json.dumps(config),encoding='utf-8')
 relay_data=OUT/('relay-'+uuid.uuid4().hex)
 def start_relay():
  p=owned_process([str(ROOT/'build/qa/security-060/clipmesh-relay.exe'),'-listen',f'127.0.0.1:{port}','-data',str(relay_data),'-desktop-session'],stdin=subprocess.PIPE,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,text=True)
  p.stdin.write(json.dumps({'owner':'desktop-experience-fixture','token':config['token']})+'\n');p.stdin.flush()
  def health():
   try:
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(f'http://127.0.0.1:{port}/health',timeout=1) as r:return r.status==200
   except Exception:return False
  wait('private relay health',health,15);return p
 def start_desktop():
  p=owned_process([DOTNET,str(ROOT/'tests/security/bin/Release/net8.0/ClipMesh.SecurityChecks.dll'),'--network-fixture',str(cfg)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True,encoding='utf-8')
  ready=json.loads(p.stdout.readline());assert ready['ready'];return p,ready
 def command(op,**values):
  desktop.stdin.write(json.dumps({'op':op,**values})+'\n');desktop.stdin.flush()
  if op=='stop':return {}
  return json.loads(desktop.stdout.readline())
 relay=None;desktop=None;instrument=None
 try:
  relay=start_relay();desktop,ready=start_desktop()
  payload={'endpoint':f'ws://10.0.2.2:{port}/v1/connect','deviceId':'alice','token':config['token'],'encryptionKey':config['key'],'signingPublicKey':ready['publicKey']}
  pairing=OUT/'pairing-fixture.private';pairing.write_text(json.dumps(payload),encoding='utf-8')
  def pair_server():
   p=owned_process([DOTNET,str(ROOT/'tests/windows/bin/Release/net8.0/ClipMesh.Checks.dll'),'--experience-pairing',str(pairing)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True)
   return int(p.stdout.readline())
  fixture={'endpoint':payload['endpoint'],'token':config['token'],'key':config['key'],'desktopPublic':ready['publicKey'],
   'autoPairAddress':f'http://10.0.2.2:{pair_server()}','pairAddress':f'http://10.0.2.2:{pair_server()}',
   'invalidPairAddress':f'http://10.0.2.2:{reject.server_port}'}
  push_json(fixture,'qa-experience-fixture')
  instrument=owned_process([ADB,'-s',SERIAL,'shell','am','instrument','-w','-e','scenario','experience',PKG+'.test/'+PKG+'.SecurityInstrumentation'],stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True,encoding='utf-8',errors='replace')
  wait('ordinary app pairing and foreground send',lambda:state().get('running'),75)
  native=state()['checks'];check(all(native.values()),'native_pairing_and_ordinary_foreground_checks')
  def send(name):
   value='synthetic-'+name+'-'+uuid.uuid4().hex;digest=hashlib.sha256(value.encode()).hexdigest()
   control('share',payload=value)
   wait('delivery '+name,lambda:digest in command('stats')['received'],45)
   wait('outbox receipt '+name,lambda:state().get('pending')==0,40)
   check(state().get('profilePreserved') and not state().get('enhanced'),name)
  send('system_share_without_enhancement')
  control('background');check(not state().get('enhanced'),'background_does_not_claim_clipboard_capture')
  control('foreground')
  adb('shell','svc','wifi','disable');adb('shell','svc','data','disable')
  wait('network unavailable fact',lambda:state().get('network') is False,20)
  offline='synthetic-offline-'+uuid.uuid4().hex;digest=hashlib.sha256(offline.encode()).hexdigest();control('share',payload=offline)
  wait('offline queue retained',lambda:state().get('pending',0)>0)
  check('网络不可用' in state()['status'],'network_unavailable_has_actionable_retained_queue_status')
  adb('shell','svc','wifi','enable');adb('shell','svc','data','enable')
  wait('offline queue delivered after network recovery',lambda:digest in command('stats')['received'],55)
  wait('offline queue receipt',lambda:state().get('pending')==0,40)
  check(state()['profilePreserved'],'network_recovery_delivers_retained_item')
  adb('shell','svc','wifi','disable');wait('mobile route',lambda:state().get('secure') is True,30);send('wifi_to_mobile_network_switch')
  adb('shell','svc','wifi','enable');wait('wifi route',lambda:state().get('secure') is True,30);send('mobile_to_wifi_network_switch')
  # Stop only the fixture's relay and desktop, preserving their generated profile.
  command('stop');desktop.wait(timeout=15);relay.stdin.close();relay.wait(timeout=15)
  value='synthetic-relay-outage-'+uuid.uuid4().hex;digest=hashlib.sha256(value.encode()).hexdigest();control('share',payload=value)
  wait('relay outage queue',lambda:state().get('pending',0)>0)
  check('已送达' not in state()['status'],'relay_outage_never_claims_delivery')
  relay=start_relay();desktop,ready=start_desktop()
  wait('relay return delivery',lambda:digest in command('stats')['received'],65);wait('relay return receipt',lambda:state().get('pending')==0)
  check(state()['profilePreserved'],'relay_restart_rehandshakes_and_delivers')
  control('restart-service');wait('service restart handshake',lambda:state().get('secure') is True,40);send('service_restart_preserves_pairing_and_delivery')
  adb('shell','pm','revoke',PKG,'android.permission.POST_NOTIFICATIONS',check=False)
  control('settings');check(state().get('notifications') is False,'notification_revocation_is_rechecked')
  send('sharing_still_works_after_notification_revocation')
  final=state();control('finish');output=instrument.communicate(timeout=20)[0]
  match=re.search(r'experience_results=(\{[^\r\n]+\})',output);assert match,'Native instrumentation did not report success'
  native=json.loads(match.group(1))
  # A real app process restart, retaining its data and identity, then a synthetic ACTION_SEND.
  adb('shell','am','force-stop',PKG);adb('shell','am','start','-n',PKG+'/.MainActivity')
  value='synthetic-process-restart-'+uuid.uuid4().hex;digest=hashlib.sha256(value.encode()).hexdigest()
  adb('shell','am','start','-n',PKG+'/.MainActivity','-a','android.intent.action.SEND','-t','text/plain','--es','android.intent.extra.TEXT',value)
  wait('process restart delivery',lambda:digest in command('stats')['received'],55)
  check(True,'application_process_restart_retains_pairing_and_sends')
  report={'version':'0.6.3','owned_emulator':SERIAL,'app_permission_mode':'ordinary; no Shizuku or ADB clipboard helper','native_checks':native,'recovery_checks':checks,
   'final_pending':final['pending'],'profile_preserved':final['profilePreserved'],'physical_phone_tested':False,
   'limits':['OEM device background survival and reboot not established by emulator tests.','LAN/cloud route fallback is additionally tested in protocol and routing tests; no real cloud account used in this suite.']}
  (OUT/'experience-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
  print('Ordinary app native flow and recovery checks passed',flush=True)
 finally:
  guard();adb('shell','svc','wifi','enable' if old_wifi in ('1','2') else 'disable');adb('shell','svc','data','enable' if old_data=='1' else 'disable')
  adb('shell','am','force-stop',PKG,check=False);reject.shutdown()
  for p in reversed(processes):
   if p.poll() is None:
    try:
     if p.stdin:p.stdin.close()
     p.wait(timeout=3)
    except Exception:p.terminate()
if __name__=='__main__':main()
