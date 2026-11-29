"""Only an owned, disposable ClipMeshSecurity060 emulator; synthetic sinks never touch the host clipboard."""
from pathlib import Path
import base64,hashlib,json,os,socket,subprocess,time,urllib.request,uuid
ROOT=Path(__file__).resolve().parents[2]
QA=Path(os.environ.get('CLIPMESH_SECURITY_QA_OUTPUT',str(ROOT/'build/qa/security-060')))
QA.mkdir(parents=True,exist_ok=True)
ADB=r'J:\Android studio-sdk\platform-tools\adb.exe'
DOTNET=r'J:\dotnet\dotnet.exe'
SERIAL='emulator-5588'
ENV={**os.environ,'DOTNET_ROOT':r'J:\dotnet','DOTNET_CLI_HOME':str(ROOT/'build/dotnet-home')}

def raw_adb(*args,timeout=12,check=True):
    p=subprocess.run([ADB,'-s',SERIAL,*args],capture_output=True,timeout=timeout)
    if check and p.returncode:raise RuntimeError('ADB operation failed: '+args[0]+'; '+p.stderr.decode('utf-8','replace')[:200])
    return p.stdout.decode('utf-8','replace').strip()
def guard():
    assert raw_adb('shell','getprop','ro.boot.qemu.avd_name')=='ClipMeshSecurity060','Unexpected device; refusing modification'
def adb(*args,**kwargs):guard();return raw_adb(*args,**kwargs)
def wait_for(name,fn,seconds=40):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        value=fn()
        if value:return value
        time.sleep(.4)
    raise RuntimeError('Timed out: '+name)
def state():
    p=subprocess.run([ADB,'-s',SERIAL,'shell','run-as','com.clipmesh.android','cat','files/qa-state.json'],capture_output=True,timeout=10)
    if p.returncode:return {}
    try:d=json.loads(p.stdout)
    except ValueError:return {}
    if 'error' in d:raise RuntimeError('Instrumentation: '+d['error'])
    return d

