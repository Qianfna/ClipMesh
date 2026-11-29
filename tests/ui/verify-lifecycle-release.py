"""Verify opt-in switches and real recent-task flags in the exact release APK on owned AVD."""
from pathlib import Path
import hashlib,importlib.util,json,re,time
ROOT=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('ui',ROOT/'tests/ui/verify-mobile-home.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
h.OUT=ROOT/'build/qa/lifecycle-064/release-ui';h.OUT.mkdir(parents=True,exist_ok=True)
apk=ROOT/'android/app/build/outputs/apk/release/app-release.apk'
def settings():
 h.tap('设置');h.reveal('启动与后台')
 if any(n.get('content-desc')=='启动与后台，已折叠' for n in h.dump().iter('node')):h.tap('启动与后台')
def switch(rid,title):
 if not h.nodes(rid=rid):
  for _ in range(4):h.scroll(top=True)
 h.reveal(title);return h.find(rid=rid)
def excluded():
 raw=h.shell('dumpsys activity recents')
 values=[]
 for line in raw.splitlines():
  if 'baseIntent=' in line and 'cmp='+h.PKG+'/' in line:
   m=re.search(r'flg=0x([0-9a-fA-F]+)',line);values.append(bool(m and int(m.group(1),16)&0x800000))
 if not values:raise AssertionError('No owned application task in Android recent-task inventory')
 return all(values)
h.guard();h.check('Success' in h.adb('install','-r',str(apk)),'installed_exact_release_apk')
h.shell('am force-stop '+h.PKG);h.check('Success' in h.shell('pm clear '+h.PKG),'reset_only_owned_avd_release_fixture');h.shell('input keyevent 82');h.start()
h.tap('我已阅读隐私政策，同意上述必要数据处理');h.tap('同意并启用')
h.check(bool(h.nodes('局域网连接')) and bool(h.nodes('账号登录')),'existing_home_disclosures_preserved')
settings()
for rid,title in [('start_on_boot','系统允许时，开机恢复连接'),('recover_after_kill','被系统回收后恢复连接'),('hide_recents','在最近任务中隐藏')]:
 h.check(switch(rid,title).get('checked')=='false','default_off_'+rid)
h.check(excluded() is False,'default_task_is_visible')
h.tap(rid='hide_recents');time.sleep(.4);h.check(excluded(),'hide_choice_sets_actual_android_task_flag')
h.shot('hide-recents-enabled')
h.tap(rid='hide_recents');time.sleep(.3);h.check(not excluded(),'disabling_hide_restores_actual_android_task_flag')
for rid,title in [('start_on_boot','系统允许时，开机恢复连接'),('recover_after_kill','被系统回收后恢复连接')]:
 switch(rid,title);h.tap(rid=rid);h.check(h.find(rid=rid).get('checked')=='true','independent_toggle_'+rid)
h.shot('recovery-options')
h.shell('am force-stop '+h.PKG);h.start();settings()
for rid,title,expected in [('start_on_boot','系统允许时，开机恢复连接','true'),('recover_after_kill','被系统回收后恢复连接','true'),('hide_recents','在最近任务中隐藏','false')]:
 h.check(switch(rid,title).get('checked')==expected,'persists_after_process_restart_'+rid)
old_mode=h.shell('cmd appops get '+h.PKG+' RUN_ANY_IN_BACKGROUND')
try:
 h.shell('cmd appops set '+h.PKG+' RUN_ANY_IN_BACKGROUND ignore')
 h.shell('am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:'+h.PKG+' >/dev/null');time.sleep(.3);h.shell('input keyevent 4');time.sleep(.4)
 for _ in range(4):h.scroll(top=True)
 h.reveal('电池：系统当前限制此应用后台运行。连接可能被暂停，未确认内容留在队列。')
 h.check(any('系统当前限制此应用后台运行' in n.get('text','') for n in h.dump().iter('node')),'return_from_system_settings_exposes_real_background_restriction')
 h.shot('restricted-background-case')
finally:
 mode='ignore' if 'RUN_ANY_IN_BACKGROUND: ignore' in old_mode else 'allow' if 'RUN_ANY_IN_BACKGROUND: allow' in old_mode else 'default'
 h.shell('cmd appops set '+h.PKG+' RUN_ANY_IN_BACKGROUND '+mode)
report={'version':'0.6.4','apk_sha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'checks':h.checks,'serial':h.SERIAL,'physical_phone_used':False}
(h.OUT/'results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print('Final release lifecycle UI and Android recent-task flags passed',flush=True)
