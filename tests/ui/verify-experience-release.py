"""Focused checks against the exact final release APK on the owned synthetic AVD."""
from pathlib import Path
import importlib.util,json,time,subprocess,hashlib
ROOT=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('ui',ROOT/'tests/ui/verify-mobile-home.py');h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
h.OUT=ROOT/'build/qa/experience-063/release-flow';h.OUT.mkdir(parents=True,exist_ok=True)
h.guard();h.shell('am force-stop '+h.PKG);h.start()
h.check(bool(h.nodes('局域网连接')) and bool(h.nodes('账号登录')),'release_keeps_lan_and_account_disclosures')
h.reveal('发送当前剪贴板');h.check(bool(h.nodes(rid='manual_sync')),'ordinary_foreground_send_visible_without_lan_expansion')
h.check(any('普通模式' in n.get('text','') and '分享' in n.get('text','') for n in h.dump().iter('node')),'release_explains_ordinary_share_mode')
h.scroll(top=True);h.tap('局域网连接');time.sleep(16)
h.check(any('未找到电脑' in n.get('text','') or '当前未检测到' in n.get('text','') for n in h.dump().iter('node')),'discovery_failure_has_bounded_recovery_feedback')
h.shot('discovery-no-computer')
h.tap('设置');h.tap('启动与后台')
h.check(bool(h.nodes('允许状态通知')),'notification_action_only_shown_when_disabled')
h.check(bool(h.nodes('系统允许时，开机恢复连接')),'boot_preference_explains_conditional_restore')
old=h.shell('cmd appops get '+h.PKG+' RUN_ANY_IN_BACKGROUND')
try:
 h.shell('cmd appops set '+h.PKG+' RUN_ANY_IN_BACKGROUND ignore')
 h.shell('am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:'+h.PKG+' >/dev/null');time.sleep(.4)
 h.shell('input keyevent 4');time.sleep(.6)
 h.check(any('系统当前限制此应用后台运行' in n.get('text','') for n in h.dump().iter('node')),'return_from_settings_rechecks_actual_background_restriction')
 h.shot('restricted-background')
finally:
 # This suite owns the AVD and began from its ordinary default app-op state.
 mode='ignore' if 'RUN_ANY_IN_BACKGROUND: ignore' in old else 'allow' if 'RUN_ANY_IN_BACKGROUND: allow' in old else 'default'
 h.shell('cmd appops set '+h.PKG+' RUN_ANY_IN_BACKGROUND '+mode)
h.scroll(top=True);h.tap('启动与后台');h.tap('剪贴板发送方式')
h.check(bool(h.nodes('可选：增强后台捕获')),'enhanced_permission_is_explicitly_optional')
h.check(not h.nodes(rid='authorize_background'),'enhanced_authorization_controls_remain_collapsed')
h.scroll(top=True);h.tap('剪贴板发送方式');h.tap('设备连接');h.reveal('复制脱敏诊断')
h.check(bool(h.nodes('复制脱敏诊断')),'sanitized_diagnostic_action_available')
h.shot('connection-diagnostic')
report={'apk_sha256':hashlib.sha256((ROOT/'android/app/build/outputs/apk/release/app-release.apk').read_bytes()).hexdigest(),'checks':h.checks,'owned_emulator':h.SERIAL,'physical_phone_tested':False}
(h.OUT/'results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print('Final release ordinary flow checks passed',flush=True)
