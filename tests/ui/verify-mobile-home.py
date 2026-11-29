"""Native UI checks on the project-owned disposable emulator. Synthetic input only."""
from pathlib import Path
import subprocess,time,json,re,xml.etree.ElementTree as ET,sys,hashlib,os
ROOT=Path(__file__).resolve().parents[2]
OUT=Path(os.environ.get('CLIPMESH_QA_OUTPUT',str(ROOT/'build/qa/home-ui-061/mobile')))
OUT.mkdir(parents=True,exist_ok=True)
ADB=r'J:\Android studio-sdk\platform-tools\adb.exe'
SERIAL='emulator-5588'
PKG='com.clipmesh.android'
checks={}
def raw(*args,binary=False):
    p=subprocess.run([ADB,'-s',SERIAL,*args],capture_output=True,timeout=45)
    if p.returncode:raise RuntimeError('ADB operation failed: '+args[0])
    return p.stdout if binary else p.stdout.decode('utf-8','replace').strip()
def guard():
    if raw('shell','getprop','ro.boot.qemu.avd_name')!='ClipMeshSecurity060':raise RuntimeError('Owned test emulator required')
def adb(*args,**kw):guard();return raw(*args,**kw)
def shell(command):return adb('shell',command)
def dump():
    shell('uiautomator dump /sdcard/clipmesh-home-ui.xml >/dev/null')
    return ET.fromstring(shell('cat /sdcard/clipmesh-home-ui.xml'))
def bounds(node):return list(map(int,re.findall(r'\d+',node.get('bounds',''))))
def nodes(text=None,rid=None,cls=None):
    return [n for n in dump().iter('node') if (text is None or n.get('text')==text or n.get('content-desc')==text) and (rid is None or n.get('resource-id','').endswith('/'+rid)) and (cls is None or n.get('class')==cls)]
def find(text=None,rid=None,cls=None):
    found=nodes(text,rid,cls)
    if not found:raise AssertionError('Missing expected UI control: '+str(text or rid or cls))
    return found[0]
def tap(text=None,rid=None):
    n=find(text,rid);x1,y1,x2,y2=bounds(n)
    shell(f'input tap {(x1+x2)//2} {(y1+y2)//2}');time.sleep(.25)
def scroll(top=False):
    size=shell('wm size');w,h=map(int,re.findall(r'(\d+)x(\d+)',size)[-1]);x=w//2
    y1,y2=(int(h*.32),int(h*.78)) if top else (int(h*.78),int(h*.30))
    shell(f'input swipe {x} {y1} {x} {y2} 280');time.sleep(.2)
def reveal(text):
    for i in range(5):
        if nodes(text):return
        scroll()
    raise AssertionError('Could not scroll to expected control: '+text)
def shot(name):
    (OUT/(name+'.png')).write_bytes(adb('exec-out','screencap','-p',binary=True))
    (OUT/(name+'.xml')).write_bytes(ET.tostring(dump(),encoding='utf-8'))
def check(value,name):
    if not value:raise AssertionError(name)
    checks[name]=True;print('PASS '+name,flush=True)
def start():
    shell('am start -n '+PKG+'/.MainActivity >/dev/null');time.sleep(.6)
def collapsed_home():
    shell('am force-stop '+PKG);start()
    lan=find('局域网连接');account=find('账号登录')
    check(bounds(lan)[1]<bounds(account)[1],'lan_before_account')
    check(not nodes(rid='cloud_username') and not nodes(rid='cloud_password'),'credentials_hidden_until_expanded')
    check(all(nodes(t) for t in ['首页','历史','设置']),'three_tabs_visible')
    return lan,account

