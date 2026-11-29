"""Validate the final release's privacy entry and attribution on the owned emulator."""
from pathlib import Path
import importlib.util,json,hashlib,time
ROOT=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('clipmesh_ui_helpers',ROOT/'tests/ui/verify-mobile-home.py')
h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
h.guard();h.start()
def texts():return [n.get('text','') for n in h.dump().iter('node')]
def hosting_visible():return any('美国' in s or 'Instabox' in s or '服务地址：' in s for s in texts())
h.check(not hosting_visible(),'home_has_no_hosting_details')
h.tap('设置');h.tap('账号与设备');h.tap('管理账号与设备')
h.check(bool(h.nodes('使用云端服务前')),'neutral_cloud_prompt_title')
h.check(not hosting_visible(),'cloud_prompt_has_no_country_or_hosting_details')
h.check(h.find('同意并使用云端').get('enabled')=='false','cloud_consent_defaults_off')
h.check(bool(h.nodes('我已阅读隐私政策，单独同意云端处理与跨境传输')),'cross_border_consent_remains_explicit')
h.shot('privacy-prompt')
h.tap('阅读完整隐私政策');content='\n'.join(texts())
h.check('美国' in content and 'Instabox' in content,'full_policy_retains_location_and_hosting_disclosure')
h.check('Qianfan' in content,'full_policy_has_correct_author')
h.shot('privacy-policy')
h.tap('关闭');h.check(h.find('同意并使用云端').get('enabled')=='false','reading_policy_does_not_grant_consent')
h.tap('我已阅读隐私政策，单独同意云端处理与跨境传输')
h.check(h.find('同意并使用云端').get('enabled')=='true','explicit_selection_enables_cloud')
h.tap('我已阅读隐私政策，单独同意云端处理与跨境传输');h.tap('暂不使用云端')
h.check(bool(h.nodes('设置')),'cloud_decline_returns_to_local_settings')
h.reveal('关于 ClipMesh');h.tap('关于 ClipMesh');h.reveal('个人非商业使用许可证')
h.check(any('作者：Qianfan' in s for s in texts()),'about_has_correct_author')
h.tap('个人非商业使用许可证');content='\n'.join(texts())
h.check('Copyright (c) 2026 Qianfan' in content,'embedded_license_has_correct_copyright')
h.check('Qianfna' not in content,'embedded_license_has_no_misspelled_attribution')
h.tap('关闭');h.shot('about-correct-author')
apk=ROOT/'android/app/build/outputs/apk/release/app-release.apk'
report={'apk_sha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'checks':h.checks,'physical_phone_tested':False}
(h.OUT/'privacy-results.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
print(str(len(h.checks))+' release privacy/attribution UI checks passed',flush=True)