def main():
    print('Waiting for owned disposable emulator boot...',flush=True)
    wait_for('emulator boot',lambda:raw_adb('shell','getprop','sys.boot_completed',timeout=8,check=False)=='1',180)
    guard();adb('shell','settings','put','global','device_provisioned','1');adb('shell','settings','put','secure','user_setup_complete','1')
    guard();raw_adb('shell','locksettings','clear','--old','2468',check=False)
    adb('shell','input','keyevent','224');adb('shell','wm','dismiss-keyguard')
    adb('install','-r',str(ROOT/'android/app/build/outputs/apk/debug/app-debug.apk'),timeout=120)
    adb('install','-r',str(ROOT/'android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'),timeout=120)
    adb('shell','pm','clear','com.clipmesh.android')
    with socket.socket() as s:s.bind(('127.0.0.1',0));port=s.getsockname()[1]
    group=os.urandom(32);seed=os.urandom(32);token=uuid.uuid4().hex+uuid.uuid4().hex
    config={'root':str(QA/('desktop-profile-'+uuid.uuid4().hex)),'endpoint':f'ws://127.0.0.1:{port}/v1/connect','token':token,'key':base64.b64encode(group).decode(),'seed':base64.b64encode(seed).decode()}
    config_file=QA/'network-fixture.private';config_file.write_text(json.dumps(config),encoding='utf-8')
    relay=subprocess.Popen([str(ROOT/'build/qa/security-060/clipmesh-relay.exe'),'-listen',f'127.0.0.1:{port}','-data',str(QA/('relay-data-'+uuid.uuid4().hex)),'-desktop-session'],stdin=subprocess.PIPE,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,text=True)
    relay.stdin.write(json.dumps({'owner':'desktop-security-fixture','token':token})+'\n');relay.stdin.flush()
    def healthy():
        try:
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(f'http://127.0.0.1:{port}/health',timeout=1) as res:return res.status==200
        except Exception:return False
    wait_for('private loopback relay',healthy,15)
    desktop=subprocess.Popen([DOTNET,str(ROOT/'tests/security/bin/Release/net8.0/ClipMesh.SecurityChecks.dll'),'--network-fixture',str(config_file)],cwd=ROOT,env=ENV,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=(QA/'desktop-fixture-error.log').open('w',encoding='utf-8'),text=True,encoding='utf-8')
    ready=json.loads(desktop.stdout.readline());assert ready['ready']
    mobile={k:v for k,v in config.items() if k in {'token','key'}};mobile.update(endpoint=f'ws://10.0.2.2:{port}/v1/connect',desktopPublic=ready['publicKey'])
    fixture=QA/'mobile-fixture.private';fixture.write_text(json.dumps(mobile),encoding='utf-8')
    adb('push',str(fixture),'/data/local/tmp/clipmesh-security-fixture.json')
    adb('shell','run-as','com.clipmesh.android','mkdir','-p','files')
    adb('shell','run-as','com.clipmesh.android','cp','/data/local/tmp/clipmesh-security-fixture.json','files/qa-fixture.json')
    guard();instrument=subprocess.Popen([ADB,'-s',SERIAL,'shell','am','instrument','-w','com.clipmesh.android.test/com.clipmesh.android.SecurityInstrumentation'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,encoding='utf-8',errors='replace')
    results={}
    def desktop_command(op,**values):
        desktop.stdin.write(json.dumps({'op':op,**values})+'\n');desktop.stdin.flush();line=desktop.stdout.readline()
        if not line:raise RuntimeError('Desktop fixture stopped: '+desktop.stderr.read()[:300])
        return json.loads(line)
    def control(action,**values):
        obj={'id':uuid.uuid4().hex,'action':action,**values};file=QA/'mobile-control.json';file.write_text(json.dumps(obj),encoding='utf-8')
        adb('push',str(file),'/data/local/tmp/clipmesh-security-control.json');adb('shell','run-as','com.clipmesh.android','cp','/data/local/tmp/clipmesh-security-control.json','files/qa-control.json');return obj['id']
    def check(name,condition):
        if not condition:raise AssertionError(name)
        results[name]=True;print('PASS '+name,flush=True)
    try:
        wait_for('instrumented app ready',lambda:state().get('running'),35)
        check('android_privacy_defaults_off_and_decline_blocks_cloud',state().get('privacyChecks') is True)
        text='synthetic-before-lock-'+uuid.uuid4().hex;digest=hashlib.sha256(text.encode()).hexdigest()
        desktop_command('send',payload=base64.b64encode(text.encode()).decode())
        wait_for('desktop-to-Android secure delivery',lambda:digest in state().get('received',[]),40)
        check('real_android_service_receives_noise_text',True)
        text2='synthetic-android-to-desktop-'+uuid.uuid4().hex;digest2=hashlib.sha256(text2.encode()).hexdigest()
        control('send',payload=base64.b64encode(text2.encode()).decode())
        wait_for('Android-to-desktop secure delivery',lambda:digest2 in desktop_command('stats')['received'],40)
        check('real_android_service_sends_noise_text',True)
        # All values are fixtures. Confirm legacy secret values were transparently replaced, without displaying them.
        prefs=adb('shell','run-as','com.clipmesh.android','cat','shared_prefs/clipmesh.xml')
        check('real_android_keystore_seals_pairing_secrets',mobile['key'] not in prefs and token not in prefs and 'CMPS1:' in prefs)
        adb('shell','locksettings','set-pin','2468')
        before=len(state().get('received',[]))
        adb('shell','input','keyevent','223')
        locked=wait_for('actual device locked and protected storage blocked',lambda: (lambda s:s if s.get('locked') and s.get('storageBlocked') and '锁屏' in s.get('syncStatus','') else None)(state()),20)
        check('lockscreen_blocks_keystore_storage_access',locked['storageBlocked'])
        check('encrypted_image_pipe_closes_on_lock_without_crashing',locked.get('encryptedImagePipeChecked') and locked.get('imagePipeStoppedOnLock'))
        during='synthetic-held-while-locked-'+uuid.uuid4().hex;during_digest=hashlib.sha256(during.encode()).hexdigest()
        desktop_command('send',payload=base64.b64encode(during.encode()).decode());time.sleep(3)
        check('locked_service_does_not_decrypt_or_deliver',len(state().get('received',[]))==before)
        adb('shell','input','keyevent','224');time.sleep(1);adb('shell','input','swipe','540','1600','540','300','300');time.sleep(1);adb('shell','input','text','2468');time.sleep(.3);adb('shell','input','keyevent','66')
        wait_for('actual device unlock',lambda:state().get('running') and not state().get('locked'),25)
        wait_for('new handshake delivers retained item after unlock',lambda:during_digest in state().get('received',[]),45)
        check('unlock_rehandshakes_and_delivers_retained_item',True)
        # The first item must never be written a second time by retries or route reset.
        check('unlock_does_not_replay_old_application_item',state().get('received',[]).count(digest)==1)
        control('verifyTamper')
        wait_for('protected identity tamper check',lambda:state().get('credentialTamperChecked'),15)
        check('plaintext_identity_and_missing_seed_cannot_trigger_regeneration',True)
        (QA/'final-native-state.json').write_text(json.dumps(state(),ensure_ascii=False,indent=2),encoding='utf-8')
        stop_id=control('stop');instrument.wait(timeout=15);output=instrument.stdout.read();assert instrument.returncode==0 and 'PASS real Android Keystore' in output,output[-700:]
        (QA/'emulator-results.json').write_text(json.dumps({'results':results,'serial':SERIAL,'avd':'ClipMeshSecurity060','real_user_clipboard_used':False,'real_phone_used':False,'online_cloud_used':False},ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        print('Disposable-emulator lock/unlock verification passed.',flush=True)
    except Exception:
        try:(QA/'last-desktop-state.json').write_text(json.dumps(desktop_command('stats'),indent=2),encoding='utf-8')
        except Exception:pass
        try:(QA/'last-native-state.json').write_text(json.dumps(state(),ensure_ascii=False,indent=2),encoding='utf-8')
        except Exception:pass
        capture=subprocess.run([ADB,'-s',SERIAL,'exec-out','screencap','-p'],capture_output=True,timeout=15)
        if capture.returncode==0:(QA/'native-fixture-screen.png').write_bytes(capture.stdout)
        pid=raw_adb('shell','pidof','com.clipmesh.android',check=False)
        if pid.strip().isdigit():
            logs=raw_adb('logcat','-d','--pid='+pid.strip(),'-t','250',timeout=15,check=False)
            (QA/'native-fixture-app.log').write_text(logs,encoding='utf-8')
        raise
    finally:
        try:desktop_command('stop')
        except Exception:pass
        desktop.stdin.close()
        # Collect only the isolated fixture diagnostic stream, never application data.
        try:desktop.wait(timeout=8)
        except subprocess.TimeoutExpired:desktop.terminate();desktop.wait(timeout=5)
        if desktop.stderr is not None:(QA/'desktop-fixture-error.log').write_text(desktop.stderr.read(),encoding='utf-8')
        relay.stdin.close()
        try:relay.wait(timeout=8)
        except subprocess.TimeoutExpired:relay.terminate();relay.wait(timeout=5)
        if instrument.poll() is None:
            try:control('stop');instrument.wait(timeout=10)
            except Exception:instrument.terminate()
        # Only our explicitly verified disposable emulator may be stopped.
        guard();raw_adb('emu','kill',check=False)

if __name__=='__main__':main()