if __name__ == "__main__":
    guard()
    # The previous security fixture may leave this owned AVD locked after reboot.
    # Reuse its documented synthetic fixture credential only on this verified test AVD.
    if 'RUNNING_LOCKED' in shell('dumpsys user'):
        fixture=(ROOT/'tests/security/verify-emulator.py').read_text(encoding='utf-8')
        match=re.search(r"set-pin','([0-9]+)'",fixture)
        if not match:raise RuntimeError('Missing disposable-emulator unlock fixture')
        shell('input keyevent 224');shell('input swipe 540 1600 540 300 300')
        shell('input text '+match.group(1));shell('input keyevent 66');time.sleep(1)
        check('RUNNING_UNLOCKED' in shell('dumpsys user'),'owned_emulator_unlocked')
        shell('locksettings clear --old '+match.group(1));shell('wm dismiss-keyguard')
    apk=Path(sys.argv[1]) if len(sys.argv)>1 else ROOT/'android/app/build/outputs/apk/release/app-release.apk'
    check('Success' in adb('install','-r',str(apk)),'release_apk_installed');time.sleep(.8)
    # This AVD is a synthetic test device owned by this project, never a physical phone.
    shell('am force-stop '+PKG);shell('pm clear '+PKG);shell('input keyevent 82');start()
    check(not any(n.get('checked')=='true' for n in dump().iter('node') if n.get('class')=='android.widget.CheckBox'),'local_consent_defaults_off')
    tap('我已阅读隐私政策，同意上述必要数据处理');tap('同意并启用');time.sleep(.6)
    collapsed_home();shot('home')
    tap('账号登录')
    check(bool(nodes(rid='cloud_username')) and bool(nodes(rid='cloud_password')),'account_header_tap_expands_inputs')
    name=find(rid='cloud_username');password=find(rid='cloud_password')
    check(name.get('text','')=='' and password.get('text','')=='','empty_inputs_have_no_placeholder_text')
    name_label=find('账号',cls='android.widget.TextView');initial_y=bounds(name_label)[1]
    tap(rid='cloud_username');time.sleep(.3)
    check(bounds(find('账号',cls='android.widget.TextView'))[1]<initial_y,'empty_focused_label_floats')
    shell('input text demo_account');tap(rid='cloud_password');time.sleep(.3)
    check(bool(nodes('账号',cls='android.widget.TextView')),'account_label_remains_after_typing_and_blur')
    shell('input text synthetic_ui_only');shell('input keyevent 4');time.sleep(1.8);shot('account-filled')
    scroll(top=True);tap('账号登录')
    check(not nodes(rid='cloud_password'),'account_can_collapse')
    tap('账号登录');check(find(rid='cloud_password').get('text','')=='','collapse_clears_password')
    reveal('使用邀请码注册');tap('使用邀请码注册');check(bool(nodes('邀请码',cls='android.widget.TextView')),'registration_has_floating_invite_label')
    reveal('已有账号，返回登录');tap('已有账号，返回登录')
    check(len(nodes(rid='cloud_username'))==1 and len(nodes(rid='cloud_password'))==1,'login_redraw_keeps_single_input_pair')
    # Clear the synthetic account without selecting or sending it to a server.
    tap(rid='cloud_username');shell('input keyevent 123');shell('input keyevent --longpress 67')
    # A force-stop starts a fresh empty form without persisting a credential draft.
    shell('am force-stop '+PKG);start();tap('账号登录');reveal('登录');tap('登录')
    check(bool(nodes('请输入用户名和密码')),'empty_login_validates_before_cloud_consent')
    shot('account-empty')
    collapsed_home();tap('局域网连接');check(bool(nodes(rid='pairing_code')),'lan_header_tap_expands_pairing')
    tap(rid='pairing_code');shell('input text 123456');shell('input keyevent 4')
    check(bool(nodes('电脑上的 6 位配对码',cls='android.widget.TextView')),'pairing_focus_callback_preserves_floating_label')
    shot('lan-expanded')
    old_font=shell('settings get system font_scale')
    try:
        shell('wm size 720x1280');shell('wm density 320');shell('settings put system font_scale 1.3')
        collapsed_home();shot('home-small-large-font')
        tap('账号登录');shot('account-small-large-font')
        reveal('密码')
        password_label=find('密码',cls='android.widget.TextView');password_input=find(rid='cloud_password')
        check(bounds(password_label)[1]>=bounds(password_input)[1] and bounds(password_label)[3]<=bounds(password_input)[3],'large_font_password_label_fits_input')
        scroll(top=True);reveal('账号')
        account_label=find('账号',cls='android.widget.TextView');account_input=find(rid='cloud_username')
        check(bounds(account_label)[1]>=bounds(account_input)[1] and bounds(account_label)[3]<=bounds(account_input)[3],'large_font_account_label_fits_input')
        tap(rid='cloud_username');shell('input text demo_account');shot('account-keyboard-small')
        check(not nodes('设置'),'keyboard_hides_bottom_navigation')
    finally:
        shell('settings put system font_scale '+(old_font if old_font not in ('null','') else '1.0'))
        shell('wm size reset');shell('wm density reset')
    collapsed_home();shot('home-final')
    (OUT/'ui-results.json').write_text(json.dumps({'apk':apk.name,'apk_sha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'owned_emulator':SERIAL,'checks':checks,'physical_phone_tested':False},ensure_ascii=False,indent=2),encoding='utf-8')
    print(str(len(checks))+' native Android release UI checks passed',flush=True)
